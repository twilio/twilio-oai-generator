package com.twilio.oai;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.openapitools.codegen.ClientOptInput;
import org.openapitools.codegen.DefaultGenerator;
import org.openapitools.codegen.config.CodegenConfigurator;

import static com.twilio.oai.common.EnumConstants.Generator;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Exercise response selection without a second operation supplying the missing model. */
public class NodeFetchResponseTest {
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    /** Generate a single resource with the given response codes, in declaration order. */
    private String generate(String standard, boolean fetch, ApiResponses responses) throws IOException {
        ClientOptInput input = new CodegenConfigurator()
                .setGeneratorName(Generator.TWILIO_NODE.getValue())
                .setInputSpec("src/test/resources/spec/twilio_frontline_v1.yaml")
                .setOutputDir(temporary.newFolder().toString())
                .addGlobalProperty("apiTests", "false")
                .addGlobalProperty("apiDocs", "false")
                .toClientOptInput();
        OpenAPI spec = input.getOpenAPI();
        spec.getInfo().addExtension("x-twilio", Map.of("apiStandards", standard));
        PathItem path = spec.getPaths().get("/v1/Users/{Sid}");
        if (fetch) {
            path.setPost(null);
            path.getGet().setResponses(responses);
        } else {
            path.setGet(null);
            path.getPost().setResponses(responses);
        }
        File file = new DefaultGenerator().opts(input).generate().stream()
                .filter(f -> f.getName().equals("user.ts")).findFirst().orElseThrow();
        return Files.readString(file.toPath());
    }

    /** Use distinguishable model fields to detect accidental selection of another schema. */
    private ApiResponse model(String property) {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty(property, new StringSchema());
        return new ApiResponse().description("Response").content(new Content()
                .addMediaType("application/json", new MediaType().schema(schema)));
    }

    /** Both SDK methods must return the modeled redirect even when an error appears first. */
    @Test
    public void fetchRedirectsHaveInstances() throws IOException {
        for (String standard : List.of("v0.1", "v1.0")) {
            String source = generate(standard, true, new ApiResponses()
                    .addApiResponse("400", model("problem"))
                    .addApiResponse("302", model("redirect_to")));
            assertTrue(source.contains("Promise<UserInstance>"));
            assertTrue(source.contains("Promise<ApiResponse<UserInstance>>"));
            assertTrue(source.contains("this.redirectTo ="));
            assertFalse(source.contains("this.problem ="));
        }
    }

    /** A modeled 2xx takes precedence regardless of the order of response codes. */
    @Test
    public void successTakesPrecedence() throws IOException {
        String source = generate("v0.1", true, new ApiResponses()
                .addApiResponse("307", model("redirect_to"))
                .addApiResponse("200", model("identity")));
        assertTrue(source.contains("this.identity ="));
        assertFalse(source.contains("this.redirectTo ="));
    }

    /** Neither a bodyless status nor an error schema supplies a fetched instance. */
    @Test
    public void emptyResponsesStayVoid() throws IOException {
        for (String code : List.of("204", "307")) {
            ApiResponses responses = new ApiResponses()
                    .addApiResponse(code, new ApiResponse().description("Empty"))
                    .addApiResponse("404", model("problem"));
            if (code.equals("204")) {
                responses.addApiResponse("307", model("redirect_to"));
            }
            String source = generate("v1.0", true, responses);
            assertTrue(source.contains("Promise<void>"));
            assertTrue(source.contains("Promise<ApiResponse<void>>"));
            assertFalse(source.contains("new UserInstance("));
        }
    }

    /** The SDK accepts redirect payloads for fetch, while writes require a 2xx response. */
    @Test
    public void postDoesNotUseRedirectModel() throws IOException {
        String source = generate("v1.0", false, new ApiResponses()
                .addApiResponse("202", new ApiResponse().description("Accepted"))
                .addApiResponse("307", model("redirect_to")));
        assertTrue(source.contains("Promise<void>"));
        assertFalse(source.contains("new UserInstance("));
    }
}
