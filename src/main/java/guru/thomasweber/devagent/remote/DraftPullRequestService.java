package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.JsonNode;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static java.util.Objects.nonNull;

/**
 * Manages the GitHub Draft Pull Request lifecycle: idempotent creation/lookup,
 * label application, and GraphQL promotion to Ready for Review.
 */
@ApplicationScoped
@RegisterForReflection
public class DraftPullRequestService {

    private static final Logger LOG = Logger.getLogger(DraftPullRequestService.class);
    private static final int MAX_TITLE_STORY_CHARS = 72;

    private static final String MARK_PR_READY_MUTATION = """
        mutation MarkPrReady($pullRequestId: ID!) {
          markPullRequestReadyForReview(input: {pullRequestId: $pullRequestId}) {
            pullRequest { isDraft }
          }
        }
        """;

    private final RemoteClientFactory clientFactory;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public DraftPullRequestService(RemoteClientFactory clientFactory, SecretRedactionFilter secretFilter) {
        this.clientFactory = clientFactory;
        this.secretFilter = secretFilter;
    }

    public DraftPullRequestService() {
        this(new RemoteClientFactory(), new SecretRedactionFilter());
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record DraftPrRequest(
        GitHubCoordinate coord,
        String token,
        BranchName headBranch,
        DevAgentConfig.DeliveryConfig.GithubConfig githubConfig,
        TaskId taskId,
        String story
    ) {}

    public PullRequestRef ensureDraftPullRequest(DraftPrRequest request) {
        GitHubCoordinate coord = request.coord();
        String token = request.token();
        String headBranch = request.headBranch().value();
        DevAgentConfig.DeliveryConfig.GithubConfig githubConfig = request.githubConfig();
        String taskId = request.taskId().value();
        String story = request.story();
        GitHubRestClient restClient = clientFactory.createGitHubRestClient(coord.apiBaseUrl());
        String authHeader = RemoteAuthHeaders.formatBearerAuth(token).orElse("");
        String headQuery = coord.owner() + ":" + headBranch;
        String targetBranch = githubConfig.targetBranch();
        boolean draft = githubConfig.draft();

        List<GitHubDtos.PullRequestResponse> existing = Objects.requireNonNullElseGet(
            restClient.listPullRequests(authHeader, coord.owner(), coord.repo(), headQuery, "open"),
            List::of
        );
        if (!existing.isEmpty()) {
            GitHubDtos.PullRequestResponse found = existing.getFirst();
            LOG.infof("Reusing existing PR #%d for branch %s", found.number(), headBranch);
            return toPullRequestRef(found, headBranch, targetBranch);
        }

        String scrubbedStory = secretFilter.sanitize(story).value().trim();
        if (scrubbedStory.isEmpty()) {
            scrubbedStory = taskId;
        }
        String shortStory = scrubbedStory;
        if (scrubbedStory.length() > MAX_TITLE_STORY_CHARS) {
            shortStory = scrubbedStory.substring(0, MAX_TITLE_STORY_CHARS) + "...";
        }
        String title = "[dev-agent] " + taskId + ": " + shortStory;
        String body = """
            Automated Pull Request created by `dev-agent`.

            - **Task ID:** `%s`
            - **Branch:** `%s`
            - **Instruction:** %s
            """.formatted(taskId, headBranch, scrubbedStory);

        GitHubDtos.PullRequestResponse created = restClient.createPullRequest(
            authHeader,
            coord.owner(),
            coord.repo(),
            GitHubDtos.CreatePullRequestRequest.builder()
                .title(title)
                .body(body)
                .head(headBranch)
                .base(targetBranch)
                .draft(draft)
                .build()
        );

        applyConfiguredLabels(restClient, authHeader, coord, created.number(), githubConfig);
        return toPullRequestRef(created, headBranch, targetBranch);
    }

    public boolean promoteToReadyForReview(GitHubCoordinate coord, String token, PullRequestRef pr) {
        Objects.requireNonNull(pr, "pr must not be null");
        if (!pr.draft() || pr.nodeId().isBlank()) {
            return false;
        }
        GitHubGraphQlClient graphQlClient = clientFactory.createGitHubGraphQlClient(coord.graphqlUrl());
        String authHeader = RemoteAuthHeaders.formatBearerAuth(token).orElse("");
        JsonNode response = graphQlClient.execute(
            authHeader,
            new GitHubDtos.GraphQlRequest(MARK_PR_READY_MUTATION, Map.of("pullRequestId", pr.nodeId()))
        );
        GraphQlErrorValidator.validateNoGraphQlErrors(response, "promote PR #" + pr.number() + " to Ready for Review", secretFilter);
        return true;
    }

    private void applyConfiguredLabels(
        GitHubRestClient restClient,
        String authHeader,
        GitHubCoordinate coord,
        long prNumber,
        DevAgentConfig.DeliveryConfig.GithubConfig githubConfig
    ) {
        if (githubConfig.labels().isEmpty() || githubConfig.labels().get().isEmpty()) {
            return;
        }
        try {
            restClient.addLabels(
                authHeader,
                coord.owner(),
                coord.repo(),
                prNumber,
                new GitHubDtos.AddLabelsRequest(githubConfig.labels().get())
            );
        } catch (RuntimeException e) {
            LOG.warnf("Failed to apply PR labels on #%d: %s", prNumber,
                secretFilter.sanitize(Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName())).value());
        }
    }

    private static PullRequestRef toPullRequestRef(
        GitHubDtos.PullRequestResponse dto,
        String headBranch,
        String targetBranch
    ) {
        String resolvedHead = headBranch;
        if (nonNull(dto.head()) && nonNull(dto.head().ref()) && !dto.head().ref().isBlank()) {
            resolvedHead = dto.head().ref();
        }
        return PullRequestRef.builder()
            .number(dto.number())
            .nodeId(dto.nodeId())
            .url(dto.htmlUrl())
            .headBranch(BranchName.of(resolvedHead))
            .baseBranch(BranchName.of(targetBranch))
            .draft(dto.draft())
            .build();
    }
}
