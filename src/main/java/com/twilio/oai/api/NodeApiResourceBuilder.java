package com.twilio.oai.api;

import com.twilio.oai.DirectoryStructureService;
import com.twilio.oai.common.ApplicationConstants;
import com.twilio.oai.common.Utility;
import com.twilio.oai.java.cache.ResourceCacheContext;
import com.twilio.oai.resolver.Resolver;
import com.twilio.oai.resolver.node.NodeCodegenModelResolver;
import com.twilio.oai.template.IApiActionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.openapitools.codegen.CodegenModel;
import org.openapitools.codegen.CodegenOperation;
import org.openapitools.codegen.CodegenParameter;
import org.openapitools.codegen.CodegenProperty;

import static com.twilio.oai.common.ApplicationConstants.HTTP_METHOD;
import static com.twilio.oai.common.ApplicationConstants.STRING;

public class NodeApiResourceBuilder extends FluentApiResourceBuilder {
    public NodeApiResourceBuilder(final IApiActionTemplate template,
                                  final List<CodegenOperation> codegenOperations,
                                  final List<CodegenModel> allModels,
                                  final DirectoryStructureService directoryStructureService) {
        super(template, codegenOperations, allModels, directoryStructureService);
    }

    public NodeApiResourceBuilder(final IApiActionTemplate template,
                                  final List<CodegenOperation> codegenOperations,
                                  final List<CodegenModel> allModels,
                                  final DirectoryStructureService directoryStructureService,
                                  final Map<String, Boolean> toggleMap) {
        super(template, codegenOperations, allModels, directoryStructureService);
        this.toggleMap = toggleMap;
    }

    @Override
    public ApiResourceBuilder updateOperations(final Resolver<CodegenParameter> codegenParameterIResolver) {
        super.updateOperations(codegenParameterIResolver);

        // Percent-encode every path parameter so it stays a single path segment
        // (values are validated with isValidPathParam before the URI is built;
        // encodePathParam encodes every reserved character, per the Twilio API standard).
        if (instancePath != null) instancePath = instancePath.replaceAll("\\$\\{(\\w+)}", "\\${encodePathParam($1)}");
        if (listPath != null) listPath = listPath.replaceAll("\\$\\{(\\w+)}", "\\${encodePathParam($1)}");

        final String apiName = getApiName();
        final String resourceName = apiName + "Instance";
        final boolean isApiV1 = ResourceCacheContext.get() != null && ResourceCacheContext.get().isV1();

        for (final CodegenOperation co : codegenOperationList) {
            co.httpMethod = co.httpMethod.toLowerCase();

            if (co.nickname.startsWith("delete")) {
                addOperationName(co, "Remove");

                // For V1 APIs, check if delete operation has a response model
                boolean hasDeleteResponseModel = isApiV1 && co.responses != null && co.responses.stream()
                    .anyMatch(response -> response.dataType != null && !response.dataType.isEmpty()
                        && response.code.startsWith("2"));

                if (hasDeleteResponseModel) {
                    // Delete returns a response model for V1 APIs
                    co.returnType = resourceName;
                    co.vendorExtensions.put("x-delete-returns-model", true);
                } else {
                    // Delete returns boolean for non-V1 APIs or when no response model exists
                    co.returnType = "boolean";
                    co.produces = null;
                }
            } else if (co.nickname.startsWith("list")) {
                if (!"true".equals(co.vendorExtensions.get("x-is-context-operation"))) {
                    co.vendorExtensions.put("x-is-read-operation", true);
                } else {
                    co.vendorExtensions.remove("x-is-read-operation");
                    // For non-V1 APIs: list operation on an instance path (e.g. /v2/Configurations/{Type})
                    // is classified as a context-operation, losing x-is-read-operation. The WithHttpInfo
                    // template would generate pageWithResponseInfo() which doesn't exist on the version
                    // class. This flag tells the template to use page() + response wrapping instead.
                    if (!isApiV1) {
                        co.vendorExtensions.put("x-is-page-operation", true);
                    }
                }
                // Check if this list operation supports pagination (has meta in response)
                boolean supportsPagination = (Boolean) co.vendorExtensions.getOrDefault("x-supports-pagination", true);
                if (isApiV1 && !supportsPagination) {
                    // For non-paginated Sierra (v1) list operations, return array of instances directly
                    addOperationName(co, "List");
                    co.returnType = resourceName + "[]";
                } else {
                    addOperationName(co, "Page");
                    co.returnType = apiName + "Page";
                }
            } else {
                // Check if operation has a 2xx response with a body schema.
                // APIs like intelligence/v3 CreateRuleExecution return 202 with no body —
                // generating a reference to a non-existent Instance class would cause TS errors.
                boolean hasResponseBody = co.responses != null && co.responses.stream()
                    .anyMatch(response -> response.dataType != null && response.code != null
                        && response.code.startsWith("2"));
                if (hasResponseBody) {
                    co.returnType = resourceName;
                } else {
                    co.returnType = "void";
                    co.vendorExtensions.put("x-no-response-body", true);
                }
            }

            dependents.values().forEach(dependent -> {
                if (dependent.getType().equals(resourceName)) {
                    dependent.setType(resourceName + "Import");
                    dependent.setClassName(resourceName + "Import");
                    dependent.setImportName(resourceName + " as " + dependent.getType());
                }
            });
        }

        return this;
    }

