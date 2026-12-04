package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * Declarative GraphQL client for GitHub PR promotion, thread pagination, replies, and resolution.
 */
@RegisterRestClient(configKey = "github-graphql")
@ClientHeaderParam(name = "Accept", value = "application/vnd.github+json")
@ClientHeaderParam(name = "User-Agent", value = "dev-agent/1.0")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public interface GitHubGraphQlClient {

    @POST
    JsonNode execute(
        @HeaderParam("Authorization") String authorization,
        GitHubDtos.GraphQlRequest request
    );
}
