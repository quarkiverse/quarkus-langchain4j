package io.quarkiverse.langchain4j.mcp.test.integration;

import java.io.InputStream;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@Path("/fake-registry")
public class FakeRegistryResource {

    @GET
    @Path("/v0/servers")
    @Produces(MediaType.APPLICATION_JSON)
    public InputStream servers() {
        return FakeRegistryResource.class.getResourceAsStream("/fake-registry/servers.json");
    }
}
