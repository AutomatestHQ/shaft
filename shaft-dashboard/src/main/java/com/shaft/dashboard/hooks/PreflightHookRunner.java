package com.shaft.dashboard.hooks;

import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.secrets.SecretsStore;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Orchestrates built-in and YAML-configured {@link PreflightHook}s.
 */
public final class PreflightHookRunner {

    private final Path repoRoot;
    private final SecretsStore secretsStore;

    /** Creates a preflight hook runner rooted at {@code repoRoot}. */
    public PreflightHookRunner(Path repoRoot, SecretsStore secretsStore) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.secretsStore = secretsStore;
    }

    /** Runs built-in and YAML-configured hooks for the given run context. */
    public List<HookResult> runAll(Map<String, Object> context) {
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        List<PreflightHook> hooks = new ArrayList<>();
        hooks.add(new JwtExpiryPreflightHook(secretsStore));
        hooks.add(new CloudAppCheckHook());
        for (ShaftDashboardConfig.HookConfig hc : cfg.hooks()) {
            PreflightHook built = buildHook(hc);
            if (built != null) {
                hooks.add(built);
            }
        }
        List<HookResult> results = new ArrayList<>(hooks.size());
        for (PreflightHook h : hooks) {
            results.add(h.check(repoRoot, context));
        }
        return results;
    }

    /**
     * Executes a single YAML-configured preflight hook by {@code hookId}.
     *
     * @param hookId  declared hook identifier from {@code shaft-dashboard.yaml}
     * @param context execution context map
     * @return structured {@link HookResult}
     * @throws IllegalArgumentException if {@code hookId} is blank or not configured
     */
    public HookResult runHookById(String hookId, Map<String, Object> context) {
        if (hookId == null || hookId.isBlank()) {
            throw new IllegalArgumentException("Hook ID is required");
        }
        String wanted = hookId.trim();
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repoRoot);
        for (ShaftDashboardConfig.HookConfig hc : cfg.hooks()) {
            if (wanted.equals(hc.id())) {
                PreflightHook hook = buildHook(hc);
                if (hook == null) {
                    throw new IllegalArgumentException("Hook '" + wanted + "' has an unsupported or incomplete configuration");
                }
                return hook.check(repoRoot, context != null ? context : Map.of());
            }
        }
        throw new IllegalArgumentException("Unknown preflight hook: " + wanted);
    }

    private @Nullable PreflightHook buildHook(ShaftDashboardConfig.HookConfig hc) {
        if ("http".equals(hc.type()) && hc.url() != null) {
            return new HttpPreflightHook(hc.id(), hc.url(), hc.timeoutSeconds(), hc.severity());
        }
        if ("http-session-refresh".equals(hc.type())) {
            return new HttpSessionRefreshHook(
                    hc.id(), hc.url(), hc.timeoutSeconds(), hc.severity(), hc.options(), secretsStore);
        }
        if ("command".equals(hc.type()) && !hc.command().isEmpty()) {
            return new CommandPreflightHook(hc.id(), hc.command(), hc.timeoutSeconds(), hc.severity());
        }
        return null;
    }
}
