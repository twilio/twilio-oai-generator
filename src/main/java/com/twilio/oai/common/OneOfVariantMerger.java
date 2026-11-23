package com.twilio.oai.common;

import com.twilio.oai.LoggerUtil;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.openapitools.codegen.utils.ModelUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Merges oneOf variants whose properties collide with different types into a single object schema.
 *
 * <p>Twilio helper libraries flatten a oneOf model into one class holding the union of the variants'
 * properties (see {@code CodegenModelOneOf}). That only works when the variants have disjoint property
 * names. A discriminated union such as
 *
 * <pre>
 * CreateActionRequest:
 *   oneOf:
 *     - SendMessageActionRequest  { type: [SEND_MESSAGE], payload: SendMessagePayload }
 *     - SendEmailActionRequest    { type: [SEND_EMAIL],   payload: SendEmailPayload }
 * </pre>
 *
 * has a {@code payload} property in every variant with a different type, so the flattened class kept
 * only one of them (first variant in Java/C#, last variant in Node/Python/Ruby/PHP) and the other
 * variant could not be expressed with the SDK.
 *
 * <p>This pass runs before code generation and, only for oneOf schemas that have such a conflict,
 * rewrites the schema into a plain object whose properties are the deep merge of all variants:
 * <ul>
 *   <li>properties present in a single variant are copied as-is;</li>
 *   <li>colliding object properties are merged recursively into a new component schema;</li>
 *   <li>colliding array properties have their item schemas merged;</li>
 *   <li>colliding enum properties get the union of their values;</li>
 *   <li>a property is required only if it is required in every variant.</li>
 * </ul>
 * oneOf schemas without conflicting properties are left untouched, so existing generation is unchanged.
 */
public class OneOfVariantMerger {
    private static final String CLASS_NAME = OneOfVariantMerger.class.getName();
    private static final String REF_PREFIX = "#/components/schemas/";
    private static final String SEPARATORS = "._-";

    private final OpenAPI openAPI;
    private final Map<String, Schema> schemas;
    // Memoizes merged component names by the source schema refs they were built from.
    private final Map<String, String> mergedSchemaNames = new HashMap<>();

    private OneOfVariantMerger(final OpenAPI openAPI) {
        this.openAPI = openAPI;
        this.schemas = openAPI.getComponents().getSchemas();
    }

    public static void merge(final OpenAPI openAPI) {
        if (openAPI == null || openAPI.getComponents() == null || openAPI.getComponents().getSchemas() == null) {
            return;
        }
        new OneOfVariantMerger(openAPI).mergeConflictingOneOfs();
    }

    private void mergeConflictingOneOfs() {
        for (Map.Entry<String, Schema> entry : new ArrayList<>(schemas.entrySet())) {
            Schema schema = entry.getValue();
            if (schema == null || schema.getOneOf() == null || schema.getOneOf().size() < 2) {
                continue;
            }
            List<Schema> variants = resolveObjectVariants(schema.getOneOf());
            if (variants == null || !hasConflictingProperties(variants)) {
                continue;
            }
            if (!canMergeObjects(variants, new HashSet<>())) {
                // e.g. a property that is an array in one variant and an object in another. Leave the schema
                // untouched so the language specific oneOf handling (e.g. falling back to Object) still applies.
                LoggerUtil.logWarning(CLASS_NAME, "Skipping oneOf merge for schema " + entry.getKey()
                        + ": variants have properties with incompatible types.");
                continue;
            }
            LoggerUtil.logInfo(CLASS_NAME, "Merging oneOf variants with conflicting properties for schema: "
                    + entry.getKey());
            schemas.put(entry.getKey(), flatten(schema, variants, entry.getKey()));
        }
    }

    /**
     * Returns the resolved variant schemas when every variant is a plain object schema, otherwise null.
     */
    private List<Schema> resolveObjectVariants(final List<Schema> oneOf) {
        List<Schema> variants = new ArrayList<>();
        for (Schema variant : oneOf) {
            Schema resolved = resolve(variant);
            if (!isPlainObject(resolved)) {
                return null;
            }
            variants.add(resolved);
        }
        return variants;
    }

    private boolean hasConflictingProperties(final List<Schema> variants) {
        Map<String, Schema> seen = new HashMap<>();
        for (Schema variant : variants) {
            for (Map.Entry<String, Schema> property : ((Map<String, Schema>) variant.getProperties()).entrySet()) {
                Schema existing = seen.putIfAbsent(property.getKey(), property.getValue());
                if (existing != null && !isSameType(existing, property.getValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Two property schemas are the "same type" when they reference the same component, or are both
     * primitives of the same type (format and enum values may differ; they are merged by {@link #mergePrimitiveProperty}).
     */
    private boolean isSameType(final Schema a, final Schema b) {
        if (a.get$ref() != null || b.get$ref() != null) {
            return Objects.equals(a.get$ref(), b.get$ref());
        }
        boolean aArray = ModelUtils.isArraySchema(a);
        boolean bArray = ModelUtils.isArraySchema(b);
        if (aArray || bArray) {
            // Arrays only differ when their item types do; descriptions/bounds are not a type conflict.
            return aArray && bArray && a.getItems() != null && b.getItems() != null
                    && isSameType(a.getItems(), b.getItems());
        }
        if (isPlainObject(a) || isPlainObject(b)) {
            return Objects.equals(a, b);
        }
        return Objects.equals(a.getType(), b.getType());
    }

    /**
     * Dry run of {@link #mergeProperties}: true when every colliding property can be merged without
     * picking one variant's type over another's.
     */
    private boolean canMerge(final List<Schema> candidates, final Set<String> visiting) {
        Schema first = candidates.get(0);
        if (candidates.size() == 1 || candidates.stream().allMatch(c -> c.get$ref() != null
                && Objects.equals(c.get$ref(), first.get$ref()))) {
            return true;
        }
        List<Schema> resolved = new ArrayList<>();
        candidates.forEach(c -> resolved.add(resolve(c)));
        if (resolved.stream().allMatch(this::isPlainObject)) {
            String key = candidates.stream().map(c -> String.valueOf(c.get$ref())).reduce("", String::concat);
            // Recursive schemas: assume mergeable while already being checked higher up the stack.
            return !visiting.add(key) || canMergeObjects(resolved, visiting);
        }
        if (resolved.stream().allMatch(ModelUtils::isArraySchema)) {
            List<Schema> items = new ArrayList<>();
            resolved.forEach(array -> items.add(array.getItems()));
            return items.stream().noneMatch(Objects::isNull) && canMerge(items, visiting);
        }
        return resolved.stream().allMatch(s -> isSameType(s, resolved.get(0)));
    }

    private boolean canMergeObjects(final List<Schema> objects, final Set<String> visiting) {
        Map<String, List<Schema>> propertiesByName = new LinkedHashMap<>();
        for (Schema object : objects) {
            ((Map<String, Schema>) object.getProperties())
                    .forEach((name, property) -> propertiesByName.computeIfAbsent(name, k -> new ArrayList<>()).add(property));
        }
        return propertiesByName.values().stream().allMatch(group -> canMerge(group, visiting));
    }

    /**
     * Builds a plain object schema replacing {@code source} (a oneOf schema) that holds the merged variants.
     * A new schema is returned instead of mutating {@code source} because the parser represents oneOf
     * schemas as ComposedSchema, which some generators (e.g. Go) treat as composed even without oneOf
     * and then emit no fields.
     * Top level properties are all optional, matching the existing oneOf flattening in CodegenModelOneOf,
     * so the generated builders/constructors of already published oneOf models do not change.
     */
    private Schema flatten(final Schema source, final List<Schema> variants, final String nameHint) {
        Schema merged = mergeObjects(variants, nameHint);
        merged.setTitle(source.getTitle());
        merged.setDescription(source.getDescription());
        merged.setExample(source.getExample());
        merged.setNullable(source.getNullable());
        merged.setExtensions(source.getExtensions());
        merged.setRequired(null);
        return merged;
    }

    private Schema mergeObjects(final List<Schema> objects, final String nameHint) {
        Map<String, List<Schema>> propertiesByName = new LinkedHashMap<>();
        for (Schema object : objects) {
            ((Map<String, Schema>) object.getProperties())
                    .forEach((name, property) -> propertiesByName.computeIfAbsent(name, k -> new ArrayList<>()).add(property));
        }

        Map<String, Schema> properties = new LinkedHashMap<>();
        propertiesByName.forEach((name, candidates) ->
                properties.put(name, mergeProperties(candidates, nameHint + "_" + name)));

        // A property is required only when every variant requires it.
        Set<String> required = null;
        for (Schema object : objects) {
            Set<String> objectRequired = object.getRequired() == null
                    ? new LinkedHashSet<>() : new LinkedHashSet<>(object.getRequired());
            if (required == null) {
                required = objectRequired;
            } else {
                required.retainAll(objectRequired);
            }
        }

        Schema merged = new Schema<>();
        merged.setType("object");
        merged.setProperties(properties);
        if (required != null && !required.isEmpty()) {
            merged.setRequired(new ArrayList<>(required));
        }
        Schema first = objects.get(0);
        merged.setAdditionalProperties(first.getAdditionalProperties());
        return merged;
    }

    private Schema mergeProperties(final List<Schema> candidates, final String nameHint) {
        Schema first = candidates.get(0);
        if (candidates.size() == 1 || candidates.stream().allMatch(c -> Objects.equals(c.get$ref(), first.get$ref())
                && c.get$ref() != null)) {
            return first;
        }

        List<Schema> resolved = new ArrayList<>();
        candidates.forEach(c -> resolved.add(resolve(c)));

        if (resolved.stream().allMatch(this::isPlainObject)) {
            return mergeObjectProperty(candidates, resolved, nameHint);
        }
        if (resolved.stream().allMatch(ModelUtils::isArraySchema)) {
            return mergeArrayProperty(resolved, nameHint);
        }
        if (resolved.stream().allMatch(s -> isSameType(s, resolved.get(0)))) {
            return mergePrimitiveProperty(resolved);
        }

        LoggerUtil.logWarning(CLASS_NAME, "Cannot merge oneOf property '" + nameHint
                + "' with incompatible types, keeping the first variant's definition.");
        return first;
    }

    /**
     * Merges object-typed properties into a new component schema and returns a $ref to it.
     */
    private Schema mergeObjectProperty(final List<Schema> candidates, final List<Schema> resolved, final String nameHint) {
        List<String> sourceNames = new ArrayList<>();
        for (Schema candidate : candidates) {
            sourceNames.add(candidate.get$ref() != null ? ModelUtils.getSimpleRef(candidate.get$ref()) : null);
        }
        String memoKey = sourceNames.contains(null) ? null : String.join("|", sourceNames);
        if (memoKey != null && mergedSchemaNames.containsKey(memoKey)) {
            return new Schema<>().$ref(REF_PREFIX + mergedSchemaNames.get(memoKey));
        }

        String candidateName = memoKey != null ? commonName(sourceNames, nameHint) : nameHint;
        // Never shadow an unrelated schema that already uses the derived name; use the property path instead.
        String name = uniqueName(schemas.containsKey(candidateName) ? nameHint : candidateName);
        if (memoKey != null) {
            mergedSchemaNames.put(memoKey, name);
        }
        // Register the name before recursing so self-referencing schemas resolve to it.
        Schema merged = mergeObjects(resolved, name);
        Schema first = resolved.get(0);
        merged.setDescription(first.getDescription());
        merged.setTitle(null);
        schemas.put(name, merged);
        return new Schema<>().$ref(REF_PREFIX + name);
    }

    private Schema mergeArrayProperty(final List<Schema> arrays, final String nameHint) {
        List<Schema> items = new ArrayList<>();
        arrays.forEach(array -> items.add(array.getItems()));
        Schema first = arrays.get(0);

        Schema merged = new Schema<>();
        merged.setType("array");
        merged.setDescription(first.getDescription());
        merged.setItems(mergeProperties(items, nameHint));
        // Keep the loosest bounds so that every variant's payload stays valid.
        merged.setMinItems(arrays.stream().map(Schema::getMinItems).anyMatch(Objects::isNull) ? null
                : arrays.stream().map(Schema::getMinItems).min(Integer::compare).orElse(null));
        merged.setMaxItems(arrays.stream().map(Schema::getMaxItems).anyMatch(Objects::isNull) ? null
                : arrays.stream().map(Schema::getMaxItems).max(Integer::compare).orElse(null));
        return merged;
    }

    private Schema mergePrimitiveProperty(final List<Schema> primitives) {
        Schema first = primitives.get(0);
        boolean sameFormat = primitives.stream().allMatch(s -> Objects.equals(s.getFormat(), first.getFormat()));
        if (sameFormat && primitives.stream().allMatch(s -> s.getEnum() == null)) {
            return first;
        }
        Set<Object> values = new LinkedHashSet<>();
        for (Schema primitive : primitives) {
            if (primitive.getEnum() == null) {
                // One variant accepts any value, so the merged property cannot be an enum.
                values = null;
                break;
            }
            values.addAll(primitive.getEnum());
        }

        Schema merged = new Schema<>();
        merged.setType(first.getType());
        // Differing formats (e.g. "email" vs none) cannot both hold, so fall back to the plain type.
        merged.setFormat(sameFormat ? first.getFormat() : null);
        merged.setDescription(first.getDescription());
        merged.setExample(first.getExample());
        if (values != null) {
            merged.setEnum(new ArrayList<>(values));
        }
        return merged;
    }

    private Schema resolve(final Schema schema) {
        Schema resolved = ModelUtils.getReferencedSchema(openAPI, schema);
        return resolved != null ? resolved : schema;
    }

    private boolean isPlainObject(final Schema schema) {
        return schema != null
                && schema.getProperties() != null && !schema.getProperties().isEmpty()
                && schema.getOneOf() == null && schema.getAnyOf() == null && schema.getAllOf() == null;
    }

    /**
     * Builds a readable name from the common prefix and suffix of the source schema names, e.g.
     * {@code conversations.v2.send_message_payload} + {@code conversations.v2.send_email_payload}
     * becomes {@code conversations.v2.send_payload}. Falls back to {@code fallback} when the names
     * share nothing useful.
     */
    static String commonName(final List<String> names, final String fallback) {
        String first = names.get(0);
        int prefixEnd = first.length();
        int suffixLength = first.length();
        for (String name : names.subList(1, names.size())) {
            prefixEnd = Math.min(prefixEnd, commonPrefixLength(first, name));
            suffixLength = Math.min(suffixLength, commonSuffixLength(first, name));
        }
        // Cut the prefix back to just after a separator and the suffix forward to a separator.
        while (prefixEnd > 0 && SEPARATORS.indexOf(first.charAt(prefixEnd - 1)) < 0) {
            prefixEnd--;
        }
        int suffixStart = first.length() - suffixLength;
        while (suffixStart < first.length() && SEPARATORS.indexOf(first.charAt(suffixStart)) < 0) {
            suffixStart++;
        }
        if (suffixStart < prefixEnd) {
            return fallback;
        }
        String prefix = first.substring(0, prefixEnd);
        String suffix = suffixStart < first.length() ? first.substring(suffixStart + 1) : "";
        if (prefix.isEmpty() || suffix.isEmpty()) {
            return fallback;
        }
        String name = prefix + suffix;
        return names.contains(name) ? fallback : name;
    }

    private static int commonPrefixLength(final String a, final String b) {
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        return i;
    }

    private static int commonSuffixLength(final String a, final String b) {
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(a.length() - 1 - i) == b.charAt(b.length() - 1 - i)) {
            i++;
        }
        return i;
    }

    private String uniqueName(final String base) {
        String name = base;
        int i = 2;
        while (schemas.containsKey(name)) {
            name = base + "_" + i++;
        }
        return name;
    }
}
