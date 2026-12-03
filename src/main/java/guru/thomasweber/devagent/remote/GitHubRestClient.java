package guru.thomasweber.devagent.remote;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

import java.util.List;

/**
 * Declarative REST client for GitHub REST v3 Pull Requests, Check Runs, Statuses, and Logs.
 */
@RegisterRestClient(configKey = "github-api")
@Path("/repos/{owner}/{repo}")
@ClientHeaderParam(name = "Accept", value = "application/vnd.github+json")
@ClientHeaderParam(name = "User-Agent", value = "dev-agent/1.0")
@ClientHeaderParam(name = "X-GitHub-Api-Version", value = "2022-11-28")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public interface GitHubRestClient {

    @GET
    @Path("/pulls")
    List<GitHubDtos.PullRequestResponse> listPullRequests(
        @HeaderParam("Authorization") String authorization,
        @PathParam("owner") String owner,
        @PathParam("repo") String repo,
        @QueryParam("head") String head,
        @QueryParam("state") String state
    );

    @POST
    @Path("/pulls")
    GitHubDtos.PullRequestResponse createPullRequest(
        @HeaderParam("Authorization") String authorization,
        @PathParam("owner") String owner,
        @PathParam("repo") String repo,
        GitHubDtos.CreatePullRequestRequest request
    );

    @POST
    @Path("/issues/{issueNumber}/labels")
    void addLabels(
        @HeaderParam("Authorization") String authorization,
        @PathParam("owner") String owner,
        @PathParam("repo") String repo,
        @PathParam("issueNumber") long issueNumber,
        GitHubDtos.AddLabelsRequest request
    );

    @GET
    @Path("/commits/{ref}/check-runs")
    GitHubDtos.CheckRunsResponse listCheckRuns(
        @HeaderParam("Authorization") String authorization,
        @PathParam("owner") String owner,
        @PathParam("repo") String repo,
        @PathParam("ref") String ref,
        @QueryParam("per_page") int perPage,
        @QueryParam("page") int page
    );

    @GET
    @Path("/commits/{ref}/statuses")
    List<GitHubDtos.CommitStatusResponse> listCommitStatuses(
        @HeaderParam("Authorization") String authorization,
        @PathParam("owner") String owner,
        @PathParam("repo") String repo,
        @PathParam("ref") String ref,
        @QueryParam("per_page") int perPage
    );

    @GET
    @Path("/issues/{issueNumber}/comments")
    List<GitHubDtos.IssueCommentResponse> listIssueComments(
        @HeaderParam("Authorization") String authorization,
        @PathParam("owner") String owner,
        @PathParam("repo") String repo,
        @PathParam("issueNumber") long issueNumber,
        @QueryParam("per_page") int perPage,
        @QueryParam("page") int page
    );

    @GET
    @Path("/actions/jobs/{jobId}/logs")
    @Produces(MediaType.WILDCARD)
    Response getJobLogs(
        @HeaderParam("Authorization") String authorization,
        @PathParam("owner") String owner,
        @PathParam("repo") String repo,
        @PathParam("jobId") long jobId
    );
}
