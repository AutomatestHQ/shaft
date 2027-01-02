package com.shaft.tools.io.internal;

import com.shaft.properties.internal.Properties;
import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure-JDK Caliber Design System v2.1 ({@code caliber-v1}) terminal renderer for SHAFT Engine.
 *
 * <p>Provides a 5-tier width- and capability-responsive startup/closure banner with the verified
 * {@code 18x20} zero-touch negative-space moat matrix, semantic 4-bit SGR role styling (zero
 * off-brand magenta), optional OSC 8 clickable links on interactive terminals, {@code DEC-2026}
 * synchronized output detection, and complete ANSI/OSC-8/DEC escape stripping.</p>
 */
final class CaliberTerminalTheme {
    static final String PALETTE_ID = "caliber-v1";
    static final String CANONICAL_SITE_URL = "https://www.automatest.org/";
    static final String CANONICAL_DOCS_URL = "https://docs.automatest.org/";
    static final String CANONICAL_GITHUB_URL = "https://github.com/AutomatestHQ/shaft";

    static final String ANSI_RESET = "\u001b[0m";
    static final String ANSI_BOLD = "\u001b[1m";
    static final String ANSI_BOLD_OFF = "\u001b[22m";
    static final String ANSI_DIM = "\u001b[2m";
    static final String ANSI_UNDERLINE = "\u001b[4m";
    static final String ANSI_UNDERLINE_OFF = "\u001b[24m";
    static final String ANSI_CALIBER_NAVY = "\u001b[34;1m";
    static final String ANSI_CALIBER_SAPPHIRE = "\u001b[36;1m";
    static final String ANSI_CALIBER_PASS = "\u001b[32;1m";
    static final String ANSI_CALIBER_FAIL = "\u001b[31;1m";
    static final String ANSI_CALIBER_WARN = "\u001b[33;1m";
    static final String ANSI_FG_DEFAULT = "\u001b[39m";

    static final String DEC_SYNC_START = "\u001b[?2026h";
    static final String DEC_SYNC_END = "\u001b[?2026l";

    private static final int MOAT_ROWS = 20;
    private static final int MOAT_COLS = 18;
    private static final int[][] ORTHOGONAL_DIRS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
    private static final Pattern TERMINAL_ESCAPE_PATTERN = Pattern.compile(
            "\u001b\\]8;[^\u0007\u001b]*(?:\u0007|\u001b\\\\)|\u001b\\[\\??[0-9;]*[A-Za-z]");

    private static final String[] SHAFT_MOAT_18X20 = {
            "..................",
            "..vvvvvv..ssssss..",
            "..v....v..s....s..",
            "..v....v..s.......",
            "..v....v..s.......",
            "..v....v..ssssss..",
            "..v....v.......s..",
            "..v....v.......s..",
            "..vvvvvv..ssssss..",
            "..................",
            "..vvvvvv..ssssss..",
            "..v....v..s....s..",
            "..v....v..s.......",
            "..v....v..s.......",
            "..v....v..ssssss..",
            "..v....v.......s..",
            "..v....v.......s..",
            "..vvvvvv..ssssss..",
            "..................",
            ".................."
    };

    private static final String[] COMPACT_CALIBER_EMBLEM = {
            "╭──────╮",
            "│ ▀▀▀◣ │",
            "│ ◥██◣ │",
            "│ ◥▄▄▄ │",
            "╰──────╯"
    };

    private CaliberTerminalTheme() {
    }

    static String[] defaultMoatMatrix() {
        return SHAFT_MOAT_18X20.clone();
    }

    static int countMoatTouches(String @Nullable [] matrix) {
        if (matrix == null || matrix.length != MOAT_ROWS) {
            throw new IllegalArgumentException("Expected 20 rows in SHAFT Caliber moat matrix");
        }
        for (int r = 0; r < MOAT_ROWS; r++) {
            if (matrix[r] == null || matrix[r].length() != MOAT_COLS) {
                throw new IllegalArgumentException("Expected 18 columns at row " + r);
            }
        }
        int touches = 0;
        for (int r = 0; r < MOAT_ROWS; r++) {
            touches += countRowTouches(matrix, r);
        }
        return touches;
    }

    private static int countRowTouches(String[] matrix, int r) {
        int touches = 0;
        String row = matrix[r];
        for (int c = 0; c < MOAT_COLS; c++) {
            char ch = row.charAt(c);
            if (ch != 'v' && ch != 's') {
                continue;
            }
            char opposite = ch == 'v' ? 's' : 'v';
            for (int[] dir : ORTHOGONAL_DIRS) {
                int nr = r + dir[0];
                int nc = c + dir[1];
                if (nr >= 0 && nr < MOAT_ROWS && nc >= 0 && nc < MOAT_COLS
                        && matrix[nr].charAt(nc) == opposite) {
                    touches++;
                }
            }
        }
        return touches;
    }

