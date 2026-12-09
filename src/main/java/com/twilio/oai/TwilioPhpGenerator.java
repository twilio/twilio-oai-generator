package com.twilio.oai;

import com.google.common.collect.ImmutableMap;
import com.samskivert.mustache.Mustache;
import com.twilio.oai.api.PhpApiResourceBuilder;
import com.twilio.oai.api.PhpApiResources;
import com.twilio.oai.api.PhpDomainBuilder;
import com.twilio.oai.common.ApplicationConstants;
import com.twilio.oai.common.EnumConstants;
import com.twilio.oai.common.Utility;
import com.twilio.oai.java.cache.ResourceCache2;
import com.twilio.oai.java.cache.ResourceCacheContext;
import com.twilio.oai.resolver.IConventionMapper;
import com.twilio.oai.resolver.LanguageConventionResolver;
import com.twilio.oai.resolver.common.CodegenModelResolver;
import com.twilio.oai.resolver.php.*;
import com.twilio.oai.resource.ResourceMap;
import com.twilio.oai.template.PhpApiActionTemplate;
import com.twilio.oai.templating.mustache.TitleCamelCaseLambda;
import com.twilio.oai.common.OneOfVariantMerger;
import io.swagger.v3.oas.models.OpenAPI;
import org.openapitools.codegen.CodegenModel;
import org.openapitools.codegen.CodegenOperation;
import org.openapitools.codegen.CodegenParameter;
import org.openapitools.codegen.CodegenProperty;
import org.openapitools.codegen.languages.PhpClientCodegen;
import org.openapitools.codegen.model.ModelMap;
import org.openapitools.codegen.model.ModelsMap;
import org.openapitools.codegen.model.OperationsMap;

import java.util.*;


public class TwilioPhpGenerator extends PhpClientCodegen {
    public static final String VALUES = "values";
    public static final String JSON_INGRESS = "json_ingress";
    private static final String PHP_CONVENTIONAL_MAP_PATH = "config/" + EnumConstants.Generator.TWILIO_PHP.getValue() + ".json";
    private final TwilioCodegenAdapter twilioCodegen;
    private final DirectoryStructureService directoryStructureService = new DirectoryStructureService(
            additionalProperties,
            new ResourceMap(new Inflector()),
            new PhpCaseResolver());
    private final List<CodegenModel> allModels = new ArrayList<>();
    private final Map<String, String> modelFormatMap = new HashMap<>();
    private final IConventionMapper conventionMapper = new LanguageConventionResolver(PHP_CONVENTIONAL_MAP_PATH);
    private final PhpApiActionTemplate phpApiActionTemplate = new PhpApiActionTemplate(this);
    // Track path parameter renames for collision avoidance (e.g., "version" -> "pathVersion")
    private final Map<String, String> pathParamRenames = new HashMap<>();

    @Override
    protected ImmutableMap.Builder<String, Mustache.Lambda> addMustacheLambdas() {
        ImmutableMap.Builder<String, Mustache.Lambda> lambdaBuilder = super.addMustacheLambdas();
        lambdaBuilder.put("customcamelcase", new TitleCamelCaseLambda());
        return lambdaBuilder;
    }

    public TwilioPhpGenerator() {
        super();
        twilioCodegen = new TwilioCodegenAdapter(this, getName());
    }

    @Override
    public String apiFilename(final String templateName, final String tag) {
        return phpApiActionTemplate.apiFilename(templateName, super.apiFilename(templateName, tag));
    }

    @Override
    public String toApiFilename(final String name) {
        String apiFileName = directoryStructureService.toApiFilename(super.toApiFilename(name));
        apiFileName = apiFileName.replace("/Function/", "/TwilioFunction/");
        return apiFileName;
    }

    @Override
    public void processOpts() {
        super.processOpts();
        twilioCodegen.processOpts();
    }

