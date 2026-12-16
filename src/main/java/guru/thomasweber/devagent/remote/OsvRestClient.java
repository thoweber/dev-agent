package guru.thomasweber.devagent.remote;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * Declarative Quarkus REST client targeting the OSV.dev batch vulnerability query API (ADR-014, ADR-018).
 */
@RegisterRestClient
@Path("/v1")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public interface OsvRestClient {

    @POST
    @Path("/querybatch")
    OsvDtos.QueryBatchResponse queryBatch(OsvDtos.QueryBatchRequest request);
}
