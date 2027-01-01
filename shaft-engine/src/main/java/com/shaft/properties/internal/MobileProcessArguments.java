package com.shaft.properties.internal;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Typed builder for Appium {@code mobile_processArguments} JSON capability objects
 * ({@code {"args":[...],"env":{...}}}) (#8871).
 */
public final class MobileProcessArguments {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final List<String> args;
    private final Map<String, String> env;

    private MobileProcessArguments(List<String> args, Map<String, String> env) {
        this.args = List.copyOf(args);
        this.env = Collections.unmodifiableMap(new LinkedHashMap<>(env));
    }

    /** Creates a new fluent {@link Builder}. */
    public static Builder builder() {
        return new Builder();
    }

    /** Returns the immutable launch arguments list. */
    public List<String> args() {
        return args;
    }

    /** Returns the immutable process environment variable map. */
    public Map<String, String> env() {
        return env;
    }

    /** Returns whether both {@code args} and {@code env} are empty. */
    public boolean isEmpty() {
        return args.isEmpty() && env.isEmpty();
    }

    /**
     * Serializes this object to a valid JSON string accepted by {@code mobile_processArguments}
     * and {@code OptionsManager.coerceAppiumCapabilityValue("appium:processArguments", ...)}.
     */
    public String toJson() {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (!args.isEmpty()) {
            payload.put("args", args);
        }
        if (!env.isEmpty()) {
            payload.put("env", env);
        }
        return JSON.writeValueAsString(payload);
    }

    /** Fluent builder for {@link MobileProcessArguments}. */
    public static final class Builder {

        private final List<String> args = new ArrayList<>();
        private final Map<String, String> env = new LinkedHashMap<>();

        private Builder() {
        }

        /** Appends a single launch argument (must be non-null and non-blank). */
        public Builder arg(String argument) {
            Objects.requireNonNull(argument, "argument");
            if (argument.isBlank()) {
                throw new IllegalArgumentException("Process argument must not be blank");
            }
            args.add(argument);
            return this;
        }

        /** Appends multiple launch arguments in order. */
        public Builder args(List<String> arguments) {
            Objects.requireNonNull(arguments, "arguments");
            for (String item : arguments) {
                arg(item);
            }
            return this;
        }

        /** Sets a process environment variable (key must be non-null and non-blank). */
        public Builder env(String key, String value) {
            Objects.requireNonNull(key, "env key");
            Objects.requireNonNull(value, "env value");
            if (key.isBlank()) {
                throw new IllegalArgumentException("Environment variable key must not be blank");
            }
            env.put(key.trim(), value);
            return this;
        }

        /** Adds all entries from {@code variables} into the process environment map. */
        public Builder env(Map<String, String> variables) {
            Objects.requireNonNull(variables, "variables");
            for (Map.Entry<String, String> entry : variables.entrySet()) {
                env(entry.getKey(), entry.getValue());
            }
            return this;
        }

        /** Builds an immutable {@link MobileProcessArguments} instance. */
        public MobileProcessArguments build() {
            return new MobileProcessArguments(args, env);
        }
    }
}
