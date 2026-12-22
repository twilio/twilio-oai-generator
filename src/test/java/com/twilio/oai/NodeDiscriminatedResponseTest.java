package com.twilio.oai;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.Collections2;
import io.swagger.v3.core.util.Yaml;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.openapitools.codegen.DefaultGenerator;
import org.openapitools.codegen.config.CodegenConfigurator;

import static com.twilio.oai.common.EnumConstants.Generator;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Checks the generated Node response against the existing mixed model/dictionary fixture. */
public class NodeDiscriminatedResponseTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    private JsonNode spec;
    private JsonNode response;

    /** Load a fresh spec for each test so mutations are isolated. */
    @Before
    public void loadFixture() throws IOException {
        spec = Yaml.mapper().readTree(new File("examples/spec/twilio_intelligence_v3.yaml"));
        response = spec.at("/components/schemas/OperatorResultsResponseV1");
    }

    /** Regenerate from disk each time, including model flattening and template rendering. */
    private String generate() throws IOException {
        Path input = temporary.getRoot().toPath().resolve("twilio_intelligence_v3.yaml");
        Yaml.mapper().writeValue(input.toFile(), spec);
        CodegenConfigurator config = new CodegenConfigurator()
                .setGeneratorName(Generator.TWILIO_NODE.getValue())
                .setInputSpec(input.toString())
                .setOutputDir(temporary.newFolder().toString())
                .addGlobalProperty("apiTests", "false")
                .addGlobalProperty("apiDocs", "false");
        File resource = new DefaultGenerator().opts(config.toClientOptInput()).generate().stream()
                .filter(f -> f.getName().equals("operatorResult.ts"))
                .findFirst().orElseThrow();
        return Files.readString(resource.toPath());
    }

    /** All four formats have the same wire key. Only the discriminator chooses a constructor. */
    @Test
    public void allOrdersProduceTheSameResource() throws IOException {
        ArrayNode oneOf = (ArrayNode) response.get("oneOf");
        List<JsonNode> members = new ArrayList<>();
        oneOf.forEach(members::add);
        assertEquals(4, members.size());
        String expected = generate();
        assertTrue(expected.contains("switch (payload.output_format)"));
        assertTrue(expected.contains("export class ExtractionResultResultEntities"));
        assertTrue(expected.contains("result: ExtractionResultResult;"));
        assertTrue(expected.contains("[key: string]: unknown;"));
        assertFalse(expected.contains("case \"JSON\":"));
        for (List<JsonNode> order : Collections2.permutations(members)) {
            oneOf.removeAll().addAll(order);
            assertEquals(order.toString(), expected, generate());
        }
    }

    /** A wire discriminator can differ from the model name. */
    @Test
    public void followsExplicitMapping() throws IOException {
        ObjectNode mapping = (ObjectNode) response.at("/discriminator/mapping");
        mapping.set("PLAIN", mapping.remove("TEXT"));
        String source = generate();
        assertTrue(source.contains("case \"PLAIN\":"));
        assertFalse(source.contains("case \"TEXT\":"));
    }

    /** The existing behavior for closed model sets is out of scope. */
    @Test
    public void modelOnlyResponseKeepsDefaultHandling() throws IOException {
        ObjectNode properties = (ObjectNode) spec.at("/components/schemas/JSONResult/properties");
        properties.set("result", spec.at("/components/schemas/TextResult/properties/result"));
        assertFalse(generate().contains("switch (payload.output_format)"));
    }

    /** Do not guess which constructor to call when a variant is missing from the mapping. */
    @Test
    public void incompleteMappingKeepsDefaultHandling() throws IOException {
        ((ObjectNode) response.at("/discriminator/mapping")).remove("TEXT");
        assertFalse(generate().contains("switch (payload.output_format)"));
    }
}
