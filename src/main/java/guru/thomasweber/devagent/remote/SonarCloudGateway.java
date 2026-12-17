package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.SonarIssue;
import guru.thomasweber.devagent.model.SonarQualityGateResult;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Boundary gateway mapping SonarCloud Web API payloads into immutable
 * {@link SonarQualityGateResult} and {@link SonarIssue} domain models (ADR-014).
 */
@ApplicationScoped
@RegisterForReflection
public class SonarCloudGateway {

    private static final int MAX_SONARCLOUD_RESULTS = 10_000;
    private static final int PAGE_SIZE = 100;

    private final RemoteClientFactory clientFactory;

    @Inject
    public SonarCloudGateway(RemoteClientFactory clientFactory) {
        this.clientFactory = clientFactory;
    }

    public SonarCloudGateway() {
        this(new RemoteClientFactory());
    }

    public String fetchQualityGateStatus(String hostUrl, String sonarToken, String projectKey, long prNumber) {
        SonarCloudRestClient sonarClient = clientFactory.createSonarCloudRestClient(hostUrl);
        return extractGateStatus(fetchGateResponse(sonarClient, sonarToken, projectKey, prNumber));
    }

    public SonarQualityGateResult fetchQualityGateAndIssues(
        String hostUrl,
        String sonarToken,
        String projectKey,
        long prNumber
    ) {
        SonarCloudRestClient sonarClient = clientFactory.createSonarCloudRestClient(hostUrl);
        String status = extractGateStatus(fetchGateResponse(sonarClient, sonarToken, projectKey, prNumber));
        if ("OK".equalsIgnoreCase(status) || "NONE".equalsIgnoreCase(status)) {
            return new SonarQualityGateResult(status, List.of());
        }
        List<SonarIssue> issues = fetchAllOpenPrIssues(sonarClient, sonarToken, projectKey, prNumber);
        return new SonarQualityGateResult(status, issues);
    }

    private static SonarCloudDtos.SonarQualityGateResponse fetchGateResponse(
        SonarCloudRestClient sonarClient,
        String sonarToken,
        String projectKey,
        long prNumber
    ) {
        Optional<String> authHeader = RemoteAuthHeaders.formatSonarBasicAuth(sonarToken);
        if (authHeader.isPresent()) {
            return sonarClient.getPullRequestQualityGateStatus(authHeader.get(), projectKey, prNumber);
        }
        return sonarClient.getPublicPullRequestQualityGateStatus(projectKey, prNumber);
    }

    private static List<SonarIssue> fetchAllOpenPrIssues(
        SonarCloudRestClient sonarClient,
        String sonarToken,
        String projectKey,
        long prNumber
    ) {
        Optional<String> authHeader = RemoteAuthHeaders.formatSonarBasicAuth(sonarToken);
        List<SonarIssue> all = new ArrayList<>();
        int page = 1;
        boolean hasMorePages = true;
        while (hasMorePages && all.size() < MAX_SONARCLOUD_RESULTS && (page * PAGE_SIZE) <= MAX_SONARCLOUD_RESULTS) {
            SonarCloudDtos.SonarIssuesSearchResponse rawResponse;
            if (authHeader.isPresent()) {
                rawResponse = sonarClient.searchPullRequestIssues(
                    authHeader.get(), projectKey, prNumber, "false", PAGE_SIZE, page
                );
            } else {
                rawResponse = sonarClient.searchPublicPullRequestIssues(
                    projectKey, prNumber, "false", PAGE_SIZE, page
                );
            }
            SonarCloudDtos.SonarIssuesSearchResponse resp = Objects.requireNonNullElseGet(
                rawResponse,
                () -> SonarCloudDtos.SonarIssuesSearchResponse.builder().build()
            );
            if (resp.issues().isEmpty()) {
                hasMorePages = false;
            } else {
                for (SonarCloudDtos.SonarIssueItem item : resp.issues()) {
                    all.add(toDomain(item));
                }
                hasMorePages = all.size() < resp.total() && resp.issues().size() >= PAGE_SIZE;
                page++;
            }
        }
        return List.copyOf(all);
    }

    private static SonarIssue toDomain(SonarCloudDtos.SonarIssueItem item) {
        return SonarIssue.builder()
            .key(item.key())
            .rule(item.rule())
            .severity(item.severity())
            .component(item.component())
            .line(Objects.requireNonNullElse(item.line(), 0))
            .message(item.message())
            .build();
    }

    private static String extractGateStatus(SonarCloudDtos.SonarQualityGateResponse gate) {
        SonarCloudDtos.SonarQualityGateResponse safeGate = Objects.requireNonNullElseGet(
            gate, () -> new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto(""))
        );
        String trimmed = safeGate.projectStatus().status().trim();
        if (trimmed.isEmpty()) {
            return "ERROR";
        }
        return trimmed;
    }
}
