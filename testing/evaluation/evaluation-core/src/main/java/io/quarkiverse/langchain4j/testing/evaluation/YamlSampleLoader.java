package io.quarkiverse.langchain4j.testing.evaluation;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.NodePath;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * SampleLoader implementation for YAML files.
 * <p>
 * This loader supports loading evaluation samples from YAML files with .yaml or .yml extensions.
 * </p>
 * <p>
 * Expected YAML structure:
 * </p>
 *
 * <pre>{@code
 * - name: "Sample1"
 *   parameters:
 *     - "param1"
 *     - "param2"
 *   expected-output: "output"
 *   tags:
 *     - "tag1"
 * }</pre>
 *
 * <p>
 * This implementation is registered as a Java service (META-INF/services) and is
 * discovered via ServiceLoader. The hybrid discovery in {@link SampleLoaderResolver}
 * ensures this loader is available in all contexts (plain JUnit tests, @QuarkusTest, etc.).
 * </p>
 */
public class YamlSampleLoader implements SampleLoader<Object> {

    /**
     * URL of the JSON Schema describing the YAML sample format.
     */
    public static final String SCHEMA_URL = "https://raw.githubusercontent.com/quarkiverse/quarkus-langchain4j/main/testing/evaluation/evaluation-samples.schema.json";

    private static final String SCHEMA_RESOURCE = "META-INF/quarkus-langchain4j/evaluation-samples.schema.json";

    private static final YAMLMapper YAML_MAPPER = YAMLMapper.builder().build();

    /**
     * Check if this loader supports the given source.
     *
     * @param source source identifier (file path, URL, etc.)
     * @return true if source ends with .yaml or .yml
     */
    @Override
    public boolean supports(String source) {
        return source != null && (source.endsWith(".yaml") || source.endsWith(".yml"));
    }

    /**
     * Load samples from a YAML file.
     *
     * @param source path to the YAML file
     * @param outputType class representing the expected output type
     * @return loaded samples
     * @throws SampleLoadException if loading fails or the file does not follow the schema
     */
    @Override
    public Samples<Object> load(String source, Class<Object> outputType) throws SampleLoadException {
        if (source == null || source.isBlank()) {
            throw new SampleLoadException("Source path must not be null or blank");
        }

        File file = new File(source);
        if (!file.exists()) {
            throw new SampleLoadException("File not found: " + source);
        }

        JsonNode root;
        try {
            root = YAML_MAPPER.readTree(file);
        } catch (JacksonException e) {
            throw new SampleLoadException("Failed to load YAML file: " + source + ": " + e.getOriginalMessage(), e);
        }
        if (root == null || root.isMissingNode() || root.isNull()) {
            throw new SampleLoadException("YAML file is empty or invalid: " + source);
        }

        List<Error> errors = SchemaHolder.SCHEMA.validate(root);
        if (!errors.isEmpty()) {
            throw new SampleLoadException(describe(errors, root, source));
        }

        List<EvaluationSample<Object>> samples = new ArrayList<>();
        for (JsonNode node : root) {
            samples.add(toSample(node));
        }
        return new Samples<>(samples);
    }

    /**
     * Builds a sample from a node that the schema has already validated.
     */
    private static EvaluationSample<Object> toSample(JsonNode node) {
        Parameters parameters = new Parameters();
        for (String parameter : strings(node.get("parameters"))) {
            parameters.add(new Parameter.UnnamedParameter(parameter));
        }
        Object output;
        if (node.has("expected-output")) {
            output = node.get("expected-output").asString();
        } else {
            output = strings(node.get("expected-outputs"));
        }
        List<String> tags = node.has("tags") ? strings(node.get("tags")) : List.of();
        return new EvaluationSample<>(node.get("name").asString(), parameters, output, tags);
    }

    private static List<String> strings(JsonNode array) {
        List<String> result = new ArrayList<>(array.size());
        for (JsonNode element : array) {
            result.add(element.asString());
        }
        return result;
    }

    private static String describe(List<Error> errors, JsonNode root, String source) {
        StringBuilder message = new StringBuilder("Invalid samples in ").append(source).append(':');
        for (Error error : errors) {
            if (error.getEvaluationPath().contains("oneOf") && !"oneOf".equals(error.getKeyword())) {
                continue;
            }
            message.append("\n  - ").append(location(error.getInstanceLocation(), root)).append(": ")
                    .append(error.getMessage());
        }
        return message.append("\nSee the schema: ").append(SCHEMA_URL).toString();
    }

    /**
     * Turns {@code /0/parameters/1} into {@code Sample 'name': parameters[1]}, or {@code Sample #1: ...} when the sample
     * has no usable name.
     */
    private static String location(NodePath path, JsonNode root) {
        if (path.getNameCount() == 0) {
            return "root";
        }
        int index = (Integer) path.getElement(0);
        JsonNode name = root.get(index).get("name");
        StringBuilder location = new StringBuilder();
        if (name != null && name.isString() && !name.asString().isBlank()) {
            location.append("Sample '").append(name.asString()).append('\'');
        } else {
            location.append("Sample #").append(index + 1);
        }
        for (int i = 1; i < path.getNameCount(); i++) {
            Object element = path.getElement(i);
            if (element instanceof Integer) {
                location.append('[').append(element).append(']');
            } else {
                location.append(i == 1 ? ": " : ".").append(element);
            }
        }
        return location.toString();
    }

    /**
     * Get the priority of this loader.
     * <p>
     * YAML loader has default priority (0).
     * </p>
     *
     * @return 0
     */
    @Override
    public int priority() {
        return 0;
    }

    private static final class SchemaHolder {

        private static final Schema SCHEMA = loadSchema();

        private static Schema loadSchema() {
            SchemaRegistryConfig config = SchemaRegistryConfig.builder()
                    .errorMessageKeyword("errorMessage")
                    .locale(Locale.ENGLISH)
                    .build();
            SchemaRegistry registry = SchemaRegistry
                    .builder(SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12))
                    .schemaRegistryConfig(config)
                    .build();
            try (InputStream in = YamlSampleLoader.class.getClassLoader().getResourceAsStream(SCHEMA_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("Missing " + SCHEMA_RESOURCE + " on the classpath");
                }
                return registry.getSchema(in);
            } catch (IOException e) {
                throw new IllegalStateException("Failed to read " + SCHEMA_RESOURCE, e);
            }
        }
    }
}
