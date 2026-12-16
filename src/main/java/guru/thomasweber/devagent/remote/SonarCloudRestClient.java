package guru.thomasweber.devagent.remote;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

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
    SonarCloudDtos.SonarQualityGateResponse getPullRequestQualityGateStatus(
        @HeaderParam("Authorization") String authorization,
        @QueryParam("projectKey") String projectKey,
        @QueryParam("pullRequest") Long pullRequest
    );

    @GET
    @Path("/qualitygates/project_status")
    SonarCloudDtos.SonarQualityGateResponse getPublicPullRequestQualityGateStatus(
        @QueryParam("projectKey") String projectKey,
        @QueryParam("pullRequest") Long pullRequest
    );

    @GET
    @Path("/issues/search")
    SonarCloudDtos.SonarIssuesSearchResponse searchPullRequestIssues(
        @HeaderParam("Authorization") String authorization,
        @QueryParam("componentKeys") String componentKeys,
        @QueryParam("pullRequest") Long pullRequest,
        @QueryParam("resolved") String resolved,
        @QueryParam("ps") int pageSize,
        @QueryParam("p") int page
    );

    @GET
    @Path("/issues/search")
    SonarCloudDtos.SonarIssuesSearchResponse searchPublicPullRequestIssues(
        @QueryParam("componentKeys") String componentKeys,
        @QueryParam("pullRequest") Long pullRequest,
        @QueryParam("resolved") String resolved,
        @QueryParam("ps") int pageSize,
        @QueryParam("p") int page
    );
}
