package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.JsonNode;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.ReviewComment;
import guru.thomasweber.devagent.model.ReviewThread;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Boundary gateway encapsulating GitHub REST/GraphQL review status checks,
 * cursor pagination, thread mapping into {@link ReviewThread} domain models,
 * and GraphQL reply/resolve mutations (ADR-014).
 */
@ApplicationScoped
@RegisterForReflection
public class CodeRabbitGraphQlGateway {

    private static final String FIELD_NODES = "nodes";
    private static final String FIELD_PAGE_INFO = "pageInfo";
    private static final String VAR_THREAD_ID = "threadId";

    private static final int COMMENTS_PAGE_SIZE = 100;
    private static final int MAX_COMMENT_PAGES = 10;

    private static final String FETCH_THREADS_QUERY = """
        query($owner: String!, $repo: String!, $pr: Int!, $cursor: String) {
          repository(owner: $owner, name: $repo) {
            pullRequest(number: $pr) {
              id
              reviewThreads(first: 100, after: $cursor) {
                pageInfo {
                  hasNextPage
                  endCursor
                }
                nodes {
                  id
                  isResolved
                  isOutdated
                  path
                  line
                  originalLine
                  comments(first: 100) {
                    pageInfo {
                      hasNextPage
                      endCursor
                    }
                    nodes {
                      id
                      author {
                        login
                        __typename
                      }
                      body
                      createdAt
                    }
                  }
                }
              }
            }
          }
        }
        """;

    private static final String FETCH_NESTED_COMMENTS_QUERY = """
        query($threadId: ID!, $cursor: String!) {
          node(id: $threadId) {
            ... on PullRequestReviewThread {
              comments(first: 100, after: $cursor) {
                pageInfo {
                  hasNextPage
                  endCursor
                }
                nodes {
                  id
                  author {
                    login
                    __typename
                  }
                  body
                  createdAt
                }
              }
            }
          }
        }
        """;

    private static final String ADD_THREAD_REPLY_MUTATION = """
        mutation AddReviewReply($threadId: ID!, $body: String!) {
          addPullRequestReviewThreadReply(input: {pullRequestReviewThreadId: $threadId, body: $body}) {
            comment { id }
          }
        }
        """;

    private static final String RESOLVE_THREAD_MUTATION = """
        mutation ResolveThread($threadId: ID!) {
          resolveReviewThread(input: {threadId: $threadId}) {
            thread { id isResolved }
          }
        }
        """;

    public enum CodeRabbitPresenceState {
        IN_PROGRESS,
        COMPLETED,
        NOT_DETECTED
    }

