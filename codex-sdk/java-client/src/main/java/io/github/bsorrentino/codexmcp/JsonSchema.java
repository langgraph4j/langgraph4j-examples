package io.github.bsorrentino.codexmcp;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public interface JsonSchema {

    static Map<String,Object> outputSchemaMap(Class<?> type) throws JsonProcessingException {
        final var mapper = new ObjectMapper();
        final var json =  outputSchema(mapper, mapper.constructType(Objects.requireNonNull(type, "type")));
        return mapper.readValue(json, new TypeReference<>() {});
    }
    static Map<String,Object> outputSchemaMap(TypeReference<?> typeReference) throws JsonProcessingException {
        final var mapper = new ObjectMapper();
        final var json =  outputSchema(mapper, mapper.constructType(Objects.requireNonNull(typeReference, "typeReference")));
        return mapper.readValue(json, new TypeReference<>() {});
    }

    static String outputSchema(Class<?> type) throws JsonProcessingException {
        final var mapper = new ObjectMapper();
        return outputSchema(mapper, mapper.constructType(Objects.requireNonNull(type, "type")));
    }

    static String outputSchema(TypeReference<?> typeReference) throws JsonProcessingException {
        final var mapper = new ObjectMapper();
        return outputSchema(mapper, mapper.constructType(Objects.requireNonNull(typeReference, "typeReference")));
    }

    private static String outputSchema(ObjectMapper mapper, JavaType type) throws JsonProcessingException {
        // A collection is valid as a property, but Codex requires an object at the root.
        if (!type.isRecordType()) {
            throw new IllegalArgumentException("Codex output schema requires a record root: " + type.toCanonical());
        }
        return mapper.writerWithDefaultPrettyPrinter()
                .writeValueAsString(schemaFor(mapper, type, new HashSet<>()));
    }
    
    private static ObjectNode schemaFor(ObjectMapper mapper, JavaType type, Set<JavaType> ancestors) {
        final var raw = type.getRawClass();
        final var schema = mapper.createObjectNode();

        // Jackson serializes byte arrays as base64 and char arrays as strings by default.
        if (raw == String.class || raw == char.class || raw == Character.class
                || raw == byte[].class || raw == char[].class) {
            return schema.put("type", "string");
        }
        if (raw == boolean.class || raw == Boolean.class) {
            return schema.put("type", "boolean");
        }
        if (raw == byte.class || raw == Byte.class || raw == short.class || raw == Short.class
                || raw == int.class || raw == Integer.class || raw == long.class || raw == Long.class
                || raw == BigInteger.class) {
            return schema.put("type", "integer");
        }
        if (raw == float.class || raw == Float.class || raw == double.class || raw == Double.class
                || raw == BigDecimal.class) {
            return schema.put("type", "number");
        }

        // Arrays and collections share item handling after the string-encoded arrays above.
        if (type.isArrayType() || type.isCollectionLikeType()) {
            schema.put("type", "array");
            schema.set("items", schemaFor(mapper, type.getContentType(), ancestors));
            return schema;
        }
        if (!type.isRecordType()) {
            throw new IllegalArgumentException("Unsupported Codex output type: " + type.toCanonical());
        }

        // Inline schemas cannot represent a cycle; remove finished records so siblings may reuse them.
        if (!ancestors.add(type)) {
            throw new IllegalArgumentException("Recursive Codex output type: " + type.toCanonical());
        }
        try {
            return recordSchema(mapper, type, ancestors);
        } finally {
            ancestors.remove(type);
        }
    }
    private static ObjectNode recordSchema(ObjectMapper mapper, JavaType type, Set<JavaType> ancestors) {
        // Introspect the resolved type rather than the raw class to keep generic property bindings.
        final var output = mapper.getSerializationConfig().introspect(type);
        final var schema = mapper.createObjectNode().put("type", "object");
        final var description = output.getClassAnnotations().get(JsonClassDescription.class);
        if (description != null) {
            schema.put("description", description.value());
        }

        // Build properties and required names together so they cannot drift apart.
        schema.put("additionalProperties", false);
        final var properties = schema.putObject("properties");
        final var required = schema.putArray("required");
        for (var property : output.findProperties()) {
            final var field = schemaFor(mapper, property.getPrimaryType(), ancestors);
            final var fieldDescription = property.getMetadata().getDescription();
            if (fieldDescription != null) {
                field.put("description", fieldDescription);
            }
            properties.set(property.getName(), field);
            required.add(property.getName());
        }
        return schema;
    }

}
