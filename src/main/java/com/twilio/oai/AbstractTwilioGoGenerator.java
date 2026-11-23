package com.twilio.oai;

import com.twilio.oai.resolver.go.GoCaseResolver;
import com.twilio.oai.resource.ResourceMap;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import com.twilio.oai.common.OneOfVariantMerger;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.openapitools.codegen.CodegenConstants;
import org.openapitools.codegen.CodegenOperation;
import org.openapitools.codegen.CodegenParameter;
import org.openapitools.codegen.CodegenProperty;
import org.openapitools.codegen.languages.GoClientCodegen;
import org.openapitools.codegen.model.ModelMap;
import org.openapitools.codegen.model.ModelsMap;
import org.openapitools.codegen.model.OperationMap;
import org.openapitools.codegen.model.OperationsMap;

import static com.twilio.oai.common.ApplicationConstants.ACCOUNT_SID_VEND_EXT;

public abstract class AbstractTwilioGoGenerator extends GoClientCodegen {
    protected final TwilioCodegenAdapter twilioCodegen;
    protected final DirectoryStructureService directoryStructureService = new DirectoryStructureService(
        additionalProperties,
        new ResourceMap(new Inflector()),
        new GoCaseResolver());

    protected AbstractTwilioGoGenerator() {
        super();

        twilioCodegen = new TwilioCodegenAdapter(this, getName());

        typeMapping.put("integer", "int");
    }

    @Override
    public void processOpts() {
        super.processOpts();

        twilioCodegen.processOpts();

        additionalProperties.put(CodegenConstants.IS_GO_SUBMODULE, true);
        additionalProperties.put(CodegenConstants.ENUM_CLASS_PREFIX, true);
    }

    @Override
    public Map<String, String> createMapping(final String key, final String value) {
        // Optional dependency not needed.
        if (value.equals("github.com/antihax/optional")) {
            return new HashMap<>();
        }

        return super.createMapping(key, value);
    }

    @Override
    public void preprocessOpenAPI(final OpenAPI openAPI) {
        super.preprocessOpenAPI(openAPI);
        OneOfVariantMerger.merge(openAPI);
    }

    @Override
    public void processOpenAPI(final OpenAPI openAPI) {
        super.processOpenAPI(openAPI);

        getOperationStream(openAPI)
            .map(Operation::getParameters)
            .filter(Objects::nonNull)
            .flatMap(Collection::stream)
            .filter(param -> param.getIn().equals("path") && param.getName().equals("AccountSid"))
            .forEach(param -> {
                param.setName("PathAccountSid");
                param.required(false);
                param.in("query");
                param.addExtension(ACCOUNT_SID_VEND_EXT, true);
            });

        // In all other languages, flex and frontline apis are named as 'flex_api' and 'frontline_api'
        // But in Go, initially we followed the convention to use 'flex' and 'frontline' as names
        // This was earlier not an issue because we were reading the api names from spec file path
        // Now, we read it from api server - hence the name is different from what is used in Go
        // So in order to provide backward cmpatibility, we are triming '_api from thee apis
        String domain = StringHelper.toSnakeCase(twilioCodegen.getDomainFromOpenAPI(openAPI));
        int lastIndex = domain.lastIndexOf("_api");
        if(lastIndex > 0)
            domain = domain.substring(0, lastIndex);

        String version = StringHelper.toSnakeCase(twilioCodegen.getVersionFromOpenAPI(openAPI));
        twilioCodegen.setDomain(domain);
        twilioCodegen.setVersion(version);
        twilioCodegen.setIsV1ApiStandard(openAPI);
        twilioCodegen.setOutputDir(domain, version);

        // Make isApiV1 flag available to templates
        // Check if this is a Twilio API Standards v1.0 spec
        if (openAPI.getInfo().getExtensions() != null && openAPI.getInfo().getExtensions().containsKey("x-twilio")) {
            Object xTwilioObj = openAPI.getInfo().getExtensions().get("x-twilio");
            if (xTwilioObj instanceof java.util.Map) {
                java.util.Map<String, Object> xTwilio = (java.util.Map<String, Object>) xTwilioObj;
                String apiStdVersion = (String) xTwilio.get("apiStandards");
                if (com.twilio.oai.common.ApplicationConstants.isV1.test(apiStdVersion)) {
                    additionalProperties.put("isApiV1", true);
                }
            }
        }

        directoryStructureService.configure(openAPI);

        if (directoryStructureService.isVersionLess()) {
            // Clear the template files if given an OpenAPI document that doesn't contain a versioned API. The Go
            // clients do not currently support this.
            clearTemplateFiles();
        }

        // Clear out any tags present. We want all operations in a single API file.
        getOperationStream(openAPI).forEach(operation -> operation.setTags(null));
    }