    private final RemoteClientFactory clientFactory;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public CodeRabbitGraphQlGateway(RemoteClientFactory clientFactory, SecretRedactionFilter secretFilter) {
        this.clientFactory = Objects.requireNonNullElseGet(clientFactory, RemoteClientFactory::new);
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public CodeRabbitGraphQlGateway() {
        this(new RemoteClientFactory(), new SecretRedactionFilter());
    }

    public CodeRabbitPresenceState inspectPresence(
        GitHubCoordinate coord,
        String token,
        long prNumber,
        String headSha
    ) {
        GitHubRestClient restClient = clientFactory.createGitHubRestClient(coord.apiBaseUrl());
        String authHeader = RemoteAuthHeaders.formatBearerAuth(token).orElse("");

        List<GitHubDtos.CommitStatusResponse> statuses = Objects.requireNonNullElse(
            restClient.listCommitStatuses(authHeader, coord.owner(), coord.repo(), headSha, 100),
            List.of()
        );
        for (GitHubDtos.CommitStatusResponse status : statuses) {
            if ("CodeRabbit".equalsIgnoreCase(status.context())) {
                if ("pending".equalsIgnoreCase(status.state())) {
                    return CodeRabbitPresenceState.IN_PROGRESS;
                }
                return CodeRabbitPresenceState.COMPLETED;
            }
        }

        List<GitHubDtos.IssueCommentResponse> comments = fetchAllIssueComments(restClient, authHeader, coord, prNumber);
        for (int i = comments.size() - 1; i >= 0; i--) {
            GitHubDtos.IssueCommentResponse comment = comments.get(i);
            String login = "";
            if (nonNull(comment.user())) {
                login = Objects.toString(comment.user().login(), "").toLowerCase(Locale.ROOT);
            }
            if (login.contains("coderabbit")) {
                String body = Objects.toString(comment.body(), "").toLowerCase(Locale.ROOT);
                if (body.contains("currently processing new changes in this pr") || body.contains("review in progress")) {
                    return CodeRabbitPresenceState.IN_PROGRESS;
                }
                return CodeRabbitPresenceState.COMPLETED;
            }
        }
        return CodeRabbitPresenceState.NOT_DETECTED;
    }

    public List<ReviewThread> fetchAllReviewThreads(GitHubCoordinate coord, String token, long prNumber) {
        GitHubGraphQlClient graphQlClient = clientFactory.createGitHubGraphQlClient(coord.graphqlUrl());
        String authHeader = RemoteAuthHeaders.formatBearerAuth(token).orElse("");
        List<ReviewThread> all = new ArrayList<>();
        String cursor = null;
        Set<String> seenCursors = new HashSet<>();

        while (true) {
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("owner", coord.owner());
            variables.put("repo", coord.repo());
            variables.put("pr", (int) prNumber);
            if (nonNull(cursor)) {
                variables.put("cursor", cursor);
            }
            JsonNode response = graphQlClient.execute(authHeader, new GitHubDtos.GraphQlRequest(FETCH_THREADS_QUERY, variables));
            GraphQlErrorValidator.validateNoGraphQlErrors(response, "fetch PR review threads", secretFilter);

            JsonNode conn = response.path("data").path("repository").path("pullRequest").path("reviewThreads");
            JsonNode nodes = conn.path(FIELD_NODES);
            if (nodes.isArray()) {
                for (JsonNode node : nodes) {
                    all.add(parseReviewThread(graphQlClient, authHeader, node));
                }
            }
            JsonNode pageInfo = conn.path(FIELD_PAGE_INFO);
            boolean hasNext = pageInfo.path("hasNextPage").asBoolean(false);
            String endCursor = pageInfo.path("endCursor").asText(null);
            if (!hasNext || isNull(endCursor) || endCursor.isBlank() || !seenCursors.add(endCursor)) {
                break;
            }
            cursor = endCursor;
        }
        return List.copyOf(all);
    }

    public void replyAndResolveThread(GitHubCoordinate coord, String token, String threadId, String body) {
        GitHubGraphQlClient graphQlClient = clientFactory.createGitHubGraphQlClient(coord.graphqlUrl());
        String authHeader = RemoteAuthHeaders.formatBearerAuth(token).orElse("");
        String scrubbedBody = secretFilter.sanitize(body).value();
        JsonNode replyResp = graphQlClient.execute(
            authHeader,
            new GitHubDtos.GraphQlRequest(ADD_THREAD_REPLY_MUTATION, Map.of(VAR_THREAD_ID, threadId, "body", scrubbedBody))
        );
        GraphQlErrorValidator.validateNoGraphQlErrors(replyResp, "reply to thread " + threadId, secretFilter);

        JsonNode resolveResp = graphQlClient.execute(
            authHeader,
            new GitHubDtos.GraphQlRequest(RESOLVE_THREAD_MUTATION, Map.of(VAR_THREAD_ID, threadId))
        );
        GraphQlErrorValidator.validateNoGraphQlErrors(resolveResp, "resolve thread " + threadId, secretFilter);
    }

    private List<GitHubDtos.IssueCommentResponse> fetchAllIssueComments(
        GitHubRestClient restClient,
        String authHeader,
        GitHubCoordinate coord,
        long prNumber
    ) {
        List<GitHubDtos.IssueCommentResponse> all = new ArrayList<>();
        for (int page = 1; page <= MAX_COMMENT_PAGES; page++) {
            List<GitHubDtos.IssueCommentResponse> batch = Objects.requireNonNullElse(
                restClient.listIssueComments(authHeader, coord.owner(), coord.repo(), prNumber, COMMENTS_PAGE_SIZE, page),
                List.of()
            );
            all.addAll(batch);
            if (batch.size() < COMMENTS_PAGE_SIZE) {
                break;
            }
        }
        return all;
    }

    private ReviewThread parseReviewThread(
        GitHubGraphQlClient graphQlClient,
        String authHeader,
        JsonNode threadNode
    ) {
        String threadId = threadNode.path("id").asText();
        List<ReviewComment> comments = new ArrayList<>();
        JsonNode commentsConn = threadNode.path("comments");
        appendCommentNodes(commentsConn.path(FIELD_NODES), comments);

        JsonNode pageInfo = commentsConn.path(FIELD_PAGE_INFO);
        Set<String> seenCursors = new HashSet<>();
        while (pageInfo.path("hasNextPage").asBoolean(false)) {
            String nextCursor = pageInfo.path("endCursor").asText(null);
            if (isNull(nextCursor) || nextCursor.isBlank() || !seenCursors.add(nextCursor)) {
                break;
            }
            JsonNode nestedResp = graphQlClient.execute(
                authHeader,
                new GitHubDtos.GraphQlRequest(
                    FETCH_NESTED_COMMENTS_QUERY,
                    Map.of(VAR_THREAD_ID, threadId, "cursor", nextCursor)
                )
            );
            GraphQlErrorValidator.validateNoGraphQlErrors(nestedResp, "fetch nested comments for " + threadId, secretFilter);
            JsonNode nestedConn = nestedResp.path("data").path("node").path("comments");
            appendCommentNodes(nestedConn.path(FIELD_NODES), comments);
            pageInfo = nestedConn.path(FIELD_PAGE_INFO);
        }

        Integer line = null;
        if (threadNode.path("line").isInt()) {
            line = threadNode.path("line").asInt();
        }
        Integer originalLine = null;
        if (threadNode.path("originalLine").isInt()) {
            originalLine = threadNode.path("originalLine").asInt();
        }

        return ReviewThread.builder()
            .threadId(threadId)
            .resolved(threadNode.path("isResolved").asBoolean(false))
            .outdated(threadNode.path("isOutdated").asBoolean(false))
            .path(threadNode.path("path").asText(""))
            .line(line)
            .originalLine(originalLine)
            .comments(comments)
            .build();
    }

    private static void appendCommentNodes(JsonNode nodes, List<ReviewComment> target) {
        if (!nodes.isArray()) {
            return;
        }
        for (JsonNode c : nodes) {
            JsonNode author = c.path("author");
            String login = author.path("login").asText("unknown");
            String typeName = author.path("__typename").asText("");
            boolean bot = isBotLogin(login, typeName);
            Instant createdAt = parseInstantSafely(c.path("createdAt").asText(null));
            target.add(ReviewComment.builder()
                .id(c.path("id").asText(""))
                .authorLogin(login)
                .botAuthor(bot)
                .body(c.path("body").asText(""))
                .createdAt(createdAt)
                .build());
        }
    }

    private static boolean isBotLogin(String login, String typeName) {
        if ("Bot".equalsIgnoreCase(typeName)) {
            return true;
        }
        String lower = login.toLowerCase(Locale.ROOT);
        return lower.endsWith("[bot]") || lower.contains("coderabbit") || "github-actions".equals(lower);
    }

    private static Instant parseInstantSafely(String raw) {
        if (isNull(raw) || raw.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(raw);
        } catch (RuntimeException _) {
            return Instant.EPOCH;
        }
    }
}