    public ApiResourceBuilder updateResponseModel(Resolver<CodegenProperty> codegenPropertyResolver, NodeCodegenModelResolver codegenModelResolver) {
        final String resourceName = getApiName();
        final boolean isApiV1 = ResourceCacheContext.get() != null && ResourceCacheContext.get().isV1();

        final List<CodegenModel> allResponseModels = codegenOperationList
                .stream()
                .flatMap(co -> co.responses
                        .stream()
                        .filter(response -> !isApiV1 || (response.code != null && response.code.startsWith("2")))
                        .map(response -> response.dataType)
                        .filter(Objects::nonNull)
                        .flatMap(modelName -> getModel(modelName, co).stream())
                        .findFirst()
                        .stream())
                .collect(Collectors.toList());

        // Track all distinct response models for V1 APIs
        Set<CodegenModel> distinctResponseModels = new HashSet<>(allResponseModels);
        this.responseInstanceModels = distinctResponseModels;

        allResponseModels.stream().findFirst().ifPresent(firstModel -> {
            responseModel = firstModel;

            allResponseModels.forEach(model -> {
                codegenModelResolver.resolveResponseModel(model, this);

                // For V1 APIs with multiple response models, use sanitized classname to avoid
                // dot-notation identifiers (e.g. voice.v3.transcription.Foo → VoiceV3TranscriptionFoo).
                // For other cases, rename to resourceName for consistency.
                if (!isApiV1 || distinctResponseModels.size() <= 1) {
                    model.setName(resourceName);
                } else {
                    model.setName(getModelName(model.getClassname()));
                }

                model.getVars().forEach(variable -> {
                    codegenPropertyResolver.resolve(variable, this);

                    // The Instance constructor receives path params positionally, but list/page/create
                    // operations don't know them up front and omit the argument. Where the response body
                    // echoes the param, the Instance can recover it from the parsed property, so record
                    // which response property backs this path param. Params with no backing property are
                    // left unset -- referencing one that doesn't exist would not compile (e.g. voice v2
                    // Configuration, whose path param `type` is absent from its response).
                    instancePathParams
                            .stream()
                            .filter(param -> param.paramName.equals(variable.name))
                            .forEach(param -> param.vendorExtensions.put("x-response-property", variable.name));

                    instancePathParams
                            .stream()
                            .filter(param -> param.paramName.equals(variable.name))
                            .filter(param -> param.dataType.equals(STRING))
                            .filter(param -> !param.dataType.equals(variable.dataType))
                            .forEach(param -> param.vendorExtensions.put("x-stringify", true));
                });

                // Only merge models if not V1 API or if there's only one response model
                if (!isApiV1 && model != responseModel) {
                    // Merge any vars from the model that aren't part of the response model.
                    model.getVars().forEach(variable -> {
                        if (responseModel.getVars().stream().noneMatch(v -> v.getName().equals(variable.getName()))) {
                            responseModel.getVars().add(variable);
                        }
                    });
                }
            });

            // Set name for first model if not V1 or single model
            if (!isApiV1 || distinctResponseModels.size() <= 1) {
                responseModel.setName(resourceName);
            }

            // Add nested models from responseModel
            responseModel.getVars().forEach(variable -> {
                addModel(modelTree, variable.complexType, variable.dataType);

                super.updateDataType(variable.complexType, variable.dataType, (dataTypeWithEnum, dataType) -> {
                    variable.datatypeWithEnum = dataTypeWithEnum;
                    variable.baseType = dataType;
                    Object o = variable.dataType.contains("Enum") ? variable.vendorExtensions.put(
                        "isEnumClass", true) : variable.vendorExtensions.put("isEnumClass", false);
                });
            });

            // For V1 APIs with multiple response models, also add nested models from all other response models
            if (isApiV1 && distinctResponseModels.size() > 1) {
                allResponseModels.forEach(model -> {
                    if (model != responseModel) {
                        model.getVars().forEach(variable -> {
                            addModel(modelTree, variable.complexType, variable.dataType);

                            super.updateDataType(variable.complexType, variable.dataType, (dataTypeWithEnum, dataType) -> {
                                variable.datatypeWithEnum = dataTypeWithEnum;
                                variable.baseType = dataType;
                            });
                        });
                    }
                });
            }
        });

        modelTree.values().forEach(model -> model.setName(getModelName(model.getClassname())));

        return this;
    }


    @Override
    public ApiResourceBuilder updateModel(Resolver<CodegenModel> codegenModelResolver) {
        super.updateModel(codegenModelResolver);
        return this;
    }

    @Override
    protected String getModelName(final String classname) {
        return removeEnumName(classname);
    }

    @Override
    protected String getDataTypeName(final String dataType) {
        return removeEnumName(dataType);
    }

    public String removeEnumName(final String dataType) {
        if (dataType != null && dataType.contains(ApplicationConstants.ENUM)) {
            return getApiName() + Utility.removeEnumName(dataType);
        }

        return dataType;
    }
}
