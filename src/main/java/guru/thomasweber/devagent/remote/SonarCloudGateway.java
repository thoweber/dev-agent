package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.SonarIssue;
import guru.thomasweber.devagent.model.SonarQualityGateResult;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jspecify.annotations.Nullable;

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
        this.clientFactory = Objects.requireNonNullElseGet(clientFactory, RemoteClientFactory::new);
    }

    public SonarCloudGateway() {
        this(new RemoteClientFactory());
    }

    public String fetchQualityGateStatus(String hostUrl, String sonarToken, String projectKey, long prNumber) {
        SonarCloudRestClient sonarClient = clientFactory.createSonarCloudRestClient(hostUrl);
        @Nullable String authHeader = RemoteAuthHeaders.formatSonarBasicAuth(sonarToken).orElse(null);
        SonarCloudDtos.SonarQualityGateResponse gate = sonarClient.getQualityGateStatus(
            authHeader, projectKey, prNumber, null
        );
        return extractGateStatus(gate);
    }

    public SonarQualityGateResult fetchQualityGateAndIssues(
        String hostUrl,
        String sonarToken,
        String projectKey,
        long prNumber
    ) {
        SonarCloudRestClient sonarClient = clientFactory.createSonarCloudRestClient(hostUrl);
        @Nullable String authHeader = RemoteAuthHeaders.formatSonarBasicAuth(sonarToken).orElse(null);
        SonarCloudDtos.SonarQualityGateResponse gate = sonarClient.getQualityGateStatus(
            authHeader, projectKey, prNumber, null
        );
        String status = extractGateStatus(gate);
        if ("OK".equalsIgnoreCase(status) || "NONE".equalsIgnoreCase(status)) {
            return new SonarQualityGateResult(status, List.of());
        }
        List<SonarIssue> issues = fetchAllOpenPrIssues(sonarClient, authHeader, projectKey, prNumber);
        return new SonarQualityGateResult(status, issues);
    }

    private static List<SonarIssue> fetchAllOpenPrIssues(
        SonarCloudRestClient sonarClient,
        @Nullable String authHeader,
        String projectKey,
        long prNumber
    ) {
        List<SonarIssue> all = new ArrayList<>();
        int page = 1;
        boolean hasMorePages = true;
        while (hasMorePages && all.size() < MAX_SONARCLOUD_RESULTS && (page * PAGE_SIZE) <= MAX_SONARCLOUD_RESULTS) {
            Optional<SonarCloudDtos.SonarIssuesSearchResponse> respOpt = Optional.ofNullable(
                sonarClient.searchIssues(authHeader, projectKey, prNumber, "false", PAGE_SIZE, page)
            );
            if (respOpt.isEmpty() || respOpt.get().issues().isEmpty()) {
                hasMorePages = false;
            } else {
                SonarCloudDtos.SonarIssuesSearchResponse resp = respOpt.get();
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
            .line(item.line())
            .message(item.message())
            .build();
    }

    private static String extractGateStatus(SonarCloudDtos.SonarQualityGateResponse gate) {
        Optional<SonarCloudDtos.SonarQualityGateResponse> gateOpt = Optional.ofNullable(gate);
        if (gateOpt.isEmpty()) {
            return "ERROR";
        }
        String trimmed = gateOpt.get().projectStatus().status().trim();
        if (trimmed.isEmpty()) {
            return "ERROR";
        }
        return trimmed;
    }
}
