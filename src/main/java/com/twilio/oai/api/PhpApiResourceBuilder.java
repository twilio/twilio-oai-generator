package com.twilio.oai.api;

import com.twilio.oai.*;
import com.twilio.oai.common.EnumConstants;
import com.twilio.oai.java.cache.ResourceCacheContext;
import com.twilio.oai.resolver.IConventionMapper;
import com.twilio.oai.resolver.LanguageConventionResolver;
import com.twilio.oai.resolver.Resolver;
import com.twilio.oai.resource.Resource;
import com.twilio.oai.template.IApiActionTemplate;
import com.twilio.oai.template.PhpApiActionTemplate;
import io.swagger.v3.oas.models.OpenAPI;
import org.apache.commons.lang3.StringUtils;
import org.openapitools.codegen.*;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.twilio.oai.common.ApplicationConstants.*;

public class PhpApiResourceBuilder extends ApiResourceBuilder {
    public final static String TAB_WHITESPACES = "    ";
    private final HashSet<String> pathSet = new HashSet<>();
    protected String apiListPath = "";
    protected String apiContextPath = "";
    protected Set<String> sensitiveParamNames = new HashSet<>(Arrays.asList("authorization", "password", "authtoken", "apikey", "apisecret"));

    protected Resolver<CodegenProperty> codegenPropertyIResolver;
    public Set<IJsonSchemaValidationProperties> enums = new HashSet<>();


    private final IConventionMapper conventionMapper =
            new LanguageConventionResolver("config/" + EnumConstants.Generator.TWILIO_PHP.getValue() + ".json");

    public PhpApiResourceBuilder(IApiActionTemplate template, List<CodegenOperation> codegenOperations,
                                  List<CodegenModel> allModels) {
        super(template, codegenOperations, allModels);
    }

    public PhpApiResourceBuilder(IApiActionTemplate template, List<CodegenOperation> codegenOperations, List<CodegenModel> allModels,
                                 Map<String, Boolean> toggleMap, Resolver<CodegenProperty> codegenPropertyResolver) {
        this(template, codegenOperations, allModels);
        this.codegenPropertyIResolver = codegenPropertyResolver;
        this.toggleMap = toggleMap;
    }

    @Override
    public PhpApiResourceBuilder updateTemplate() {
        template.clean();
        template.addSupportVersion();

        resolveNestedModelNameCollisions();

        codegenOperationList.forEach(codegenOperation -> {
            updateNamespaceSubPart(codegenOperation);
            if (metaAPIProperties.containsKey("hasInstanceOperation") && !codegenOperation.vendorExtensions.containsKey("x-ignore"))
                template.add(PhpApiActionTemplate.TEMPLATE_TYPE_CONTEXT);
            if ((boolean) codegenOperation.vendorExtensions.getOrDefault("hasOptionFileParams", false))
                template.add(PhpApiActionTemplate.TEMPLATE_TYPE_OPTIONS);
            template.add(PhpApiActionTemplate.TEMPLATE_TYPE_PAGE);
            template.add(PhpApiActionTemplate.TEMPLATE_TYPE_LIST);

            // For non-V1 APIs, use the regular instance template.
            // For V1 APIs, dynamic templates (added after build()) generate one file per response model
            // with the correct filename ({model.classname}Instance.php) matching the class name.
            boolean isApiV1 = ResourceCacheContext.get() != null && ResourceCacheContext.get().isV1();
            if (!isApiV1) {
                template.add(PhpApiActionTemplate.TEMPLATE_TYPE_INSTANCE);
            }

            // if any operation in current op list(CRUDF) has application/json request body type
            if (!nestedModels.isEmpty())
                template.add(PhpApiActionTemplate.TEMPLATE_TYPE_MODELS);
        });
        return this;
    }

