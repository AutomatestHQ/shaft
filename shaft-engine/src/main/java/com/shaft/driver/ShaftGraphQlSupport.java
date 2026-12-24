package com.shaft.driver;

import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Package-private GraphQL payload helper backing {@link SHAFT.API#sendGraphQlRequest}.
 */
final class ShaftGraphQlSupport {
    private ShaftGraphQlSupport() {
    }

    static Map<String, Object> buildRequestBody(String query, @Nullable Object variables, @Nullable String fragment) {
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("query", query);
        if (variables != null) {
            requestBody.put("variables", variables);
        }
        if (fragment != null) {
            requestBody.put("fragment", fragment);
        }
        return requestBody;
    }
}
