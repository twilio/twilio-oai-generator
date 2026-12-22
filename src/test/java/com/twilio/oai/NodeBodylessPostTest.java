package com.twilio.oai;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import io.swagger.v3.oas.models.responses.ApiResponses;
import org.apache.commons.io.FileUtils;
import org.junit.Test;
import org.openapitools.codegen.ClientOptInput;
import org.openapitools.codegen.DefaultGenerator;
import org.openapitools.codegen.config.CodegenConfigurator;

import static com.twilio.oai.common.EnumConstants.Generator;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Exercise the normal and HTTP-info methods generated for the same POST. */
public class NodeBodylessPostTest {
    private static final String DEFAULT = "/v2/Configurations/{Type}/Default";

    /** The Voice API pairs a bodyless 204 POST with a JSON GET on the same resource. */
    @Test
    public void bodylessPostKeepsGetOnTheFetchPath() throws Exception {
        final String resource = generate("204", false);
        assertBodylessPost(resource);
        assertTrue(resource.contains("operationVersion.fetch("));
        assertTrue(resource.contains("operationVersion.fetchWithResponseInfo<"));
    }

    /** A 202 can acknowledge work with or without a response model. */
    @Test
    public void acceptedPostUsesTheResponseSchema() throws Exception {
        assertBodylessPost(generate("202", false));
        final String resource = generate("202", true);
        assertTrue(resource.contains("operationVersion.create("));
        assertTrue(resource.contains("operationVersion.createWithResponseInfo<"));
    }

    private static void assertBodylessPost(final String resource) {
        assertEquals(2, resource.lines().filter(line ->
                line.contains(".createWithoutResponseBody(")).count());
        assertTrue(resource.contains(".then(response => response.body)"));
    }

    /** Reuse the existing Voice fixture and vary only the successful POST response. */
    private static String generate(final String status, final boolean withModel) throws Exception {
        final Path out = Files.createTempDirectory("node-bodyless");
        try {
            final ClientOptInput input = new CodegenConfigurator()
                    .setGeneratorName(Generator.TWILIO_NODE.getValue())
                    .setInputSpec("src/test/resources/spec/twilio_voice_v2.yaml")
                    .setOutputDir(out.toString())
                    .addGlobalProperty("apiTests", "false")
                    .addGlobalProperty("apiDocs", "false")
                    .toClientOptInput();
            final ApiResponses responses = input.getOpenAPI().getPaths().get(DEFAULT).getPost().getResponses();
            final var empty = responses.remove("204");
            final var model = input.getOpenAPI().getPaths().get(DEFAULT).getGet().getResponses().get("200");
            responses.addApiResponse(status, withModel ? model : empty);
            new DefaultGenerator().opts(input).generate();
            try (Stream<Path> paths = Files.walk(out)) {
                return Files.readString(paths
                        .filter(path -> path.getFileName().toString().equals("default.ts"))
                        .findFirst().orElseThrow());
            }
        } finally {
            FileUtils.deleteDirectory(out.toFile());
        }
    }
}