    @Override
    public void preprocessOpenAPI(final OpenAPI openAPI) {
        super.preprocessOpenAPI(openAPI);
        OneOfVariantMerger.merge(openAPI);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void processOpenAPI(final OpenAPI openAPI) {

        String domain = StringHelper.camelize(twilioCodegen.getDomainFromOpenAPI(openAPI));
        String version = StringHelper.camelize(twilioCodegen.getVersionFromOpenAPI(openAPI));
        twilioCodegen.setDomain(domain);
        twilioCodegen.setVersion(version);
        twilioCodegen.setOutputDir(domain, version);
        twilioCodegen.setIsV1ApiStandard(openAPI);
        setSrcBasePath("");

        directoryStructureService.configureResourceFamily(openAPI);
        directoryStructureService.configure(openAPI);

        PhpDomainBuilder.setVersionTemplate(openAPI, directoryStructureService);
    }

    /**
     * Preprocesses codegen parameter to remove unnecessary data and handles parameter name collisions
     * @param parameter the codegen parameter having unprocessed data
     */
    @Override
    public void postProcessParameter(final CodegenParameter parameter) {
        super.postProcessParameter(parameter);
        parameter.dataType = extractDataType(parameter.dataType);
        if(parameter.datatypeWithEnum != null)
            parameter.datatypeWithEnum = extractDataType(parameter.datatypeWithEnum);

        // Handle path parameter name collision with SDK's Version class parameter
        // All Context and Instance constructors have "Version $version" as first parameter,
        // so path parameters named "version" must be renamed to avoid PHP redefinition error
        if (parameter.isPathParam && "version".equalsIgnoreCase(parameter.paramName)) {
            String originalName = parameter.paramName;
            parameter.paramName = "pathVersion";
            parameter.baseName = "pathVersion";
            // Store the rename mapping so we can update path strings later
            pathParamRenames.put(originalName, "pathVersion");
        }
    }

    /**
     * Get the map of path parameter renames for collision avoidance
     * @return map of original parameter name to renamed parameter name
     */
    public Map<String, String> getPathParamRenames() {
        return pathParamRenames;
    }

    /**
     * Preprocesses codegen property to remove unnecessary data
     * @param model the codegen model for the property
     * @param property the codegen property having unprocessed data
     */
    @Override
    public void postProcessModelProperty(CodegenModel model, CodegenProperty property) {
        super.postProcessModelProperty(model, property);
        property.dataType = extractDataType(property.dataType);
        if(property.datatypeWithEnum != null)
            property.datatypeWithEnum = extractDataType(property.datatypeWithEnum);
    }

    @Override
    public Map<String, ModelsMap> postProcessAllModels(Map<String, ModelsMap> allModels) {
        final Map<String, ModelsMap> results = super.postProcessAllModels(allModels);

        Utility.addModelsToLocalModelList(results, this.allModels);
        Utility.setComplexDataMapping(this.allModels, this.modelFormatMap);

        // Return an empty collection so no model files get generated.
        return new HashMap<>();
    }

    @Override
    public OperationsMap postProcessOperationsWithModels(final OperationsMap objs, List<ModelMap> allModels) {
        final OperationsMap results = super.postProcessOperationsWithModels(objs, allModels);
        final List<CodegenOperation> opList = directoryStructureService.processOperations(results);
        PhpApiResources apiResources = processCodegenOperations(opList);
        results.put("resources", apiResources);

        // Generate dynamic instance class files (one per response model)
        generateDynamicInstanceFiles(apiResources, results);

        return results;
    }

    private void generateDynamicInstanceFiles(PhpApiResources apiResources, OperationsMap objs) {
        // Build base context with all properties needed by the template
        Map<String, Object> baseContext = new HashMap<>();
        baseContext.putAll(additionalProperties);
        baseContext.put("resources", apiResources);
        // domainName and version are already in additionalProperties (set by TwilioCodegenAdapter)

        // Get output directory for API files
        String outputDir = apiFileFolder();

        // Generate the dynamic files
        phpApiActionTemplate.generateDynamicFiles(baseContext, outputDir);
    }

    @Override
    public String getName() {
        return EnumConstants.Generator.TWILIO_PHP.getValue();
    }

    @Override
    public String toParamName(final String name) {
        return StringHelper.camelize(twilioCodegen.toParamName(name));
    }

    /**
     * Trims unnecessary OpenAPI part from dataType
     * @param dataType the input datatype
     * @return dataType with //OpenAPI//Client//... removed
     */
    private String extractDataType(String dataType) {
        String[] parts = dataType.split("\\\\");
        return parts[parts.length - 1];
    }

    private PhpApiResources processCodegenOperations(List<CodegenOperation> opList) {
        PhpParameterResolver phpParameterResolver = new PhpParameterResolver(conventionMapper);
        CodegenModelResolver codegenModelResolver = new CodegenModelResolver(conventionMapper, modelFormatMap,
                Arrays.asList(EnumConstants.JavaDataTypes.values()));
        PhpPropertyResolver phpPropertyResolver = new PhpPropertyResolver(conventionMapper);

        // Create the builder and configure it
        PhpApiResourceBuilder builder = new PhpApiResourceBuilder(phpApiActionTemplate, opList, this.allModels, twilioCodegen.getToggles(JSON_INGRESS), phpPropertyResolver);
        builder.addVersionLessTemplates(openAPI, directoryStructureService)
                .updateAdditionalProps(directoryStructureService)
                .updateOperations(phpParameterResolver)
                .updateResponseModel(phpPropertyResolver, codegenModelResolver)
                .updateTemplate()
                .updateApiPath()
                .setImports(directoryStructureService);

        // Build the apiResource
        PhpApiResources apiResources = builder.build();

        // Register dynamic templates for V1 APIs so each response model gets its own file
        // named {model.classname}Instance.php, matching the class name inside
        if (builder.hasDynamicResponseModels()) {
            phpApiActionTemplate.addDynamicTemplates(PhpApiActionTemplate.TEMPLATE_TYPE_INSTANCE_CLASS, apiResources);
        }

        return apiResources;
    }
}
