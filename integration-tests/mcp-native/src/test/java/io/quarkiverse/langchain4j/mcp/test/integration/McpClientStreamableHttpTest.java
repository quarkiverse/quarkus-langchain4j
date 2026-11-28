package io.quarkiverse.langchain4j.mcp.test.integration;

import static io.quarkiverse.langchain4j.mcp.test.integration.McpServerHelper.skipTestsIfJbangNotAvailable;
import static io.quarkiverse.langchain4j.mcp.test.integration.McpServerHelper.startServerHttp;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;

@QuarkusTest
public class McpClientStreamableHttpTest {

    private static Process process;

    @BeforeAll
    static void setup() throws Exception {
        skipTestsIfJbangNotAvailable();
        process = startServerHttp("simple_mcp_server.java");
    }

    @AfterAll
    static void teardown() throws Exception {
        if (process != null && process.isAlive()) {
            process.destroyForcibly();
        }
    }

    @Test
    public void callToolOverStreamableHttp() {
        RestAssured.given()
                .get("/streamable-http")
                .then()
                .assertThat()
                .body(Matchers.equalTo("OK"));
    }

    @Test
    public void toolIconsAreListed() {
        RestAssured.given()
                .get("/tool-icons")
                .then()
                .assertThat()
                .body(Matchers.equalTo(
                        "src=https://example.com/icons/echo.png;mimeType=image/png;sizes=48x48,96x96"));
    }

    @Test
    public void resourceIconsAreListed() {
        RestAssured.given()
                .get("/resource-icons")
                .then()
                .assertThat()
                .body(Matchers.equalTo(
                        "name=static-greeting;src=https://example.com/icons/echo.png;mimeType=image/png;sizes=48x48,96x96"));
    }

    @Test
    public void resourceTemplateIconsAreListed() {
        RestAssured.given()
                .get("/resource-template-icons")
                .then()
                .assertThat()
                .body(Matchers.equalTo(
                        "uriTemplate=greeting://{name};src=https://example.com/icons/echo.png;mimeType=image/png;sizes=48x48,96x96"));
    }

    @Test
    public void promptIconsAreListed() {
        RestAssured.given()
                .get("/prompt-icons")
                .then()
                .assertThat()
                .body(Matchers.equalTo(
                        "name=greet;src=https://example.com/icons/echo.png;mimeType=image/png;sizes=48x48,96x96"));
    }

    @Test
    public void readResourceReturnsTextContents() {
        RestAssured.given()
                .get("/read-resource")
                .then()
                .assertThat()
                .body(Matchers.equalTo("Hello from a static resource"));
    }

    @Test
    public void getPromptReturnsRoleAndText() {
        RestAssured.given()
                .get("/get-prompt")
                .then()
                .assertThat()
                .body(Matchers.equalTo("role=USER;text=Hello Ana"));
    }

    @Test
    public void registryClientListsServers() {
        RestAssured.given()
                .get("/registry-servers")
                .then()
                .assertThat()
                .body(Matchers.equalTo(
                        "name=io.example/echo-server;version=1.2.3;repository=https://github.com/example/echo-server;latest=true"));
    }

}
