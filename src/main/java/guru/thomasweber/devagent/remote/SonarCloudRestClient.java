package guru.thomasweber.devagent.remote;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.jspecify.annotations.Nullable;

/**
 * Declarative REST client for SonarCloud Quality Gate and issue search APIs.
 */
@RegisterRestClient(configKey = "sonarcloud-api")
@Path("/api")
@ClientHeaderParam(name = "Accept", value = "application/json")
@ClientHeaderParam(name = "User-Agent", value = "dev-agent-sonar-checker/1.0")
@Produces(MediaType.APPLICATION_JSON)
public interface SonarCloudRestClient {

    @GET
    @Path("/qualitygates/project_status")
    SonarCloudDtos.SonarQualityGateResponse getQualityGateStatus(
        @HeaderParam("Authorization") @Nullable String authorization,
        @QueryParam("projectKey") String projectKey,
        @QueryParam("pullRequest") Long pullRequest,
        @QueryParam("branch") @Nullable String branch
    );

    @GET
    @Path("/issues/search")
    SonarCloudDtos.SonarIssuesSearchResponse searchIssues(
        @HeaderParam("Authorization") @Nullable String authorization,
        @QueryParam("componentKeys") String componentKeys,
        @QueryParam("pullRequest") Long pullRequest,
        @QueryParam("resolved") String resolved,
        @QueryParam("ps") int pageSize,
        @QueryParam("p") int page
    );
}
