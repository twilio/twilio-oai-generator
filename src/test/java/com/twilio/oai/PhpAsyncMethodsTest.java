package com.twilio.oai;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.io.FileUtils;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.openapitools.codegen.DefaultGenerator;
import org.openapitools.codegen.config.CodegenConfigurator;

import static com.twilio.oai.common.EnumConstants.Generator;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Guards the asynchronous methods in the generated PHP code.
 *
 * <p>Every operation is generated twice, for example as `create()` and `createAsync()`. Both have to
 * take the same parameters and return the same value, but the templates describe them separately, so
 * a change to only one of them goes unnoticed: the generated code is still valid PHP.
 *
 * <p>Two specs cover the variants of the templates:
 * <ul>
 *   <li>api v2010 -- path params are stored in the `solution` of the list or context.</li>
 *   <li>stores v1 -- a small spec that follows the V1 API standard. List operations receive their
 *   path params as arguments and `delete` can return an instance.</li>
 * </ul>
 */
public class PhpAsyncMethodsTest {
    private static final Path OUT = Path.of("codegen-php-async");
    private static final List<String> OPERATIONS = List.of("create", "fetch", "update", "patch", "delete");

    private static final Pattern METHOD =
            Pattern.compile("public function (\\w+)\\((.*?)\\): \\S+\n    \\{\n(.*?)\n    }\n", Pattern.DOTALL);
    private static final Pattern RESULT =
            Pattern.compile("return (new .*?\\)|true|\\$this->proxy\\(\\)->.*?\\));", Pattern.DOTALL);

    @BeforeClass
    public static void generate() {
        FileUtils.deleteQuietly(OUT.toFile());
        for (final String spec : List.of("src/test/resources/spec/twilio_stores_v1.yaml",
                                         "examples/spec/twilio_api_v2010.yaml")) {
            final CodegenConfigurator configurator = new CodegenConfigurator()
                    .setGeneratorName(Generator.TWILIO_PHP.getValue())
                    .setInputSpec(spec)
                    .setOutputDir(OUT.toString())
                    .setInlineSchemaOptions(Map.of("ARRAY_ITEM_SUFFIX", ""))
                    .addGlobalProperty("apiTests", "false")
                    .addGlobalProperty("apiDocs", "false");
            assertFalse(new DefaultGenerator().opts(configurator.toClientOptInput()).generate().isEmpty());
        }
    }

    @AfterClass
    public static void cleanup() {
        FileUtils.deleteQuietly(OUT.toFile());
    }

    @Test
    public void asyncMethodsMatchTheirSynchronousMethods() throws IOException {
        int compared = 0;
        for (final Path file : phpFiles()) {
            final Map<String, String[]> methods = methods(file);
            for (final String operation : OPERATIONS) {
                final String[] sync = methods.get(operation);
                if (sync == null) {
                    continue;
                }
                final String name = file.getFileName() + " " + operation;
                final String[] async = methods.get(operation + "Async");
                assertNotNull(name + " has no asynchronous variant", async);
                assertEquals(name + " has different parameters", sync[0], async[0]);
                assertEquals(name + " returns a different value",
                             result(sync[1]), result(async[1]).replace(operation + "Async(", operation + "("));
                compared++;
            }
        }
        assertTrue("no operations were generated", compared > 0);
    }

    @Test
    public void listOperationHandsItsPathArgumentsToTheCallback() throws IOException {
        final Path file = phpFiles().stream()
                .filter(path -> path.endsWith("BulkList.php"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("generator did not emit BulkList.php"));

        // A variable missing from `use` is only noticed when the promise resolves.
        final String body = methods(file).get("updateAsync")[1];
        assertTrue("path arguments are not passed to the callback: " + body,
                   body.contains("function (Response $response) use ($storeId, $regionId): "));
    }

    private static List<Path> phpFiles() throws IOException {
        try (Stream<Path> paths = Files.walk(OUT)) {
            return paths.filter(path -> path.toString().endsWith(".php")).collect(Collectors.toList());
        }
    }

    /** Returns the parameters and the body of every public method by its name. */
    private static Map<String, String[]> methods(final Path file) throws IOException {
        final Map<String, String[]> methods = new HashMap<>();
        final Matcher matcher = METHOD.matcher(Files.readString(file));
        while (matcher.find()) {
            methods.put(matcher.group(1), new String[]{matcher.group(2), matcher.group(3)});
        }
        return methods;
    }

    /** Returns what a method returns or its promise resolves to, without whitespace. */
    private static String result(final String body) {
        final Matcher matcher = RESULT.matcher(body);
        assertTrue("no return value found in: " + body, matcher.find());
        return matcher.group(1).replaceAll("\\s+", "");
    }
}