    /**
     * Renames nested model classes whose names collide with generated resource file names
     * (e.g., {apiName}Context, {apiName}List, {apiName}Page, {apiName}Options, {apiName}Instance).
     * Appends "Model" suffix to the colliding class name and updates all references in other models.
     */
    private void resolveNestedModelNameCollisions() {
        String apiName = getApiName();
        Set<String> reservedNames = new HashSet<>(Arrays.asList(
            apiName + "Context",
            apiName + "List",
            apiName + "Page",
            apiName + "Options",
            apiName + "Instance",
            apiName + "Models"
        ));

        Map<String, String> renames = new HashMap<>();
        for (CodegenModel model : nestedModels) {
            if (reservedNames.contains(model.classname)) {
                String newName = model.classname + "Model";
                renames.put(model.classname, newName);
                model.classname = newName;
            }
        }

        if (renames.isEmpty()) return;

        for (CodegenModel model : nestedModels) {
            for (CodegenProperty prop : model.vars) {
                renamePropertyType(prop, renames);
            }
            for (CodegenProperty prop : model.allVars) {
                renamePropertyType(prop, renames);
            }
        }
    }

    private void renamePropertyType(CodegenProperty prop, Map<String, String> renames) {
        String renamed = renames.get(prop.dataType);
        if (renamed != null) {
            prop.dataType = renamed;
        }
        if (prop.complexType != null) {
            renamed = renames.get(prop.complexType);
            if (renamed != null) {
                prop.complexType = renamed;
            }
        }
    }

    /**
     * Returns true if this builder has response models that require dynamic instance
     * class files. For V1 APIs, all response models use dynamic templates so the
     * filename matches the class name ({model.classname}Instance.php).
     */
    public boolean hasDynamicResponseModels() {
        boolean isApiV1 = ResourceCacheContext.get() != null && ResourceCacheContext.get().isV1();
        return isApiV1 && responseInstanceModels != null && !responseInstanceModels.isEmpty();
    }

    /**
     * Returns the instance class name that the Page's buildInstance() should use.
     * For V1 APIs, resolves through the recordKey to find the nested items model
     * (e.g., "ListConfiguration200ResponseConfigurations" instead of "ListConfiguration200Response").
     * For non-V1 APIs, returns null so the template falls back to apiName.
     */
    
    
    
    


    public String getPageInstanceClassName() {
        boolean isApiV1 = ResourceCacheContext.get() != null && ResourceCacheContext.get().isV1();
        if (!isApiV1) {
            return null;
        }
        for (CodegenOperation op : listOperations) {
            boolean isReadOp = (boolean) op.vendorExtensions.getOrDefault("x-is-read-operation", false);
            if (isReadOp && op.returnBaseType != null) {
                Optional<CodegenModel> resolved = this.getModel(op.returnBaseType, op);
                if (resolved.isPresent()) {
                    // Check if the list items are primitives
                    checkListItemsArePrimitive(op, resolved.get());
                    return resolved.get().classname;
                }
                return op.returnBaseType;
            }
        }
        for (CodegenOperation op : instanceOperations) {
            boolean isFetchOp = (boolean) op.vendorExtensions.getOrDefault("x-is-fetch-operation", false);
            if (isFetchOp && op.returnBaseType != null) {
                Optional<CodegenModel> resolved = this.getModel(op.returnBaseType, op);
                if (resolved.isPresent()) {
                    return resolved.get().classname;
                }
                return op.returnBaseType;
            }
        }
        return null;
    }

    /**
     * Check if list items in the response are primitives (string, integer, etc.)
     * Sets vendor extension 'x-list-items-are-primitive' on the operation if true
     */
    private void checkListItemsArePrimitive(CodegenOperation op, CodegenModel responseModel) {
        // Look for the list property in the response model
        // For V1 APIs, the response typically has a property that is an array
        for (CodegenProperty prop : responseModel.vars) {
            if (prop.isArray) {
                // Check if the items in this array are primitives
                // In OpenAPI Generator, primitives have isPrimitiveType = true
                // or the items reference a schema that is a primitive type
                if (prop.items != null) {
                    // Check if items are primitive: string, integer, number, boolean
                    boolean isPrimitive = prop.items.isPrimitiveType ||
                                        "string".equals(prop.items.dataType) ||
                                        "int".equals(prop.items.dataType) ||
                                        "integer".equals(prop.items.dataType) ||
                                        "number".equals(prop.items.dataType) ||
                                        "float".equals(prop.items.dataType) ||
                                        "double".equals(prop.items.dataType) ||
                                        "boolean".equals(prop.items.dataType) ||
                                        "bool".equals(prop.items.dataType);

                    if (isPrimitive) {
                        op.vendorExtensions.put("x-list-items-are-primitive", true);
                        return;
                    }
                }
                // If no items info, check the baseType
                if (prop.baseType != null) {
                    // Check if baseType is a primitive
                    boolean isPrimitive = "string".equals(prop.baseType) ||
                                        "int".equals(prop.baseType) ||
                                        "integer".equals(prop.baseType) ||
                                        "number".equals(prop.baseType) ||
                                        "float".equals(prop.baseType) ||
                                        "double".equals(prop.baseType) ||
                                        "boolean".equals(prop.baseType) ||
                                        "bool".equals(prop.baseType);

                    if (isPrimitive) {
                        op.vendorExtensions.put("x-list-items-are-primitive", true);
                        return;
                    }
                }
            }
        }
    }