    protected void clearTemplateFiles() {
        apiTemplateFiles.clear();
        apiDocTemplateFiles.clear();
        modelTemplateFiles.clear();
        modelDocTemplateFiles.clear();
        supportingFiles.clear();
    }

    private Stream<Operation> getOperationStream(final OpenAPI openAPI) {
        return openAPI.getPaths().values().stream().map(PathItem::readOperations).flatMap(Collection::stream);
    }

    @Override
    public void updateCodegenPropertyEnum(final CodegenProperty property) {
        // make sure the inline enums have plain defaults (e.g. string, int, float)
        String enumDefault = null;
        if (property.isEnum && property.defaultValue != null) {
            enumDefault = property.defaultValue;
        }
        super.updateCodegenPropertyEnum(property);
        if (property.isEnum && enumDefault != null) {
            property.defaultValue = enumDefault;
        }
    }

    @Override
    public String toParamName(String name) {
        name = name.replaceAll("[-+.^:,]", "");
        name = twilioCodegen.toParamName(name);
        return super.toVarName(name);
    }

    @SuppressWarnings("unchecked")
    @Override
    public OperationsMap postProcessOperationsWithModels(final OperationsMap objs, List<ModelMap> allModels) {
        final OperationMap objectMap = objs.getOperations();
        final List<CodegenOperation> operations = objectMap.getOperation();
        final List<Map<String, String>> imports = (List<Map<String, String>>) objs.get("imports");

        // HTTP method verb conversion (e.g. PUT => Put).
        operations.forEach(operation -> operation.httpMethod = StringHelper.camelize(operation.httpMethod));

        if (imports != null) {
            // Preserve standard library imports before removing model imports.
            // The codegen may add "time.Time" as a model import that needs to become a "time" stdlib import.
            boolean needsTimeImport = imports.stream().anyMatch(item -> item.get("import").contains("time.Time"));
            // Remove model imports to avoid error.
            imports.removeIf(item -> item.get("import").startsWith(apiPackage()));
            if (needsTimeImport) {
                imports.add(createMapping("import", "time"));
            }
        }

        return objs;
    }

    private Map<String, ModelsMap> filterOutEnumResults(Map<String, ModelsMap> results) {
        HashMap<String, ModelsMap> resultMap = new HashMap<>();
        results.forEach((key, value) -> {
            if (!key.contains("_enum_")) {
                resultMap.put(key, value);
            }
        });
        return resultMap;
    }

    @Override
    public Map<String, ModelsMap> postProcessAllModels(final Map<String, ModelsMap> allModels) {
        return filterOutEnumResults(super.postProcessAllModels(allModels));
    }

    @Override
    public void postProcessParameter(final CodegenParameter parameter) {
        super.postProcessParameter(parameter);

        // Make sure required non-path params get into the options block.
        parameter.required = parameter.required || parameter.isPathParam;
    }

    @Override
    protected ApiResponse findMethodResponse(final ApiResponses responses) {
        final ApiResponse response = super.findMethodResponse(responses);

        if (response != null) {
            return response;
        }

        // If we found no 2XX or default responses, look for 3XX.
        return responses
            .keySet()
            .stream()
            .filter(responseCode -> responseCode.startsWith("3"))
            .findFirst()
            .map(responses::get)
            .orElse(null);
    }

    @Override
    public String toApiName(final String name) {
        return super.toApiName(name + "_api");
    }
}
