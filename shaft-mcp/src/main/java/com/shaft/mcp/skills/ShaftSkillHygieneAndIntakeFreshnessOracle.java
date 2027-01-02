package com.shaft.mcp.skills;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Pure-Java oracle verifying {@code shaft-developer} frontmatter parity, 90-day
 * candidate-intake freshness, canonical {@code AutomatestHQ} repository slugs,
 * MCP tool-name length limits, and zero duplicate mobile references (ADR-SKH-002/007).
 */
public final class ShaftSkillHygieneAndIntakeFreshnessOracle {

    /** Maximum permitted age, in days, for {@code candidate-intake/candidates.json}. */
    public static final int MAX_INTAKE_AGE_DAYS = 90;

    /** Maximum permitted character length for any exposed MCP tool name. */
    public static final int MAX_MCP_TOOL_NAME_LEN = 64;

    private static final String NEGATIVE_TRIGGER = "do not use for non-shaft";
    private static final String LEGACY_DOCS_SLUG = "ShaftHQ/shafthq.github.io";
    private static final String LEGACY_ENGINE_SLUG = "ShaftHQ/SHAFT_ENGINE";

    private ShaftSkillHygieneAndIntakeFreshnessOracle() {
    }

    /**
     * Audits SHAFT skill frontmatter, intake freshness, MCP tool naming, duplicate
     * mobile references, and legacy repository slugs.
     *
     * @param onDiskDescription on-disk YAML {@code description} value; may be {@code null}
     * @param hasMetadataAuthorAndTags whether frontmatter includes {@code metadata.author} and {@code metadata.tags}
     * @param intakeReviewedAt date of the latest candidate-intake review; must not be {@code null}
     * @param today evaluation reference date; must not be {@code null}
     * @param duplicateMobileReferenceCount count of duplicate mobile reference guides (must be {@code 0})
     * @param mcpToolNames set of exposed MCP tool names; must not be {@code null}
     * @param bodySample skill or pack text scanned for legacy {@code ShaftHQ/*} slugs; may be {@code null}
     * @return immutable list of violation codes, empty when all checks pass
     * @throws NullPointerException if {@code intakeReviewedAt}, {@code today}, or {@code mcpToolNames} is {@code null}
     */
    public static List<String> audit(
            @Nullable String onDiskDescription,
            boolean hasMetadataAuthorAndTags,
            LocalDate intakeReviewedAt,
            LocalDate today,
            int duplicateMobileReferenceCount,
            Set<String> mcpToolNames,
            @Nullable String bodySample) {
        Objects.requireNonNull(intakeReviewedAt, "intakeReviewedAt must not be null");
        Objects.requireNonNull(today, "today must not be null");
        Objects.requireNonNull(mcpToolNames, "mcpToolNames must not be null");

        List<String> errors = new ArrayList<>();
        checkDescription(onDiskDescription, errors);
        if (!hasMetadataAuthorAndTags) {
            errors.add("SKH_SHF_MISSING_METADATA");
        }
        checkIntakeFreshness(intakeReviewedAt, today, errors);
        if (duplicateMobileReferenceCount != 0) {
            errors.add("SKH_SHF_DUPLICATE_MOBILE_REFS");
        }
        checkToolNames(mcpToolNames, errors);
        checkLegacyRepoSlugs(bodySample, errors);
        return List.copyOf(errors);
    }

    private static void checkDescription(@Nullable String onDiskDescription, List<String> errors) {
        String trimmed = onDiskDescription == null ? "" : onDiskDescription.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("\"") || trimmed.startsWith("'")) {
            errors.add("SKH_SHF_OUTER_QUOTED_OR_EMPTY_DESC");
        }
        if (!trimmed.toLowerCase(Locale.ROOT).contains(NEGATIVE_TRIGGER)) {
            errors.add("SKH_SHF_MISSING_NEGATIVE_TRIGGER");
        }
    }

    private static void checkIntakeFreshness(
            LocalDate intakeReviewedAt, LocalDate today, List<String> errors) {
        long ageDays = ChronoUnit.DAYS.between(intakeReviewedAt, today);
        if (ageDays > MAX_INTAKE_AGE_DAYS || ageDays < 0) {
            errors.add("SKH_SHF_INTAKE_STALE_" + ageDays + "D");
        }
    }

    private static void checkToolNames(Set<String> mcpToolNames, List<String> errors) {
        for (String tool : mcpToolNames) {
            if (tool == null || tool.isBlank() || tool.length() > MAX_MCP_TOOL_NAME_LEN) {
                errors.add("SKH_SHF_TOOL_NAME_LEN_VIOLATION");
                return;
            }
        }
    }

    private static void checkLegacyRepoSlugs(@Nullable String bodySample, List<String> errors) {
        String sample = bodySample == null ? "" : bodySample;
        if (sample.contains(LEGACY_DOCS_SLUG) || sample.contains(LEGACY_ENGINE_SLUG)) {
            errors.add("SKH_SHF_STALE_SHAFTHQ_REPO_SLUG");
        }
    }
}