    @Override
    public PhpApiResources build() {
        return new PhpApiResources(this);
    }

    @Override
    public IApiResourceBuilder updateApiPath() {
        super.updateApiPath();
        if (!instanceOperations.isEmpty())
            apiContextPath = instanceOperations.get(0).path;
        if (!listOperations.isEmpty())
            apiListPath = listOperations.get(0).path;

        apiContextPath = formatPath(apiContextPath);
        apiListPath = formatPath(apiListPath);

        return this;
    }

    @Override
    public ApiResourceBuilder setImports(DirectoryStructureService directoryStructureService) {
        codegenOperationList.forEach(operation -> {
            if (!pathSet.contains(operation.path)) {
                List<Resource> dependents = new ArrayList<>();
                String operationPath = PathUtils.removeFirstPart(operation.path);

                for (Resource resource : directoryStructureService.getResourceTree().getResources()) {
                    Optional<String> twilioExtension = PathUtils.getTwilioExtension(resource.getPathItem(), "parent");

                    if (operationPath.equals(twilioExtension.orElse(null))) {
                        dependents.add(resource);
                    }
                }

                List<Resource> methodDependents = new ArrayList<>();

                for (Resource dep : dependents) {
                    Optional<String> twilioExtension = PathUtils.getTwilioExtension(dep.getPathItem(), "pathType");

                    if (twilioExtension.isPresent() && twilioExtension.get().equals("instance")) {
                        methodDependents.add(dep);
                    }
                }
                dependents.removeIf(methodDependents::contains);
                dependents.addAll(Optional.ofNullable(methodDependents.stream()).orElse(Stream.empty()).filter(dep ->
                        !dep.getName().endsWith("}") && !dep.getName().endsWith("}.json")).collect(Collectors.toList()));
                List<Object> dependentProperties = new ArrayList<>();
                List<Object> dependentMethods = new ArrayList<>();
                updateDependents(directoryStructureService, methodDependents, dependentMethods);
                updateDependents(directoryStructureService, dependents, dependentProperties);
                if (operation.path.endsWith("}") || operation.path.endsWith("}.json")) {
                    metaAPIProperties.put("contextImportProperties", dependentProperties);
                    metaAPIProperties.put("contextImportMethods", dependentMethods);
                } else {
                    metaAPIProperties.put("listImportProperties", dependentProperties);
                    metaAPIProperties.put("listImportMethods", dependentMethods);
                }
                pathSet.add(operation.path);
            }
        });
        return this;
    }


    private String formatPath(String path) {
        path = PathUtils.removeFirstPart(path);
        path = lowerCasePathParam(path);
        path = formatDate(path);
        return replaceBraces(path);
    }

    private String formatDate(String path) {
        return Pattern.compile("\\{date}").matcher(path).replaceAll("{date->format('Y-m-d')}");
    }

