package devui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.devui.tests.DevUIJsonRPCTest;
import io.quarkus.test.QuarkusDevModeTest;
import tools.jackson.databind.JsonNode;

/**
 * Tests for the EmbeddingStoreJsonRPCService class that is used as the backend
 * called by the Dev UI.
 */
public class LangChain4jDevUIJsonRpcTest extends DevUIJsonRPCTest {

    @RegisterExtension
    static final QuarkusDevModeTest config = new QuarkusDevModeTest()
            .withEmptyApplication();

    public LangChain4jDevUIJsonRpcTest() {
        super("io.quarkiverse.langchain4j.quarkus-langchain4j-core");
    }

    @Test
    public void testAddAndSearchEmbedding() throws Exception {
        String id = executeJsonRPCMethod(String.class, "add", Map.of(
                "text", "Hello world",
                "metadata", "k1=v1,k2=v2"));
        assertNotNull(id);
        JsonNode relevantEmbeddings = executeJsonRPCMethod("findRelevant", Map.of(
                "text", "Hello world",
                "limit", "10"));
        assertEquals(1, relevantEmbeddings.size());
        assertEquals(id, relevantEmbeddings.get(0).get("embeddingId").asText());
        assertEquals("Hello world", relevantEmbeddings.get(0).get("embedded").asText());
        assertEquals(2, relevantEmbeddings.get(0).get("metadata").size());

        String otherId = executeJsonRPCMethod(String.class, "add", Map.of(
                "text", "Hello world",
                "metadata", "k1=v1,k3=v3"));

        assertEquals(2, search("k1=v1").size());
        assertSingleMatch(id, search("k2=v2"));
        assertSingleMatch(otherId, search("k3=v3"));
        assertSingleMatch(otherId, search("k1=v1,k3=v3"));
        assertEquals(0, search("k2=v2\nk3=v3").size());

        try {
            search("k1");
            fail("A metadata filter without a value should have been rejected");
        } catch (RuntimeException expected) {
        }
    }

    private JsonNode search(String metadataFilter) throws Exception {
        return executeJsonRPCMethod("findRelevant", Map.of(
                "text", "Hello world",
                "limit", "10",
                "metadataFilter", metadataFilter));
    }

    private void assertSingleMatch(String expectedId, JsonNode matches) {
        assertEquals(1, matches.size());
        assertEquals(expectedId, matches.get(0).get("embeddingId").asString());
    }

}
