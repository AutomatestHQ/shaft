package com.shaft.commandline.command;

import com.shaft.commandline.util.Json;
import com.shaft.commandline.util.SkillLockV2Hasher;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/**
 * Offline, zero-telemetry Maven/JVM counterpart to {@code npx skills sync|check|find}.
 * Materializes and verifies {@code .agents/skills/shaft-developer} with {@code skills-lock.json} v2 parity.
 */
@Command(
        name = "skills",
        mixinStandardHelpOptions = true,
        description = "Sync, verify, or search SHAFT agent skills offline with skills-lock.json v2 parity.",
        subcommands = {
                SkillsCommand.CheckSubcommand.class,
                SkillsCommand.SyncSubcommand.class,
                SkillsCommand.FindSubcommand.class})
public final class SkillsCommand implements Callable<Integer> {

    @SuppressWarnings("NullAway.Init")
    @Spec
    private CommandSpec spec;

    /** Prints usage for the {@code skills} command group. */
    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getOut());
        return 0;
    }

    /**
     * Verifies {@code .agents/skills/shaft-developer} against {@code skills-lock.json} v2 without network telemetry.
     */
    @Command(name = "check", mixinStandardHelpOptions = true,
            description = "Verify installed .agents/skills entries against skills-lock.json v2 computedHash.")
    public static final class CheckSubcommand implements Callable<Integer> {

        @Option(names = "--project-dir", defaultValue = ".", description = "Target workspace directory.")
        private Path projectDir = Path.of(".");

        @Option(names = "--json", description = "Emit machine-readable JSON verdict.")
        private boolean json;

        @SuppressWarnings("NullAway.Init")
        @Spec
        private CommandSpec spec;

        /** Executes the offline {@code skills-lock.json} v2 check. */
        @Override
        public Integer call() throws IOException {
            PrintWriter out = spec.commandLine().getOut();
            Path root = projectDir.toAbsolutePath().normalize();
            Path lockFile = root.resolve("skills-lock.json");
            if (Files.isSymbolicLink(lockFile) || !Files.isRegularFile(lockFile, LinkOption.NOFOLLOW_LINKS)) {
                return emit(out, false, "missing", "skills-lock.json not found", "");
            }
            JsonNode doc;
            try {
                doc = Json.MAPPER.readTree(Files.readString(lockFile, StandardCharsets.UTF_8));
            } catch (JacksonException ex) {
                return emit(out, false, "invalid_json", "skills-lock.json is not valid JSON", "");
            }
            return verifyLockDocument(out, root, doc);
        }

        private int verifyLockDocument(PrintWriter out, Path root, JsonNode doc) throws IOException {
            if (doc.path("version").asInt(0) != 2) {
                return emit(out, false, "invalid_version", "expected skills-lock.json version 2", "");
            }
            JsonNode entry = doc.path("skills").path("shaft-developer");
            if (entry.isMissingNode()) {
                return emit(out, false, "untracked", "shaft-developer absent from skills-lock.json", "");
            }
            return verifySkillDirectory(out, root, entry.path("computedHash").asText(""));
        }

        private int verifySkillDirectory(PrintWriter out, Path root, String expected) throws IOException {
            Path skillDir = root.resolve(".agents/skills/shaft-developer").normalize();
            try {
                SyncSubcommand.assertNoSymlinkAncestors(root, skillDir);
            } catch (IOException ex) {
                return emit(out, false, "symlink_rejected", ex.getMessage() == null ? "symlink" : ex.getMessage(), "");
            }
            if (!Files.isDirectory(skillDir, LinkOption.NOFOLLOW_LINKS)) {
                return emit(out, false, "missing_dir", ".agents/skills/shaft-developer missing", "");
            }
            String actual = SkillLockV2Hasher.computeFolderHash(skillDir, root);
            boolean matched = actual.equals(expected);
            return emit(out, matched, matched ? "tracked" : "modified",
                    matched ? "ok" : "computedHash drift detected", actual);
        }

        private int emit(PrintWriter out, boolean ok, String status, String detail, String hash) {
            if (json) {
                ObjectNode node = Json.MAPPER.createObjectNode();
                node.put("ok", ok);
                node.put("status", status);
                node.put("detail", detail);
                node.put("telemetryDisabled", true);
                if (!hash.isEmpty()) {
                    node.put("computedHash", hash);
                }
                out.println(node.toPrettyString());
            } else {
                out.printf("shaft-developer: %s (%s)%n", status, detail);
            }
            return ok ? 0 : 1;
        }
    }

    /**
     * Synchronizes {@code shaft-developer} into {@code .agents/skills/shaft-developer} and updates {@code skills-lock.json} v2.
     */
    @Command(name = "sync", mixinStandardHelpOptions = true,
            description = "Copy shaft-developer into .agents/skills/shaft-developer and write skills-lock.json v2.")
    public static final class SyncSubcommand implements Callable<Integer> {

        @Option(names = "--source-dir", defaultValue = "shaft-skills/shaft-developer",
                description = "Source skill directory to materialize.")
        private Path sourceDir = Path.of("shaft-skills/shaft-developer");

        @Option(names = "--project-dir", defaultValue = ".", description = "Target workspace root.")
        private Path projectDir = Path.of(".");

        @SuppressWarnings("NullAway.Init")
        @Spec
        private CommandSpec spec;

        /** Copies the skill bundle and writes a v2 {@code skills-lock.json} entry. */
        @Override
        public Integer call() throws IOException {
            PrintWriter out = spec.commandLine().getOut();
            Path root = projectDir.toAbsolutePath().normalize();
            Path src = (sourceDir.isAbsolute() ? sourceDir : root.resolve(sourceDir)).normalize();
            if (!Files.isRegularFile(src.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS)) {
                spec.commandLine().getErr().println("Source SKILL.md not found: " + src);
                return 1;
            }
            Path dest = root.resolve(".agents/skills/shaft-developer").normalize();
            assertNoSymlinkAncestors(root, dest);
            copyDirectoryClean(src, dest);
            String computed = SkillLockV2Hasher.computeFolderHash(dest, root);
            writeLockFile(root, computed);
            out.println(computed);
            return 0;
        }

        private static void writeLockFile(Path root, String computed) throws IOException {
            Path lockFile = root.resolve("skills-lock.json");
            if (Files.isSymbolicLink(lockFile)) {
                throw new IOException("Refusing to overwrite symlinked skills-lock.json: " + lockFile);
            }
            ObjectNode rootObj = readExistingLock(lockFile);
            rootObj.put("version", 2);
            ObjectNode skillsNode = rootObj.withObjectProperty("skills");
            ObjectNode entry = skillsNode.putObject("shaft-developer");
            entry.put("source", "AutomatestHQ/shaft");
            entry.put("sourceType", "maven-classpath");
            entry.put("skillPath", "shaft-skills/shaft-developer");
            entry.put("installMode", "copy");
            entry.put("computedHash", computed);
            Files.writeString(lockFile, rootObj.toPrettyString() + "\n", StandardCharsets.UTF_8);
        }

        private static ObjectNode readExistingLock(Path lockFile) throws IOException {
            if (!Files.isRegularFile(lockFile, LinkOption.NOFOLLOW_LINKS)) {
                return Json.MAPPER.createObjectNode();
            }
            JsonNode parsed = Json.MAPPER.readTree(Files.readString(lockFile, StandardCharsets.UTF_8));
            return parsed instanceof ObjectNode obj ? obj : Json.MAPPER.createObjectNode();
        }

        static void assertNoSymlinkAncestors(Path root, Path target) throws IOException {
            if (!target.startsWith(root)) {
                throw new IOException("Destination escapes workspace root: " + target);
            }
            Path current = root;
            for (Path part : root.relativize(target)) {
                current = current.resolve(part);
                if (Files.isSymbolicLink(current)) {
                    throw new IOException("Refusing to traverse symlink path: " + current);
                }
            }
        }

        private static void copyDirectoryClean(Path src, Path dest) throws IOException {
            if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> walk = Files.walk(dest)) {
                    for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
            try (Stream<Path> walk = Files.walk(src)) {
                for (Path p : walk.toList()) {
                    copySingleEntry(src, dest, p);
                }
            }
        }

        private static void copySingleEntry(Path src, Path dest, Path sourceEntry) throws IOException {
            if (Files.isSymbolicLink(sourceEntry)) {
                return;
            }
            Path target = dest.resolve(src.relativize(sourceEntry));
            if (Files.isDirectory(sourceEntry, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(target);
            } else if (Files.isRegularFile(sourceEntry, LinkOption.NOFOLLOW_LINKS)) {
                Path parent = target.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.copy(sourceEntry, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * Searches bundled {@code shaft-developer} specialist references offline without external registry queries.
     */
    @Command(name = "find", mixinStandardHelpOptions = true,
            description = "Search SHAFT specialist references offline without skills.sh telemetry.")
    public static final class FindSubcommand implements Callable<Integer> {

        @Parameters(arity = "1..*", paramLabel = "QUERY", description = "Capability keywords.")
        private List<String> queryTerms = List.of();

        @Option(names = "--specialists-dir",
                defaultValue = "shaft-skills/shaft-developer/references/specialists",
                description = "Directory containing specialist reference markdown files.")
        private Path specialistsDir = Path.of("shaft-skills/shaft-developer/references/specialists");

        @SuppressWarnings("NullAway.Init")
        @Spec
        private CommandSpec spec;

        /** Searches specialist markdown files locally and prints matching entries as JSON. */
        @Override
        public Integer call() throws IOException {
            PrintWriter out = spec.commandLine().getOut();
            ArrayNode matches = Json.MAPPER.createArrayNode();
            if (Files.isDirectory(specialistsDir)) {
                List<String> needles = queryTerms.stream()
                        .map(s -> s.toLowerCase(Locale.ROOT))
                        .toList();
                try (Stream<Path> files = Files.list(specialistsDir)) {
                    for (Path md : files.filter(FindSubcommand::isMarkdownFile)
                            .sorted(Comparator.comparing(FindSubcommand::fileName))
                            .toList()) {
                        String content = Files.readString(md, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                        long hits = needles.stream().filter(content::contains).count();
                        if (hits > 0) {
                            ObjectNode item = matches.addObject();
                            item.put("specialist", fileName(md));
                            item.put("matchedTerms", hits);
                        }
                    }
                }
            }
            out.println(matches.toPrettyString());
            return 0;
        }

        private static boolean isMarkdownFile(Path path) {
            return !Files.isSymbolicLink(path)
                    && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    && fileName(path).endsWith(".md");
        }

        private static String fileName(Path path) {
            Path name = path.getFileName();
            return name == null ? "" : name.toString();
        }
    }
}