    private String lowerCasePathParam(String path) {
        // Lowercase the first character of path parameters
        // Special case: preserve camelCase for renamed collision params (e.g., pathVersion)
        // that start with lowercase letter followed by uppercase (e.g., "pathX")
        java.util.regex.Matcher matcher = Pattern.compile("\\{(\\w+)\\}").matcher(path);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String param = matcher.group(1);
            // Check if this is a renamed collision param: starts with lowercase, then uppercase
            // (e.g., "pathVersion" but not "AccountSid")
            boolean isRenamedParam = param.length() > 1 &&
                                     Character.isLowerCase(param.charAt(0)) &&
                                     param.substring(1).matches(".*[A-Z].*");

            if (isRenamedParam) {
                // Keep renamed params as-is (e.g., pathVersion)
                String replacement = "{" + param + "}";
                matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(replacement));
            } else {
                // Lowercase first character for all others (e.g., AccountSid -> accountSid)
                String replacement = "{" + param.substring(0, 1).toLowerCase() + param.substring(1) + "}";
                matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(replacement));
            }
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private String replaceBraces(String path) {
        // Values::encodePathParam rejects empty, '.', '..' and '/' (path-parameter injection), then rawurlencodes.
        path = path.replace("{", "' . \\Twilio\\Values::encodePathParam($");
        return path.replace("}", ")\n" + TAB_WHITESPACES + TAB_WHITESPACES + ".'");
    }

    private void updateNamespaceSubPart(CodegenOperation codegenOperation) {
        List<String> filePathArray = new ArrayList<>(Arrays.asList(codegenOperation.baseName.split(PATH_SEPARATOR_PLACEHOLDER)));
        filePathArray = filePathArray.subList(0, filePathArray.size() - 1);
        if (!filePathArray.isEmpty()) {
            final String namespacePath = String.join("\\", filePathArray);
            namespaceSubPart = "\\" + namespacePath;
        }
        namespaceSubPart = namespaceSubPart.replaceAll("\\\\Function$", "\\\\TwilioFunction");
        namespaceSubPart = namespaceSubPart.replaceAll("\\\\Function[\\\\]", "\\\\TwilioFunction\\\\");
    }

    private List<CodegenParameter> filterPagingParams(List<CodegenParameter> queryParams) {
        List<CodegenParameter> nonPagingParams = new ArrayList<>();
        for (CodegenParameter param : queryParams) {
            if (!param.baseName.startsWith("Page")) {
                nonPagingParams.add(param);
            }
        }
        return nonPagingParams;
    }

    @Override
    public ApiResourceBuilder updateOperations(Resolver<CodegenParameter> codegenParameterIResolver) {
        PhpJsonRequestBodyResolver jsonRequestBodyResolver = new PhpJsonRequestBodyResolver(this, codegenPropertyIResolver);
        this.codegenOperationList.forEach(co -> {
            // Apply path parameter renames for collision avoidance (e.g., version -> pathVersion)
            // This must happen before formatPath() is called in updateApiPath()
            if (co.path.contains("{version}")) {
                co.path = co.path.replace("{version}", "{pathVersion}");
            }

            // Special hardcoding for ListOperatorVersions API
            if ("ListOperatorVersions".equals(co.operationId)) {
                co.vendorExtensions.put("x-is-list-operator-versions", true);
            }

            updateNestedContent(co);
            List<String> filePathArray = new ArrayList<>(Arrays.asList(co.baseName.split(PATH_SEPARATOR_PLACEHOLDER)));
            String resourceName = filePathArray.remove(filePathArray.size()-1);

            jsonRequestBodyResolver.setResourceName(resourceName);
            co.allParams.stream()
                    .forEach(item -> {
                        CodegenModel model = getModel(item.dataType);
                        // currently supporting required and conditional parameters only for request body object
                        if (model != null) {
                            model.vendorExtensions.put("x-constructor-required", true);
                            jsonRequestBodyResolver.resolve(item, codegenParameterIResolver);
                        }
                    });
            co.pathParams = co.pathParams.stream()
                    .map(item -> codegenParameterIResolver.resolve(item, this))
                    .collect(Collectors.toList());
            co.queryParams = co.queryParams.stream()
                    .map(item -> codegenParameterIResolver.resolve(item, this))
                    .collect(Collectors.toList());
            List<CodegenParameter> nonPagingParams = filterPagingParams(co.queryParams);
            if (!nonPagingParams.isEmpty()) {
                co.vendorExtensions.put("x-has-non-pagination-params", true);
            }
            co.formParams = co.formParams.stream()
                    .map(item -> codegenParameterIResolver.resolve(item, this))
                    .collect(Collectors.toList());
            co.headerParams = co.headerParams.stream()
                    .map(item -> codegenParameterIResolver.resolve(item, this))
                    .collect(Collectors.toList());
            co.optionalParams = co.optionalParams
                    .stream()
                    .map(item -> codegenParameterIResolver.resolve(item, this))
                    .collect(Collectors.toList());
            co.requiredParams = co.requiredParams
                    .stream()
                    .map(item -> codegenParameterIResolver.resolve(item, this))
                    .collect(Collectors.toList());

            if (co.vendorExtensions.containsKey("x-ignore")) {
                requiredPathParams.addAll(co.pathParams
                        .stream()
                        .filter(PathUtils::isParentParam)
                        .filter(codegenParameter -> requiredPathParams
                                .stream()
                                .noneMatch(param -> param.baseName.equals(codegenParameter.baseName)))
                        .collect(Collectors.toList()));
            } else {
                requiredPathParams.addAll(co.pathParams
                        .stream()
                        .filter(codegenParameter -> requiredPathParams
                                .stream()
                                .noneMatch(param -> param.baseName.equals(codegenParameter.baseName)))
                        .collect(Collectors.toList()));
            }

            co.hasParams = !co.allParams.isEmpty();
            co.hasRequiredParams = !co.requiredParams.isEmpty();

            co.vendorExtensions.putAll(mapOperation(co));

        });
        reorderParams(this);
        this.addOptionFileParams(this);
        categorizeOperations();
        return this;
    }

    // Helper method to check name across casing patterns
    // Converts camelCase, snake_case, kebab-case to a uniform format for comparison
    private String getCaseInsensitiveName(String input) {
        return input.replaceAll("[^a-zA-Z0-9]", "").toLowerCase();
    }

    private void addSensitiveParamExtension(CodegenParameter param, CodegenOperation operation) {
        String paramNameNormalized = getCaseInsensitiveName(param.paramName);
        if (sensitiveParamNames.contains(paramNameNormalized)) {
            param.vendorExtensions.put("x-is-sensitive", true);
            operation.vendorExtensions.put("hasSensitiveParams", true);
        }
    }

    private void addOptionFileParams(ApiResourceBuilder apiResourceBuilder) {
        for (CodegenOperation operation : apiResourceBuilder.codegenOperationList) {
            if (operation.vendorExtensions.containsKey("x-ignore")) continue;
            List<CodegenParameter> optionFileParams = new ArrayList<>();
            List<CodegenParameter> optionalQueryParams = new ArrayList<>();
            List<CodegenParameter> optionalFormParams = new ArrayList<>();
            List<CodegenParameter> optionalHeaderParams = new ArrayList<>();
            Set<String> conditionalParamSet = extractConditionalParams(operation);
            for (CodegenParameter param : operation.optionalParams) {
                if (!param.isPathParam) {
                    if (conditionalParamSet.contains(param.baseName)) {
                        param.vendorExtensions.put("optionFileSeparator", ",");
                        addSensitiveParamExtension(param, operation);
                        if (!(boolean) operation.vendorExtensions.getOrDefault("x-is-read-operation", false) ||
                                !param.baseName.equals("PageSize")) {
                            optionFileParams.add(param);
                        }
                    } else if (param.isQueryParam) {
                        param.vendorExtensions.put("optionFileSeparator", ",");
                        addSensitiveParamExtension(param, operation);
                        if (!(boolean) operation.vendorExtensions.getOrDefault("x-is-read-operation", false) ||
                                !param.baseName.equals("PageSize")) {
                            optionalQueryParams.add(param);
                        }
                    } else if (param.isFormParam) {
                        param.vendorExtensions.put("optionFileSeparator", ",");
                        addSensitiveParamExtension(param, operation);
                        optionalFormParams.add(param);
                    } else if (param.isHeaderParam) {
                        param.vendorExtensions.put("optionFileSeparator", ",");
                        addSensitiveParamExtension(param, operation);
                        optionalHeaderParams.add(param);
                    }
                }
            }
            optionFileParams.addAll(optionalQueryParams);
            optionFileParams.addAll(optionalFormParams);
            optionFileParams.addAll(optionalHeaderParams);
            if (!optionFileParams.isEmpty())
                optionFileParams.get(optionFileParams.size() - 1).vendorExtensions.put("optionFileSeparator", "");
            operation.vendorExtensions.put("optionFileParams", optionFileParams);
            operation.vendorExtensions.put("hasOptionFileParams", !optionFileParams.isEmpty());
        }
    }


    public IApiResourceBuilder addVersionLessTemplates(OpenAPI openAPI, DirectoryStructureService directoryStructureService) {
        if (directoryStructureService.isVersionLess()) {
            String version = PathUtils.getFirstPathPart(codegenOperationList.get(0).path);
            PhpDomainBuilder.setVersionTemplate(openAPI, directoryStructureService, version);
        }
        return this;
    }

    private void reorderParams(ApiResourceBuilder apiResourceBuilder) {
        for (CodegenOperation codegenOperation : apiResourceBuilder.codegenOperationList) {
            rearrangeBeforeAfter(codegenOperation.pathParams);
            rearrangeBeforeAfter(codegenOperation.queryParams);
            rearrangeBeforeAfter(codegenOperation.requiredParams);
            rearrangeBeforeAfter(codegenOperation.optionalParams);
            rearrangeBeforeAfter(codegenOperation.headerParams);
            rearrangeBeforeAfter(codegenOperation.formParams);
            rearrangeBeforeAfter(codegenOperation.allParams);
            rearrangeBeforeAfter(codegenOperation.bodyParams);
        }
    }

    private void rearrangeBeforeAfter(final List<CodegenParameter> parameters) {
        for (int index = 0; index < parameters.size(); index++) {
            CodegenParameter codegenParameter = parameters.get(index);
            if (!StringUtils.isBlank(codegenParameter.paramName) && codegenParameter.paramName.endsWith("Before")) {
                String paramName = codegenParameter.paramName.replace("Before", "");
                if (index > 0 && paramName.equals(parameters.get(index - 1).paramName)) {
                    CodegenParameter codegenParameterToRearrange = parameters.get(index - 1);
                    parameters.set(index, codegenParameterToRearrange);
                    parameters.set(index - 1, codegenParameter);

                    resolveBeforeAfterParamsDataType(parameters, index, paramName, codegenParameter, codegenParameterToRearrange);
                }
            }
        }
    }

    private static void resolveBeforeAfterParamsDataType(List<CodegenParameter> parameters, int index, String paramName, CodegenParameter codegenParameter, CodegenParameter beforeCodegenParameter) {
        String afterParam = paramName + "After";
        if (index < parameters.size() - 1 && afterParam.equals(parameters.get(index + 1).paramName)) {
            CodegenParameter afterCodegenParameter = parameters.get(index + 1);
            afterCodegenParameter.dataType = "string";
            beforeCodegenParameter.dataType = "string";
            codegenParameter.dataType = "string";
        }
    }

    private static Set<String> extractConditionalParams(CodegenOperation operation) {
        Set<String> conditionalParamSet = new HashSet<>();
        Optional<Object> conditional = Optional
                .ofNullable(operation.vendorExtensions)
                .map(ext -> ext.get(TWILIO_EXTENSION_NAME))
                .map(Map.class::cast)
                .map(xTwilio -> xTwilio.get("conditional"));
        if (conditional.isPresent()) {
            List<List<String>> conditionalParams = (List<List<String>>) conditional.get();
            for (List<String> paramList : conditionalParams) {
                for (String conditionalParam : paramList) {
                    conditionalParam = StringHelper.toFirstLetterLower(conditionalParam);
                    String[] wordList = conditionalParam.split("_");
                    conditionalParam = "";
                    for (String word : wordList) {
                        conditionalParam += Character.toUpperCase(word.charAt(0)) + word.substring(1);
                    }
                    conditionalParamSet.add(conditionalParam);
                }
            }
        }
        return conditionalParamSet;
    }

    @Override
    public ApiResourceBuilder updateResponseModel(Resolver<CodegenProperty> codegenPropertyResolver) {
        if (ResourceCacheContext.get().isV1()) {
            updateResponseModelV1(codegenPropertyResolver);
            return this;
        }
        List<CodegenModel> responseModels = new ArrayList<>();
        Set<CodegenModel> responseInstanceModels = new HashSet<>();
        codegenOperationList.forEach(codegenOperation -> {
            codegenOperation.responses
                    .stream()
                    .filter(response -> SUCCESS.test(Integer.parseInt(response.code.trim())))
                    .map(response -> response.baseType)
                    .filter(Objects::nonNull)
                    .map(modelName -> this.getModel(modelName, codegenOperation))
                    .flatMap(Optional::stream)
                    .forEach(item -> {
                        item.allVars.stream().filter(var -> var.isModel && var.dataFormat == null).forEach(this::setDataFormatForNestedProperties);
                        item.vars.stream().filter(var -> var.isModel && var.dataFormat == null).forEach(this::setDataFormatForNestedProperties);
                        item.vars.forEach(e -> codegenPropertyResolver.resolve(e, this));
                        item.allVars.forEach(e -> codegenPropertyResolver.resolve(e, this));
                        responseModels.add(item);
                        responseInstanceModels.add(item);
                    });
        });
        this.responseInstanceModels = responseInstanceModels;
        this.apiResponseModels = getDistinctResponseModel(responseModels);
        return this;
    }

    private void updateResponseModelV1(Resolver<CodegenProperty> codegenPropertyResolver) {
        Set<CodegenModel> responseInstanceModels = new HashSet<>();

        codegenOperationList.forEach(codegenOperation -> {
            String operationId = codegenOperation.operationId.toLowerCase();
            if (operationId.isEmpty()) {
                throw new RuntimeException("PHP: Operation ID is missing for an operation.");
            }

            codegenOperation.responses
                    .stream()
                    .filter(response -> SUCCESS.test(Integer.parseInt(response.code.trim())))
                    .forEach(response -> {
                        String modelName = response.baseType;
                        if (modelName == null) {
                            return;
                        }

                        Optional<CodegenModel> responseModel = this.getModel(modelName, codegenOperation);
                        if (responseModel.isEmpty()) {
                            return;
                        }

                        CodegenModel codegenModel = responseModel.get();

                        // Discover nested models from response properties
                        for (CodegenProperty property : codegenModel.vars) {
                            recursivelyResolveV1(property);
                        }

                        // Set data format for nested properties (same as non-V1 path)
                        codegenModel.allVars.stream()
                                .filter(var -> var.isModel && var.dataFormat == null)
                                .forEach(this::setDataFormatForNestedProperties);
                        codegenModel.vars.stream()
                                .filter(var -> var.isModel && var.dataFormat == null)
                                .forEach(this::setDataFormatForNestedProperties);

                        // Resolve properties through PHP property resolver (handles enums -> string, etc.)
                        codegenModel.vars.forEach(e -> codegenPropertyResolver.resolve(e, this));
                        codegenModel.allVars.forEach(e -> codegenPropertyResolver.resolve(e, this));

                        // Handle delete operations with response body
                        if (operationId.startsWith("delete") && hasDeleteBody(response)) {
                            codegenOperation.vendorExtensions.put(X_DELETE_HAS_BODY, true);
                        }

                        responseInstanceModels.add(codegenModel);
                    });
        });

        this.responseInstanceModels = responseInstanceModels;
    }

    /**
     * Recursively discover nested models from response properties.
     * Enums are skipped — they are resolved to string by PhpPropertyResolver.
     */
    private void recursivelyResolveV1(CodegenProperty codegenProperty) {
        // Enums in PHP are resolved to string by the property resolver; skip them here
        if (CodegenUtils.isPropertySchemaEnum(codegenProperty)) {
            return;
        }

        String modelName = codegenProperty.dataType;

        // Extract base type from container (e.g. "List<Foo>" -> "Foo")
        if (modelName != null && modelName.startsWith(LIST_START)) {
            modelName = modelName.substring(LIST_START.length(), modelName.length() - LIST_END.length());
        }

        Optional<CodegenModel> model = getModelByClassname(modelName);
        if (model.isEmpty()) {
            return;
        }

        CodegenModel codegenModel = model.get();
        if (codegenModel.getFormat() != null) {
            return;
        }

        for (CodegenProperty property : codegenModel.vars) {
            recursivelyResolveV1(property);
        }

        String finalModelName = modelName;
        if (nestedModels.stream().noneMatch(m -> m.classname.equals(finalModelName))) {
            nestedModels.add(codegenModel);
        }
    }

    private boolean hasDeleteBody(CodegenResponse response) {
        String statusCode = response.code.trim();
        if ("204".equals(statusCode) || "205".equals(statusCode) || "304".equals(statusCode)) {
            return false;
        }
        return response.getContent() != null && !response.getContent().isEmpty();
    }

    private void setDataFormatForNestedProperties(CodegenProperty codegenProperty) {
        String ref = codegenProperty.getRef();
        if(ref == null)
            return;
        ref = ref.replaceFirst("#/components/schemas/", "");
        Optional<CodegenModel> model = this.getModelbyName(ref);
        model.ifPresent(item -> codegenProperty.dataFormat = item.getFormat());
    }
}
