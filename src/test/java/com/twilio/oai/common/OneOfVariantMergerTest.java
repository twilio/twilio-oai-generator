package com.twilio.oai.common;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class OneOfVariantMergerTest {
    private static final String REF = "#/components/schemas/";

    private static Schema ref(String name) {
        return new Schema<>().$ref(REF + name);
    }

    private static Schema object(Map<String, Schema> properties, String... required) {
        Schema schema = new ObjectSchema();
        schema.setProperties(new LinkedHashMap<>(properties));
        if (required.length > 0) {
            schema.setRequired(Arrays.asList(required));
        }
        return schema;
    }

    private static Schema stringEnum(String value) {
        StringSchema schema = new StringSchema();
        schema.setEnum(List.of(value));
        return schema;
    }

    private static Map<String, Schema> props(Object... kv) {
        Map<String, Schema> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], (Schema) kv[i + 1]);
        }
        return map;
    }

    private static OpenAPI actionsSpec() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        schemas.put("send_message_participant", object(props("participantId", new StringSchema(), "address", new StringSchema(), "channel", new StringSchema())));
        schemas.put("send_email_participant", object(props("participantId", new StringSchema(), "address", new StringSchema().format("email"))));
        schemas.put("send_message_content", object(props("text", new StringSchema(), "mediaUrls", new ArraySchema().items(new StringSchema()))));
        schemas.put("send_email_content", object(props("subject", new StringSchema(), "text", new StringSchema()), "subject", "text"));
        schemas.put("send_message_payload", object(props(
                "from", ref("send_message_participant"),
                "to", new ArraySchema().items(ref("send_message_participant")).minItems(1),
                "content", ref("send_message_content")), "from", "to", "content"));
        schemas.put("send_email_payload", object(props(
                "from", ref("send_email_participant"),
                "to", new ArraySchema().items(ref("send_email_participant")).minItems(1).maxItems(1),
                "content", ref("send_email_content")), "from", "to", "content"));
        schemas.put("send_message_action_request", object(props("type", stringEnum("SEND_MESSAGE"), "payload", ref("send_message_payload")), "type", "payload"));
        schemas.put("send_email_action_request", object(props("type", stringEnum("SEND_EMAIL"), "payload", ref("send_email_payload")), "type", "payload"));
        Schema request = new Schema<>();
        request.setOneOf(List.of(ref("send_message_action_request"), ref("send_email_action_request")));
        schemas.put("create_action_request", request);
        return new OpenAPI().components(new Components().schemas(schemas));
    }

    @Test
    public void mergesVariantsWithConflictingObjectProperties() {
        OpenAPI openAPI = actionsSpec();
        OneOfVariantMerger.merge(openAPI);
        Map<String, Schema> schemas = openAPI.getComponents().getSchemas();

        Schema request = schemas.get("create_action_request");
        assertNull(request.getOneOf());
        assertNull("top level stays all-optional like CodegenModelOneOf", request.getRequired());
        assertEquals(List.of("SEND_MESSAGE", "SEND_EMAIL"), ((Schema) request.getProperties().get("type")).getEnum());
        assertEquals(REF + "send_payload", ((Schema) request.getProperties().get("payload")).get$ref());

        Schema payload = schemas.get("send_payload");
        assertEquals(java.util.Set.of("from", "to", "content"), java.util.Set.copyOf(payload.getRequired()));
        assertEquals(REF + "send_participant", ((Schema) payload.getProperties().get("from")).get$ref());
        Schema to = (Schema) payload.getProperties().get("to");
        assertEquals("from and to share one merged participant schema", REF + "send_participant", to.getItems().get$ref());
        assertEquals(Integer.valueOf(1), to.getMinItems());
        assertNull("loosest bound wins", to.getMaxItems());

        Schema participant = schemas.get("send_participant");
        assertEquals(List.of("participantId", "address", "channel"), List.copyOf(participant.getProperties().keySet()));
        assertNull(((Schema) participant.getProperties().get("address")).getFormat());

        Schema content = schemas.get("send_content");
        assertEquals(List.of("text", "mediaUrls", "subject"), List.copyOf(content.getProperties().keySet()));
        assertNull("subject is only required by one variant", content.getRequired());
    }

    @Test
    public void leavesOneOfWithoutConflictsUntouched() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        schemas.put("one", object(props("a", new StringSchema(), "shared", new ArraySchema().items(ref("item")))));
        schemas.put("two", object(props("b", new StringSchema(), "shared", new ArraySchema().items(ref("item")).description("other"))));
        schemas.put("item", object(props("x", new StringSchema())));
        Schema parent = new Schema<>();
        parent.setOneOf(List.of(ref("one"), ref("two")));
        schemas.put("parent", parent);
        OpenAPI openAPI = new OpenAPI().components(new Components().schemas(schemas));

        OneOfVariantMerger.merge(openAPI);

        assertEquals(2, openAPI.getComponents().getSchemas().get("parent").getOneOf().size());
        assertEquals(4, openAPI.getComponents().getSchemas().size());
    }

    @Test
    public void leavesOneOfWithIncompatiblePropertiesUntouched() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        schemas.put("item", object(props("x", new StringSchema())));
        schemas.put("one", object(props("to", new ArraySchema().items(ref("item")))));
        schemas.put("two", object(props("to", ref("item"))));
        Schema parent = new Schema<>();
        parent.setOneOf(List.of(ref("one"), ref("two")));
        schemas.put("parent", parent);
        OpenAPI openAPI = new OpenAPI().components(new Components().schemas(schemas));

        OneOfVariantMerger.merge(openAPI);

        assertEquals(2, openAPI.getComponents().getSchemas().get("parent").getOneOf().size());
    }

    @Test
    public void commonNameUsesSharedPrefixAndSuffix() {
        assertEquals("conversations.v2.send_payload", OneOfVariantMerger.commonName(
                List.of("conversations.v2.send_message_payload", "conversations.v2.send_email_payload"), "fallback"));
        assertEquals("fallback", OneOfVariantMerger.commonName(List.of("alpha", "beta"), "fallback"));
        assertEquals("fallback", OneOfVariantMerger.commonName(List.of("a_x", "a_x_y"), "fallback"));
    }
}