    static int selectBannerTier(
            int columns, boolean stdoutTty, boolean hasDevTty, boolean screenReader, boolean noColor) {
        if (screenReader || noColor) {
            return 5;
        }
        if (!stdoutTty) {
            return hasDevTty ? 4 : 5;
        }
        if (columns >= 88) {
            return 1;
        }
        return columns >= 54 ? 2 : 3;
    }

    static boolean isNoColorEnvironment(@Nullable String noColorEnv, @Nullable String termEnv) {
        boolean envNoColor = noColorEnv != null && !noColorEnv.isBlank();
        boolean dumbTerm = "dumb".equalsIgnoreCase(termEnv == null ? "" : termEnv.trim());
        boolean cucumberNoAnsi = Properties.cucumber != null && Properties.cucumber.cucumberAnsiColorsDisabled();
        return envNoColor || dumbTerm || Boolean.getBoolean("shaft.noColor") || cucumberNoAnsi;
    }

    static boolean isScreenReaderEnabled(@Nullable String screenReaderEnv) {
        if (Boolean.getBoolean("shaft.screenReader")) {
            return true;
        }
        String norm = screenReaderEnv == null ? "" : screenReaderEnv.trim().toLowerCase(Locale.ROOT);
        return "1".equals(norm) || "true".equals(norm) || "yes".equals(norm);
    }

    private static final java.util.List<String> DEC2026_TERMS =
            java.util.List.of("ghostty", "kitty", "wezterm", "foot", "contour");
    private static final java.util.List<String> DEC2026_PROGRAMS =
            java.util.List.of("ghostty", "wezterm", "iterm", "chaosterminal");
    private static final java.util.List<String> OSC8_PROGRAMS =
            java.util.List.of("ghostty", "wezterm", "iterm", "vscode", "chaosterminal");

