package com.shaft.pilot.json;

import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Deterministic validator for the JSON Schema subset shared by supported providers.
 */
public final class JsonSchemaValidator {
    private JsonSchemaValidator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Validates a payload against the supported schema subset.
     *
     * @param schema JSON schema
     * @param payload candidate payload
     * @return validation errors; empty when valid
     */
    public static List<String> validate(JsonNode schema, JsonNode payload) {
        List<String> errors = new ArrayList<>();
        validateNode(schema, payload, "$", errors);
        return List.copyOf(errors);
    }

    private static void validateNode(JsonNode schema, JsonNode value, String path, List<String> errors) {
        if (!isSchemaObject(schema)) {
            return;
        }
        if (!matchesType(schema.get("type"), value)) {
            errors.add(path + " does not match the required type.");
            return;
        }
        validateEnum(schema.get("enum"), value, path, errors);
        validateTypedValue(schema, value, path, errors);
    }

    private static boolean isSchemaObject(JsonNode schema) {
        return schema != null && !schema.isMissingNode() && !schema.isNull() && schema.isObject();
    }

    private static void validateEnum(JsonNode enumValues, JsonNode value, String path, List<String> errors) {
        if (enumValues == null || !enumValues.isArray()) {
            return;
        }
        for (JsonNode allowed : enumValues) {
            if (allowed.equals(value)) {
                return;
            }
        }
        errors.add(path + " is not an allowed enum value.");
    }

    private static void validateTypedValue(JsonNode schema, JsonNode value, String path, List<String> errors) {
        if (value == null) {
            return;
        }
        if (value.isObject()) {
            validateObject(schema, value, path, errors);
        } else if (value.isArray()) {
            validateArray(schema, value, path, errors);
        } else if (value.isNumber()) {
            validateNumber(schema, value, path, errors);
        } else if (value.isString()) {
            validateString(schema, value, path, errors);
        }
    }

    private static void validateString(JsonNode schema, JsonNode value, String path, List<String> errors) {
        String text = value.asString("");
        if (schema.has("minLength") && text.length() < schema.path("minLength").asInt()) {
            errors.add(path + " is shorter than minLength.");
        }
        if (schema.has("maxLength") && text.length() > schema.path("maxLength").asInt()) {
            errors.add(path + " exceeds maxLength.");
        }
        if (schema.has("pattern") && schema.path("pattern").isString()) {
            try {
                if (!Pattern.compile(schema.path("pattern").asString("")).matcher(text).find()) {
                    errors.add(path + " does not match required pattern.");
                }
            } catch (PatternSyntaxException ignored) {
                errors.add(path + " schema pattern is invalid.");
            }
        }
    }

    private static boolean matchesType(JsonNode type, JsonNode value) {
        if (type == null || type.isNull()) {
            return true;
        }
        if (type.isArray()) {
            return matchesAnyType(type, value);
        }
        return matchesSingleType(type.asString(""), value);
    }

    private static boolean matchesAnyType(JsonNode types, JsonNode value) {
        for (JsonNode candidate : types) {
            if (matchesType(candidate, value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesSingleType(String typeName, JsonNode value) {
        if ("null".equals(typeName)) {
            return value == null || value.isNull();
        }
        if (value == null) {
            return false;
        }
        return switch (typeName) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "number" -> value.isNumber();
            case "integer" -> value.isIntegralNumber();
            case "boolean" -> value.isBoolean();
            default -> true;
        };
    }

    @SuppressWarnings("deprecation")
    private static void validateObject(JsonNode schema, JsonNode value, String path, List<String> errors) {
        Set<String> required = new HashSet<>();
        JsonNode requiredNode = schema.get("required");
        if (requiredNode != null && requiredNode.isArray()) {
            requiredNode.forEach(item -> required.add(item.asText()));
        }
        required.stream().filter(name -> !value.has(name))
                .forEach(name -> errors.add(path + "." + name + " is required."));

        JsonNode properties = schema.get("properties");
        if (properties != null && properties.isObject()) {
            for (Map.Entry<String, JsonNode> field : properties.properties()) {
                if (value.has(field.getKey())) {
                    validateNode(field.getValue(), value.get(field.getKey()), path + "." + field.getKey(), errors);
                }
            }
            if (schema.path("additionalProperties").isBoolean()
                    && !schema.path("additionalProperties").asBoolean()) {
                value.forEachEntry((name, ignored) -> {
                    if (!properties.has(name)) {
                        errors.add(path + "." + name + " is not allowed.");
                    }
                });
            }
        }
    }

    private static void validateArray(JsonNode schema, JsonNode value, String path, List<String> errors) {
        if (schema.has("minItems") && value.size() < schema.path("minItems").asInt()) {
            errors.add(path + " has fewer items than allowed.");
        }
        if (schema.has("maxItems") && value.size() > schema.path("maxItems").asInt()) {
            errors.add(path + " has more items than allowed.");
        }
        JsonNode itemSchema = schema.get("items");
        if (itemSchema != null) {
            for (int index = 0; index < value.size(); index++) {
                validateNode(itemSchema, value.get(index), path + "[" + index + "]", errors);
            }
        }
    }

    private static void validateNumber(JsonNode schema, JsonNode value, String path, List<String> errors) {
        BigDecimal number = value.decimalValue();
        if (schema.has("minimum") && number.compareTo(schema.path("minimum").decimalValue()) < 0) {
            errors.add(path + " is below the minimum.");
        }
        if (schema.has("maximum") && number.compareTo(schema.path("maximum").decimalValue()) > 0) {
            errors.add(path + " is above the maximum.");
        }
    }
}
