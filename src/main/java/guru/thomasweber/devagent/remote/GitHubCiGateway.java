package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.CiCheckRun;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;


/**
 * Boundary gateway mapping GitHub Actions REST check-run DTOs and job logs into
 * immutable {@link CiCheckRun} domain models (ADR-014, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class GitHubCiGateway {

    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 20;

    private final RemoteClientFactory clientFactory;
    private final GitHubJobLogDownloader logDownloader;
    private final RemoteLogSanitizer logSanitizer;

    @Inject
    public GitHubCiGateway(
        RemoteClientFactory clientFactory,
        GitHubJobLogDownloader logDownloader,
        RemoteLogSanitizer logSanitizer
    ) {
        this.clientFactory = Objects.requireNonNullElseGet(clientFactory, RemoteClientFactory::new);
        this.logDownloader = Objects.requireNonNullElseGet(
            logDownloader,
            () -> new GitHubJobLogDownloader(this.clientFactory, new RemoteEndpointValidator(), new SecretRedactionFilter())
        );
        this.logSanitizer = Objects.requireNonNullElseGet(logSanitizer, RemoteLogSanitizer::new);
    }

    public GitHubCiGateway() {
        this(new RemoteClientFactory(), new GitHubJobLogDownloader(), new RemoteLogSanitizer());
    }

    public List<CiCheckRun> fetchCheckRuns(GitHubCoordinate coord, String token, String headSha) {
        GitHubRestClient restClient = clientFactory.createGitHubRestClient(coord.apiBaseUrl());
        String authHeader = RemoteAuthHeaders.formatBearerAuth(token).orElse("");
        List<CiCheckRun> runs = new ArrayList<>();
        int page = 1;
        boolean hasMorePages = true;
        while (page <= MAX_PAGES && hasMorePages) {
            Optional<GitHubDtos.CheckRunsResponse> responseOpt = Optional.ofNullable(
                restClient.listCheckRuns(authHeader, coord.owner(), coord.repo(), headSha, PAGE_SIZE, page)
            );
            if (responseOpt.isEmpty() || responseOpt.get().checkRuns().isEmpty()) {
                hasMorePages = false;
            } else {
                GitHubDtos.CheckRunsResponse response = responseOpt.get();
                for (GitHubDtos.CheckRunItem item : response.checkRuns()) {
                    runs.add(toDomain(item, ""));
                }
                hasMorePages = runs.size() < response.totalCount() && response.checkRuns().size() >= PAGE_SIZE;
                page++;
            }
        }
        return List.copyOf(runs);
    }

    public CiCheckRun fetchFailingCheckRunWithLog(
        GitHubCoordinate coord,
        String token,
        CiCheckRun run,
        Path projectRoot
    ) {
        Objects.requireNonNull(run, "run must not be null");
        String excerpt;
        try {
            String raw = Objects.requireNonNullElse(logDownloader.downloadJobLog(coord, run.id(), token), "");
            excerpt = logSanitizer.formatForPrompt(projectRoot, raw);
        } catch (RemoteException e) {
            excerpt = "Job log unavailable: " + redactMessage(Objects.requireNonNullElse(e.getMessage(), ""));
        }
        return run.toBuilder().logExcerpt(excerpt).build();
    }

    private String redactMessage(String message) {
        if (message.isBlank()) {
            return "";
        }
        return logSanitizer.formatForPrompt(message);
    }

    private static CiCheckRun toDomain(GitHubDtos.CheckRunItem item, String excerpt) {
        return CiCheckRun.builder()
            .id(item.id())
            .name(Objects.toString(item.name(), ""))
            .status(item.status())
            .conclusion(item.conclusion())
            .detailsUrl(item.detailsUrl())
            .logExcerpt(excerpt)
            .build();
    }
}
