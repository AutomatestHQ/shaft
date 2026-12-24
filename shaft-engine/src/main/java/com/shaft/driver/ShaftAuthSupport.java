package com.shaft.driver;

import com.shaft.tools.io.ReportManager;

import java.io.File;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Package-private cached-authentication support backing {@link SHAFT.Auth}.
 */
final class ShaftAuthSupport {
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private ShaftAuthSupport() {
    }

    static String stateFile(String authCacheDir, String name) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        return new File(authCacheDir, name + ".json").getPath();
    }

    static <D> String setup(String name, String path, Consumer<D> flow, BiConsumer<Consumer<D>, String> runner) {
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(runner, "runner");
        Object lock = LOCKS.computeIfAbsent(name, key -> new Object());
        synchronized (lock) {
            File cacheFile = new File(path);
            if (cacheFile.exists()) {
                ReportManager.logDiscrete("SHAFT.Auth cache hit for \"" + name + "\" at \"" + path + "\".");
                return path;
            }
            runner.accept(flow, path);
            ReportManager.logDiscrete("SHAFT.Auth cache miss for \"" + name
                    + "\"; ran the login flow and saved storage state to \"" + path + "\".");
            return path;
        }
    }
}
