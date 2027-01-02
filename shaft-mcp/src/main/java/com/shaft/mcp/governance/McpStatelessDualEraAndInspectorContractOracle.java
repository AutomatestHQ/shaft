// SPDX-License-Identifier: MIT
package com.shaft.mcp.governance;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 dual-era MCP (2025-11-25 Streamable + 2026-07-28 Stateless),
 * UI-visibility, RFC 8707 audience, git-arg injection, and Inspector v2 CI oracle.
 */
public final class McpStatelessDualEraAndInspectorContractOracle {

    /** Streamable HTTP protocol era revision identifier. */
    public static final String ERA_STREAMABLE_2025 = "2025-11-25";

    /** Stateless protocol era revision identifier. */
    public static final String ERA_STATELESS_2026 = "2026-07-28";

    /** Required dual-era HTTP {@code Accept} header value. */
    public static final String REQUIRED_ACCEPT_HEADER = "application/json, text/event-stream";

    /** Headless Inspector v2 exit code reported on server-card failure. */
    public static final int INSPECTOR_SERVER_CARD_EXIT_CODE = 6;

    private static final Pattern URL_CRED_RE = Pattern.compile("(https?://)([^/:@\\s]+):([^/@\\s]+)@");
    private static final Set<String> DANGEROUS_GIT_EXACT_FLAGS =
            Set.of(
                    "--output",
                    "--exec",
                    "--exec-path",
                    "--upload-pack",
                    "--config",
                    "--config-env",
                    "--ext-diff",
                    "--no-index",
                    "-c");
    private static final List<String> DANGEROUS_GIT_PREFIX_FLAGS =
            List.of(
                    "--output=",
                    "--exec=",
                    "--exec-path=",
                    "--upload-pack=",
                    "--config=",
                    "--config-env=",
                    "-c");

    private McpStatelessDualEraAndInspectorContractOracle() {
    }

    /**
     * Validates that the HTTP {@code Accept} header advertises both JSON and SSE media types.
     *
     * @param acceptHeader raw HTTP {@code Accept} header value (nullable)
     * @return {@code true} when both {@code application/json} and {@code text/event-stream} are present
     */
    public static boolean isValidAcceptHeader(@Nullable String acceptHeader) {
        if (acceptHeader == null) {
            return false;
        }
        String low = acceptHeader.toLowerCase(Locale.ROOT);
        return low.contains("application/json") && low.contains("text/event-stream");
    }

    /**
     * Validates stateless era {@code _meta} keys for protocol version and non-blank client capabilities.
     *
     * @param meta request {@code _meta} map (nullable)
     * @return {@code true} when protocol version equals {@link #ERA_STATELESS_2026} and capabilities are non-blank
     */
    public static boolean isValidStatelessMeta(@Nullable Map<String, String> meta) {
        if (meta == null) {
            return false;
        }
        String pv = meta.get("io.modelcontextprotocol/protocolVersion");
        String caps = meta.get("io.modelcontextprotocol/clientCapabilities");
        return ERA_STATELESS_2026.equals(pv) && caps != null && !caps.isBlank();
    }

    /**
     * Enforces UI-visibility blocking so tools marked {@code ui.visibility=hidden} cannot be invoked.
     *
     * @param toolMeta optional tool metadata map (nullable)
     * @return {@code false} when {@code ui.visibility} equals {@code hidden} (case-insensitive), otherwise {@code true}
     */
    public static boolean isToolCallable(@Nullable Map<String, Object> toolMeta) {
        if (toolMeta == null) {
            return true;
        }
        Object vis = toolMeta.get("ui.visibility");
        return !(vis instanceof String s && "hidden".equalsIgnoreCase(s));
    }

    /**
     * Verifies RFC 8707 exact audience binding between expected resource URI and token audience claim.
     *
     * @param expectedResource expected resource indicator URI (nullable)
     * @param tokenAudience presented token {@code aud} claim (nullable)
     * @return {@code true} when {@code expectedResource} is non-blank and equals {@code tokenAudience}
     */
    public static boolean isAudienceBound(@Nullable String expectedResource, @Nullable String tokenAudience) {
        return expectedResource != null
                && !expectedResource.isBlank()
                && expectedResource.equals(tokenAudience);
    }

    /**
     * Rejects secret fields inside {@code form}-mode elicitation prompts.
     *
     * @param isSecretField whether the field carries secret material
     * @param mode elicitation mode string (nullable)
     * @return {@code false} when {@code isSecretField} is {@code true} and {@code mode} is {@code form}
     */
    public static boolean isSecretAllowedInFormElicitation(boolean isSecretField, @Nullable String mode) {
        return !(isSecretField && "form".equalsIgnoreCase(mode));
    }

    /**
     * Validates git CLI arguments against flag injection before and after the {@code --} terminator.
     *
     * @param args candidate git argument list (nullable)
     * @return {@code true} when {@code --} is present, no dangerous pre-options appear,
     *         and all post-{@code --} args are non-null and do not begin with {@code -}
     */
    public static boolean areGitArgsSafe(@Nullable List<String> args) {
        if (args == null || args.isEmpty()) {
            return false;
        }
        int endOfOpts = args.indexOf("--");
        if (endOfOpts < 0) {
            return false;
        }
        return !hasDangerousPreOption(args, endOfOpts) && hasSafePathArgs(args, endOfOpts);
    }

    private static boolean hasDangerousPreOption(List<String> args, int endOfOpts) {
        for (int i = 0; i < endOfOpts; i++) {
            String arg = args.get(i);
            if (arg == null || isDangerousGitFlag(arg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDangerousGitFlag(String arg) {
        if (DANGEROUS_GIT_EXACT_FLAGS.contains(arg)) {
            return true;
        }
        for (String prefix : DANGEROUS_GIT_PREFIX_FLAGS) {
            if (arg.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSafePathArgs(List<String> args, int endOfOpts) {
        for (int i = endOfOpts + 1; i < args.size(); i++) {
            String arg = args.get(i);
            if (arg == null || arg.startsWith("-")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Redacts {@code user:password@} credentials embedded in HTTP/HTTPS URLs inside error text.
     *
     * @param errorText raw error message (nullable)
     * @return redacted string, or empty string when {@code errorText} is {@code null}
     */
    public static String redactErrorUrlCredentials(@Nullable String errorText) {
        if (errorText == null) {
            return "";
        }
        return URL_CRED_RE.matcher(errorText).replaceAll("$1[REDACTED]:[REDACTED]@");
    }

    /**
     * Builds the headless MCP Inspector v2 CI command checking the server card for {@code targetUrl}.
     *
     * @param targetUrl target MCP endpoint URL (non-null, non-blank)
     * @return immutable CLI argument list
     */
    public static List<String> buildInspectorCiCommand(String targetUrl) {
        Objects.requireNonNull(targetUrl, "targetUrl");
        if (targetUrl.isBlank()) {
            throw new IllegalArgumentException("targetUrl must not be blank");
        }
        return List.of(
                "mcp-inspector",
                "--cli",
                "--protocol-era",
                "modern",
                "--strict",
                "server-card/check",
                targetUrl);
    }
}
