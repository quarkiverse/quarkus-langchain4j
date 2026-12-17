package io.quarkiverse.langchain4j.testing.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.json.JsonMapper;

class YamlSampleLoaderValidationTest {

    private static final String SCHEMA_SUFFIX = "See the schema: " + YamlSampleLoader.SCHEMA_URL;

    @TempDir
    Path tempDir;

    @Test
    void numericParameter() throws IOException {
        assertFailure("""
                - name: "num"
                  parameters:
                    - 144
                  expected-output: "ok"
                """, "Sample 'num': parameters[0]: integer found, string expected");
    }

    @Test
    void unknownKey() throws IOException {
        assertFailure("""
                - name: "typo"
                  parameters:
                    - "q"
                  expected_output: "ok"
                """,
                "Sample 'typo': property 'expected_output' is not defined in the schema",
                "Sample 'typo': declare exactly one of 'expected-output' or 'expected-outputs'");
    }

    @Test
    void bothExpectedOutputs() throws IOException {
        assertFailure("""
                - name: "b"
                  parameters:
                    - "q"
                  expected-output: "ok"
                  expected-outputs:
                    - "ok"
                """, "Sample 'b': declare exactly one of 'expected-output' or 'expected-outputs'");
    }

    @Test
    void blankNameIsReportedByPosition() throws IOException {
        assertFailure("""
                - name: "fine"
                  parameters: []
                  expected-output: "ok"
                - name: "  "
                  parameters: []
                  expected-output: "ok"
                """, "Sample #2: name: must not be blank");
    }

    @Test
    void rootIsMap() throws IOException {
        assertFailure("""
                name: "single"
                parameters:
                  - "q"
                expected-output: "ok"
                """, "root: object found, array expected");
    }

    @Test
    void reportsEveryErrorOfTheFile() throws IOException {
        SampleLoadException e = assertFailure("""
                - name: "a"
                  parameters:
                    - 1
                  expected-output: "ok"
                - name: "b"
                  parameters:
                    - "q"
                  expected-output: 2
                """,
                "Sample 'a': parameters[0]: integer found, string expected",
                "Sample 'b': expected-output: integer found, string expected");
        assertThat(e.getMessage()).doesNotContain("required property");
    }

    @Test
    void loadsTheShapesTheFormatAllows() throws IOException {
        Samples<Object> samples = load("""
                ---
                - name: "multiline"
                  parameters: []
                  expected-output: |
                    First line
                    Second line
                - name: "several-outputs"
                  parameters:
                    - "query"
                  expected-outputs:
                    - "segment 1"
                    - "segment 2"
                  tags: ["retriever"]
                """);

        assertThat(samples).hasSize(2);
        assertThat(samples.get(0).expectedOutput()).isEqualTo("First line\nSecond line\n");
        assertThat(samples.get(0).parameters().size()).isZero();
        assertThat(samples.get(1).expectedOutput()).isEqualTo(List.of("segment 1", "segment 2"));
        assertThat(samples.get(1).tags()).containsExactly("retriever");
    }

    @Test
    void readsUnquotedScalarsAsStringsLikeEditorsDo() throws IOException {
        // YAML 1.2, used by editors and by the schema, reads these values as strings
        Samples<Object> samples = load("""
                - name: yes
                  parameters:
                    - on
                    - 2024-01-01
                  expected-output: no
                """);

        assertThat(samples.get(0).name()).isEqualTo("yes");
        assertThat(samples.get(0).parameters().get(0, String.class)).isEqualTo("on");
        assertThat(samples.get(0).parameters().get(1, String.class)).isEqualTo("2024-01-01");
        assertThat(samples.get(0).expectedOutput()).isEqualTo("no");
    }

    @Test
    void schemaIdIsTheUrlInMessages() throws IOException {
        String schema = Files.readString(Path.of("..", "evaluation-samples.schema.json"));
        assertThat(JsonMapper.builder().build().readTree(schema).get("$id").asString())
                .isEqualTo(YamlSampleLoader.SCHEMA_URL);
    }

    private SampleLoadException assertFailure(String yaml, String... expectedLines) throws IOException {
        SampleLoadException e = loadFailure(yaml);
        assertThat(e.getMessage()).contains(expectedLines);
        assertThat(e).hasMessageEndingWith(SCHEMA_SUFFIX);
        return e;
    }

    private Samples<Object> load(String yaml) throws IOException {
        Path file = tempDir.resolve("samples.yaml");
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return new YamlSampleLoader().load(file.toString(), Object.class);
    }

    private SampleLoadException loadFailure(String yaml) throws IOException {
        try {
            load(yaml);
        } catch (SampleLoadException e) {
            return e;
        }
        return fail("Expected a SampleLoadException for:%n%s", yaml);
    }
}