    private static boolean containsAnyToken(@Nullable String raw, java.util.List<String> tokens) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return tokens.stream().anyMatch(lower::contains);
    }

    static boolean supportsDec2026(@Nullable String term, @Nullable String termProgram, @Nullable String decOverride) {
        if (decOverride != null && !decOverride.isBlank()) {
            String flag = decOverride.trim().toLowerCase(Locale.ROOT);
            return "1".equals(flag) || "true".equals(flag);
        }
        return containsAnyToken(term, DEC2026_TERMS) || containsAnyToken(termProgram, DEC2026_PROGRAMS);
    }

    static boolean supportsOsc8(boolean interactiveTty, boolean noColor, @Nullable String termProgram) {
        return interactiveTty && !noColor && containsAnyToken(termProgram, OSC8_PROGRAMS);
    }

    static String formatLink(String url, @Nullable String label, boolean osc8Enabled, boolean ansiEnabled) {
        String visible = (label == null || label.isBlank()) ? url : label;
        if (osc8Enabled) {
            return "\u001b]8;;" + url + "\u001b\\" + visible + "\u001b]8;;\u001b\\";
        }
        if (ansiEnabled) {
            return ANSI_UNDERLINE + url + ANSI_UNDERLINE_OFF;
        }
        return url;
    }

    static String stripTerminalEscapes(@Nullable String value) {
        return value == null ? "" : TERMINAL_ESCAPE_PATTERN.matcher(value).replaceAll("");
    }

    static String formatStartupBanner(@Nullable String version, boolean noColor) {
        AdaptiveProgressRenderer.TerminalEnvironment env = AdaptiveProgressRenderer.TerminalEnvironment.current();
        boolean interactive = AdaptiveProgressRenderer.isInteractiveTty(env);
        boolean inCi = env.ci() != null && !env.ci().isBlank();
        boolean hasDevTty = !interactive && !inCi && Files.exists(Path.of("/dev/tty"));
        boolean screenReader = isScreenReaderEnabled(System.getenv("SHAFT_SCREEN_READER"));
        int tier = selectBannerTier(env.detectedColumns(), interactive, hasDevTty, screenReader, noColor);
        boolean osc8 = supportsOsc8(interactive, noColor, env.termProgram());
        return renderStartupBannerForTier(version, tier, !noColor, osc8);
    }

    static String renderStartupBannerForTier(
            @Nullable String rawVersion, int tier, boolean ansiEnabled, boolean osc8Enabled) {
        String ver = (rawVersion == null || rawVersion.isBlank()) ? "dev" : rawVersion.trim();
        if (tier >= 5 || !ansiEnabled) {
            return "[SHAFT Engine] v" + ver + " | Automatest (" + CANONICAL_SITE_URL
                    + ") | User Guide: " + CANONICAL_DOCS_URL;
        }
        String brand = ANSI_CALIBER_SAPPHIRE + "SHAFT Engine" + ANSI_BOLD_OFF + ANSI_FG_DEFAULT;
        String verBadge = ANSI_BOLD + "v" + ver + ANSI_BOLD_OFF;
        String siteLink = formatLink(CANONICAL_SITE_URL, CANONICAL_SITE_URL, osc8Enabled, true);
        String docsLink = formatLink(CANONICAL_DOCS_URL, CANONICAL_DOCS_URL, osc8Enabled, true);
        if (tier == 3) {
            return "◆ " + brand + " " + verBadge + " · " + docsLink;
        }
        if (tier == 2 || tier == 4) {
            return "◆ " + brand + " " + verBadge + " by Automatest (" + siteLink + ")\n"
                    + "  User Guide: " + docsLink;
        }
        return COMPACT_CALIBER_EMBLEM[0] + "  " + brand + " " + verBadge + " · Caliber Design System\n"
                + COMPACT_CALIBER_EMBLEM[1] + "  Powered by Automatest (" + siteLink + ")\n"
                + COMPACT_CALIBER_EMBLEM[2] + "  User Guide: " + docsLink + "\n"
                + COMPACT_CALIBER_EMBLEM[3] + "  Source & Releases: " + CANONICAL_GITHUB_URL + "\n"
                + COMPACT_CALIBER_EMBLEM[4] + "  100% Free & Open Source (MIT License)";
    }

    static String formatClosureBanner(@Nullable String rawVersion, boolean noColor) {
        String ver = (rawVersion == null || rawVersion.isBlank()) ? "dev" : rawVersion.trim();
        if (noColor) {
            return "[SHAFT Engine] Completed run on v" + ver + " by Automatest (" + CANONICAL_SITE_URL + ")\n"
                    + "100% FREE for commercial and private use under the MIT license | User Guide: "
                    + CANONICAL_DOCS_URL;
        }
        return "◆ This test run was powered by "
                + ANSI_CALIBER_SAPPHIRE + "SHAFT Engine" + ANSI_BOLD_OFF + ANSI_FG_DEFAULT
                + " " + ANSI_BOLD + "v" + ver + ANSI_BOLD_OFF
                + " by Automatest (" + CANONICAL_SITE_URL + ")\n"
                + "SHAFT " + ANSI_BOLD + ANSI_UNDERLINE + "is and will always be 100% FREE"
                + ANSI_UNDERLINE_OFF + ANSI_BOLD_OFF + " for commercial and private use (MIT License)\n"
                + "Visit SHAFT's user guide " + ANSI_UNDERLINE + CANONICAL_DOCS_URL
                + ANSI_UNDERLINE_OFF + " to learn more";
    }

    static String formatCaseCounter(int current, int total) {
        if (total <= 0) {
            return String.valueOf(current);
        }
        int width = Math.max(2, String.valueOf(total).length());
        String fmt = "%0" + width + "d/%0" + width + "d";
        return String.format(Locale.ROOT, fmt, current, total);
    }

    static String formatReportSpacing(String log, int separatorWidth, String lineSeparator) {
        StringBuilder augmentedText = new StringBuilder();
        String[] lines = log.split("\n", 0);
        boolean blockAligned = isBlockAlignedBanner(lines);
        int blockPadding = blockAligned ? computeUniformLeftPadding(lines, separatorWidth) : 0;
        augmentedText.append(lineSeparator);
        for (String line : lines) {
            if (blockAligned) {
                if (blockPadding > 0) {
                    augmentedText.append(" ".repeat(blockPadding));
                }
                augmentedText.append(line);
            } else {
                String trimmed = line.strip();
                int visibleLength = stripTerminalEscapes(trimmed).length();
                int spaces = Math.round((float) (separatorWidth - visibleLength) / 2);
                if (spaces > 0) {
                    String padding = " ".repeat(spaces);
                    augmentedText.append(padding).append(trimmed).append(padding);
                } else {
                    augmentedText.append(trimmed);
                }
            }
            augmentedText.append(lineSeparator);
        }
        return augmentedText.toString();
    }

    private static boolean isBlockAlignedBanner(String[] lines) {
        if (lines.length < 2) {
            return false;
        }
        for (String line : lines) {
            String visible = stripTerminalEscapes(line);
            if (visible.startsWith("╭") || visible.startsWith("│") || visible.startsWith("╰")
                    || visible.startsWith("  ")) {
                return true;
            }
        }
        return false;
    }

    private static int computeUniformLeftPadding(String[] lines, int separatorWidth) {
        int maxVisible = 0;
        for (String line : lines) {
            maxVisible = Math.max(maxVisible, stripTerminalEscapes(line).length());
        }
        return Math.max(0, Math.round((float) (separatorWidth - maxVisible) / 2));
    }
}
