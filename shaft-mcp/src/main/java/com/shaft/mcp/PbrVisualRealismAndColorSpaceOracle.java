/* SPDX-License-Identifier: Apache-2.0 */
package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

/**
 * Pure-JDK 17 deterministic oracle auditing 12 physically based 3D visual realism
 * primitives across glTF 2.0, WebGL2, Three.js, and Godot scenes.
 */
public final class PbrVisualRealismAndColorSpaceOracle {

    /** Minimum perceptual roughness preventing mobile FP16 GGX specular fireflies (Filament v1.82.0). */
    public static final double MIN_MOBILE_FP16_ROUGHNESS = 0.045;
    /** Minimum accepted MikkTSpace tangent-space normal vector length. */
    public static final double MIN_NORMAL_LENGTH = 0.98;
    /** Maximum accepted MikkTSpace tangent-space normal vector length. */
    public static final double MAX_NORMAL_LENGTH = 1.02;
    /** Minimum physically grounded Schlick Fresnel F0 reflectance. */
    public static final double MIN_FRESNEL_F0 = 0.02;
    /** Maximum physically grounded Schlick Fresnel F0 reflectance. */
    public static final double MAX_FRESNEL_F0 = 1.0;
    /** Maximum allowed emissive bloom strobe frequency under WCAG 2.3.1. */
    public static final double MAX_WCAG_FLASH_HZ = 3.0;
    /** Maximum planar reflection passes permitted on mobile/VR tile GPUs. */
    public static final int MAX_MOBILE_PLANAR_REFLECTIONS = 1;
    /** Highlight saturation threshold above which ACES Filmic hue skew triggers an AgX advisory. */
    public static final double ACES_HIGHLIGHT_CHROMA_SKEW_THRESHOLD = 0.72;

    private static final Pattern VAGUE_REALISM_PROMPT_PATTERN = Pattern.compile(
            "\\b(make\\s+it\\s+(?:more\\s+)?realistic|just\\s+look\\s+better|ultra\\s+photoreal|hyper\\s+real|cinematic\\s+vibes)\\b",
            Pattern.CASE_INSENSITIVE
    );

    /** The 12 clean-room physically based visual realism primitives. */
    public enum Primitive {
        /** Seeded procedural surface variation and micro-imperfections. */
        PROCEDURAL_NOISE,
        /** Tangent-space MikkTSpace normal mapping. */
        NORMAL_MAPPING,
        /** Microfacet perceptual roughness mapping. */
        ROUGHNESS_MAPPING,
        /** Ambient occlusion darkening crevices and contact points. */
        AMBIENT_OCCLUSION,
        /** Soft directional PCF/PCSS shadows with slope-scaled normal bias. */
        SOFT_DIRECTIONAL_SHADOWS,
        /** Subsurface scattering for translucent materials. */
        SUBSURFACE_SCATTERING,
        /** Oblique clip-plane planar reflections. */
        PLANAR_REFLECTIONS,
        /** Refracted animated water caustics. */
        WATER_CAUSTICS,
        /** Angle-dependent Schlick Fresnel reflectance. */
        FRESNEL_EFFECT,
        /** Participating media volumetric or analytical height fog. */
        VOLUMETRIC_FOG,
        /** Karis-averaged emissive bloom clamped to WCAG 2.3.1 flash limits. */
        EMISSIVE_BLOOM,
        /** ACES Filmic, AgX, or Khronos PBR Neutral tone mapping. */
        ACES_AND_AGX_TONE_MAPPING
    }

    /** Texture sampling color-space contract matching Three.js / glTF 2.0 rules. */
    public enum ColorSpace {
        /** Linear non-perceptual data space ({@code NoColorSpace}). */
        NO_COLOR_SPACE_LINEAR,
        /** Perceptual sRGB space ({@code SRGBColorSpace}). */
        SRGB_COLOR_SPACE
    }

    /** Physically based material texture channel and its required color space. */
    public enum TextureChannel {
        /** Base color / albedo map (perceptual sRGB). */
        ALBEDO(ColorSpace.SRGB_COLOR_SPACE, true),
        /** Emissive radiance map (perceptual sRGB). */
        EMISSIVE(ColorSpace.SRGB_COLOR_SPACE, true),
        /** MikkTSpace tangent normal map (linear data). */
        NORMAL(ColorSpace.NO_COLOR_SPACE_LINEAR, false),
        /** Roughness channel map (linear data). */
        ROUGHNESS(ColorSpace.NO_COLOR_SPACE_LINEAR, false),
        /** Metallic channel map (linear data). */
        METALLIC(ColorSpace.NO_COLOR_SPACE_LINEAR, false),
        /** Ambient occlusion channel map (linear data). */
        AO(ColorSpace.NO_COLOR_SPACE_LINEAR, false);

        private final ColorSpace requiredColorSpace;
        private final boolean perceptual;

        TextureChannel(ColorSpace requiredColorSpace, boolean perceptual) {
            this.requiredColorSpace = requiredColorSpace;
            this.perceptual = perceptual;
        }

        /**
         * Returns the required color space for this texture channel.
         *
         * @return required color space
         */
        public ColorSpace requiredColorSpace() {
            return requiredColorSpace;
        }

        /**
         * Returns whether this channel encodes perceptual color values rather than linear data.
         *
         * @return {@code true} for perceptual channels ({@link #ALBEDO}, {@link #EMISSIVE})
         */
        public boolean isPerceptual() {
            return perceptual;
        }
    }

    /** Target GPU rendering profile governing reflection and FP16 budgets. */
    public enum TargetProfile {
        /** Desktop Forward+ or clustered renderer. */
        DESKTOP_FORWARD_PLUS,
        /** Mobile or VR GLES 3.2 tile-based renderer. */
        MOBILE_VR_GLES32
    }

    /** Supported HDR-to-display tone mappers. */
    public enum ToneMapper {
        /** ACES Filmic display transform. */
        ACES_FILMIC,
        /** AgX hue-preserving display transform. */
        AGX,
        /** Khronos PBR Neutral display transform. */
        KHRONOS_PBR_NEUTRAL
    }

    /** Finding severity classification. */
    public enum Severity {
        /** Check passed without issues. */
        PASS,
        /** Non-blocking recommendation. */
        ADVISORY,
        /** Blocking correctness, safety, or budget defect. */
        DEFECT
    }

    /**
     * Declared texture channel binding audited for sRGB/linear color-space parity.
     *
     * @param mapName texture asset filename or identifier
     * @param channel PBR channel role
     * @param declaredColorSpace color space configured in the engine/material
     */
    public record TextureBinding(
            String mapName,
            TextureChannel channel,
            ColorSpace declaredColorSpace
    ) {
        /** Validates non-null texture binding fields. */
        public TextureBinding {
            Objects.requireNonNull(mapName, "mapName");
            Objects.requireNonNull(channel, "channel");
            Objects.requireNonNull(declaredColorSpace, "declaredColorSpace");
        }
    }

    /**
     * Input contract describing a 3D scene material, lighting, and post-FX configuration.
     *
     * @param sceneId unique scene identifier
     * @param prompt optional generation or authoring prompt checked for vague realism phrases
     * @param targetProfile target GPU rendering profile
     * @param volumetricSupported whether the backend supports volumetric fog natively
     * @param analyticalHeightFogFallbackEnabled whether analytical height-fog fallback is enabled
     * @param bakedAoFallbackEnabled whether baked vertex/lightmap AO fallback is enabled
     * @param activePrimitives active PBR primitives in the scene
     * @param textureBindings declared texture channel bindings
     * @param normalVectorX tangent-space normal X component
     * @param normalVectorY tangent-space normal Y component
     * @param normalVectorZ tangent-space normal Z component
     * @param perceptualRoughness material perceptual roughness in {@code [0.045, 1.0]}
     * @param fresnelF0 dielectric/conductor normal-incidence reflectance F0
     * @param shadowNormalBias slope-scaled shadow normal bias (must be {@code > 0})
     * @param planarReflectionCount number of planar reflection render passes
     * @param emissiveBloomFlashHz emissive bloom luminance flash frequency in Hz
     * @param toneMapper configured tone mapper
     * @param highlightSaturation peak highlight chroma saturation in {@code [0.0, 1.0]}
     */
    public record SceneAuditInput(
            String sceneId,
            String prompt,
            TargetProfile targetProfile,
            boolean volumetricSupported,
            boolean analyticalHeightFogFallbackEnabled,
            boolean bakedAoFallbackEnabled,
            Set<Primitive> activePrimitives,
            List<TextureBinding> textureBindings,
            double normalVectorX,
            double normalVectorY,
            double normalVectorZ,
            double perceptualRoughness,
            double fresnelF0,
            double shadowNormalBias,
            int planarReflectionCount,
            double emissiveBloomFlashHz,
            ToneMapper toneMapper,
            double highlightSaturation
    ) {
        /**
         * Normalizes nullable optional fields and defensively copies collections.
         *
         * @param sceneId unique scene identifier
         * @param prompt optional generation or authoring prompt
         * @param targetProfile target GPU rendering profile
         * @param volumetricSupported whether the backend supports volumetric fog natively
         * @param analyticalHeightFogFallbackEnabled whether analytical height-fog fallback is enabled
         * @param bakedAoFallbackEnabled whether baked vertex/lightmap AO fallback is enabled
         * @param activePrimitives active PBR primitives in the scene
         * @param textureBindings declared texture channel bindings
         * @param normalVectorX tangent-space normal X component
         * @param normalVectorY tangent-space normal Y component
         * @param normalVectorZ tangent-space normal Z component
         * @param perceptualRoughness material perceptual roughness in {@code [0.045, 1.0]}
         * @param fresnelF0 dielectric/conductor normal-incidence reflectance F0
         * @param shadowNormalBias slope-scaled shadow normal bias (must be {@code > 0})
         * @param planarReflectionCount number of planar reflection render passes
         * @param emissiveBloomFlashHz emissive bloom luminance flash frequency in Hz
         * @param toneMapper configured tone mapper
         * @param highlightSaturation peak highlight chroma saturation in {@code [0.0, 1.0]}
         */
        public SceneAuditInput(
                String sceneId,
                @Nullable String prompt,
                TargetProfile targetProfile,
                boolean volumetricSupported,
                boolean analyticalHeightFogFallbackEnabled,
                boolean bakedAoFallbackEnabled,
                @Nullable Set<Primitive> activePrimitives,
                @Nullable List<TextureBinding> textureBindings,
                double normalVectorX,
                double normalVectorY,
                double normalVectorZ,
                double perceptualRoughness,
                double fresnelF0,
                double shadowNormalBias,
                int planarReflectionCount,
                double emissiveBloomFlashHz,
                ToneMapper toneMapper,
                double highlightSaturation
        ) {
            this.sceneId = Objects.requireNonNull(sceneId, "sceneId");
            this.prompt = prompt == null ? "" : prompt;
            this.targetProfile = Objects.requireNonNull(targetProfile, "targetProfile");
            this.volumetricSupported = volumetricSupported;
            this.analyticalHeightFogFallbackEnabled = analyticalHeightFogFallbackEnabled;
            this.bakedAoFallbackEnabled = bakedAoFallbackEnabled;
            this.activePrimitives = activePrimitives == null || activePrimitives.isEmpty()
                    ? Set.of()
                    : Set.copyOf(EnumSet.copyOf(activePrimitives));
            this.textureBindings = textureBindings == null
                    ? List.of()
                    : List.copyOf(textureBindings);
            this.normalVectorX = normalVectorX;
            this.normalVectorY = normalVectorY;
            this.normalVectorZ = normalVectorZ;
            this.perceptualRoughness = perceptualRoughness;
            this.fresnelF0 = fresnelF0;
            this.shadowNormalBias = shadowNormalBias;
            this.planarReflectionCount = planarReflectionCount;
            this.emissiveBloomFlashHz = emissiveBloomFlashHz;
            this.toneMapper = Objects.requireNonNull(toneMapper, "toneMapper");
            this.highlightSaturation = highlightSaturation;
        }
    }

    /**
     * Single oracle defect or advisory finding.
     *
     * @param code stable machine-readable finding code
     * @param primitive related PBR primitive, or {@code null} for scene-wide prompt defects
     * @param severity finding severity
     * @param message human-readable explanation of the violation
     * @param remediation concrete remediation instruction
     */
    public record Finding(
            String code,
            @Nullable Primitive primitive,
            Severity severity,
            String message,
            String remediation
    ) {
        /** Validates required non-null finding fields. */
        public Finding {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(severity, "severity");
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(remediation, "remediation");
        }
    }

    /**
     * Immutable audit outcome produced by {@link #audit(SceneAuditInput)}.
     *
     * @param sceneId audited scene identifier
     * @param passed {@code true} when zero {@link Severity#DEFECT} findings were emitted
     * @param defectCount count of defect findings
     * @param advisoryCount count of advisory findings
     * @param activePrimitiveCount count of active primitives declared by the scene
     * @param normalLength computed MikkTSpace tangent normal length (or {@code NaN} if non-finite)
     * @param filamentAlpha Filament GGX roughness alpha ({@code roughness^2})
     * @param schlickGrazingSample Schlick Fresnel sample evaluated at {@code NdotV = 0.25}
     * @param recommendedToneMapper recommended tone mapper after hue-skew evaluation
     * @param findings immutable list of findings
     */
    public record AuditResult(
            String sceneId,
            boolean passed,
            int defectCount,
            int advisoryCount,
            int activePrimitiveCount,
            double normalLength,
            double filamentAlpha,
            double schlickGrazingSample,
            ToneMapper recommendedToneMapper,
            List<Finding> findings
    ) {
        /**
         * Defensively copies findings and validates required scalar fields.
         *
         * @param sceneId audited scene identifier
         * @param passed {@code true} when zero {@link Severity#DEFECT} findings were emitted
         * @param defectCount count of defect findings
         * @param advisoryCount count of advisory findings
         * @param activePrimitiveCount count of active primitives declared by the scene
         * @param normalLength computed MikkTSpace tangent normal length (or {@code NaN} if non-finite)
         * @param filamentAlpha Filament GGX roughness alpha ({@code roughness^2})
         * @param schlickGrazingSample Schlick Fresnel sample evaluated at {@code NdotV = 0.25}
         * @param recommendedToneMapper recommended tone mapper after hue-skew evaluation
         * @param findings list of findings, normalized to an immutable list
         */
        public AuditResult(
                String sceneId,
                boolean passed,
                int defectCount,
                int advisoryCount,
                int activePrimitiveCount,
                double normalLength,
                double filamentAlpha,
                double schlickGrazingSample,
                ToneMapper recommendedToneMapper,
                @Nullable List<Finding> findings
        ) {
            this.sceneId = Objects.requireNonNull(sceneId, "sceneId");
            this.passed = passed;
            this.defectCount = defectCount;
            this.advisoryCount = advisoryCount;
            this.activePrimitiveCount = activePrimitiveCount;
            this.normalLength = normalLength;
            this.filamentAlpha = filamentAlpha;
            this.schlickGrazingSample = schlickGrazingSample;
            this.recommendedToneMapper = Objects.requireNonNull(recommendedToneMapper, "recommendedToneMapper");
            this.findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    private PbrVisualRealismAndColorSpaceOracle() {
    }

    /**
     * Computes Schlick Fresnel reflectance using {@link Math#fma(double, double, double)}
     * for deterministic IEEE-754 accuracy.
     *
     * @param f0 normal-incidence reflectance
     * @param ndotv cosine of the angle between surface normal and view vector
     * @return Fresnel reflectance, or {@link Double#NaN} when either input is non-finite
     */
    public static double computeSchlickFresnel(double f0, double ndotv) {
        if (!Double.isFinite(f0) || !Double.isFinite(ndotv)) {
            return Double.NaN;
        }
        double clampedNdotv = Math.max(0.0, Math.min(1.0, ndotv));
        double oneMinus = 1.0 - clampedNdotv;
        double pow5 = oneMinus * oneMinus * oneMinus * oneMinus * oneMinus;
        return Math.fma(1.0 - f0, pow5, f0);
    }

    /**
     * Audits a 3D scene configuration against all 12 PBR visual realism, color-space,
     * mobile FP16 safety, fallback, WCAG bloom, and tone-mapper rules.
     *
     * @param input scene audit input
     * @return immutable audit result containing computed metrics and findings
     */
    public static AuditResult audit(SceneAuditInput input) {
        Objects.requireNonNull(input, "input");
        List<Finding> findings = new ArrayList<>();

        checkPrompt(input.prompt(), findings);
        checkTextureColorSpaces(input.textureBindings(), findings);
        double normalLength = checkTangentNormal(input, findings);
        double filamentAlpha = checkSurfaceMaterial(input, findings);
        checkMobileAndPostFx(input, findings);
        ToneMapper recommended = checkToneMapper(input, findings);

        int defects = 0;
        int advisories = 0;
        for (Finding f : findings) {
            if (f.severity() == Severity.DEFECT) {
                defects++;
            } else if (f.severity() == Severity.ADVISORY) {
                advisories++;
            }
        }

        double grazingSample = computeSchlickFresnel(input.fresnelF0(), 0.25);
        return new AuditResult(
                input.sceneId(),
                defects == 0,
                defects,
                advisories,
                input.activePrimitives().size(),
                normalLength,
                filamentAlpha,
                grazingSample,
                recommended,
                findings
        );
    }

    private static void checkPrompt(String prompt, List<Finding> findings) {
        if (!prompt.isBlank() && VAGUE_REALISM_PROMPT_PATTERN.matcher(prompt).find()) {
            findings.add(new Finding(
                    "PROMPT_UNGROUNDED_REALISM",
                    null,
                    Severity.DEFECT,
                    "Prompt contains vague realism phrasing: " + prompt.trim(),
                    "Specify measurable PBR parameters (ORM linear maps, roughness range, lighting bias, tone mapper)."
            ));
        }
    }

    private static void checkTextureColorSpaces(List<TextureBinding> bindings, List<Finding> findings) {
        for (TextureBinding binding : bindings) {
            ColorSpace expected = binding.channel().requiredColorSpace();
            if (binding.declaredColorSpace() != expected) {
                Primitive primitive = switch (binding.channel()) {
                    case NORMAL -> Primitive.NORMAL_MAPPING;
                    case ROUGHNESS, METALLIC -> Primitive.ROUGHNESS_MAPPING;
                    case AO -> Primitive.AMBIENT_OCCLUSION;
                    case EMISSIVE -> Primitive.EMISSIVE_BLOOM;
                    case ALBEDO -> Primitive.ACES_AND_AGX_TONE_MAPPING;
                };
                findings.add(new Finding(
                        "COLOR_SPACE_MISMATCH_" + binding.channel().name(),
                        primitive,
                        Severity.DEFECT,
                        String.format(Locale.ROOT,
                                "Texture '%s' (%s) declares %s but requires %s.",
                                binding.mapName(), binding.channel().name(),
                                binding.declaredColorSpace().name(), expected.name()),
                        "Assign " + expected.name() + " to avoid EOTF double-gamma corruption."
                ));
            }
        }
    }

    private static double checkTangentNormal(SceneAuditInput input, List<Finding> findings) {
        double nx = input.normalVectorX();
        double ny = input.normalVectorY();
        double nz = input.normalVectorZ();
        double normalLenSq = Math.fma(nx, nx, Math.fma(ny, ny, nz * nz));
        double normalLength = Double.isFinite(normalLenSq) && normalLenSq >= 0.0
                ? Math.sqrt(normalLenSq)
                : Double.NaN;
        if (!Double.isFinite(normalLength)
                || normalLength < MIN_NORMAL_LENGTH
                || normalLength > MAX_NORMAL_LENGTH) {
            findings.add(new Finding(
                    "NORMAL_NOT_UNIT_LENGTH",
                    Primitive.NORMAL_MAPPING,
                    Severity.DEFECT,
                    String.format(Locale.ROOT,
                            "MikkTSpace tangent normal length %.4f is outside [%.2f, %.2f].",
                            normalLength, MIN_NORMAL_LENGTH, MAX_NORMAL_LENGTH),
                    "Re-normalize tangent-space normal vectors to unit length after mip generation."
            ));
        }
        return normalLength;
    }

    private static double checkSurfaceMaterial(SceneAuditInput input, List<Finding> findings) {
        double roughness = input.perceptualRoughness();
        double filamentAlpha = Double.isFinite(roughness) ? roughness * roughness : Double.NaN;
        if (!Double.isFinite(roughness) || roughness < MIN_MOBILE_FP16_ROUGHNESS || roughness > 1.0) {
            findings.add(new Finding(
                    "FP16_ROUGHNESS_FIREFLY_RISK",
                    Primitive.ROUGHNESS_MAPPING,
                    Severity.DEFECT,
                    String.format(Locale.ROOT,
                            "Perceptual roughness %.4f violates [%.3f, 1.0] (alpha=%.6f).",
                            roughness, MIN_MOBILE_FP16_ROUGHNESS, filamentAlpha),
                    "Clamp perceptualRoughness >= 0.045 (alpha >= 0.002025) for mobile FP16 GGX stability."
            ));
        }

        double f0 = input.fresnelF0();
        if (!Double.isFinite(f0) || f0 < MIN_FRESNEL_F0 || f0 > MAX_FRESNEL_F0) {
            findings.add(new Finding(
                    "FRESNEL_F0_OUT_OF_RANGE",
                    Primitive.FRESNEL_EFFECT,
                    Severity.DEFECT,
                    String.format(Locale.ROOT,
                            "Schlick Fresnel F0=%.4f is outside [%.2f, %.2f].",
                            f0, MIN_FRESNEL_F0, MAX_FRESNEL_F0),
                    "Use dielectric F0 ~0.04 or measured conductor reflectance in [0.02, 1.0]."
            ));
        }

        if (!Double.isFinite(input.shadowNormalBias()) || input.shadowNormalBias() <= 0.0) {
            findings.add(new Finding(
                    "SHADOW_NORMAL_BIAS_NON_POSITIVE",
                    Primitive.SOFT_DIRECTIONAL_SHADOWS,
                    Severity.DEFECT,
                    String.format(Locale.ROOT,
                            "PCF/PCSS shadow normal bias %.4f must be > 0.",
                            input.shadowNormalBias()),
                    "Configure positive slope-scaled normal bias to eliminate shadow acne."
            ));
        }
        return filamentAlpha;
    }

    private static void checkMobileAndPostFx(SceneAuditInput input, List<Finding> findings) {
        if (input.targetProfile() == TargetProfile.MOBILE_VR_GLES32
                && input.planarReflectionCount() > MAX_MOBILE_PLANAR_REFLECTIONS) {
            findings.add(new Finding(
                    "MOBILE_PLANAR_REFLECTION_BUDGET_EXCEEDED",
                    Primitive.PLANAR_REFLECTIONS,
                    Severity.DEFECT,
                    String.format(Locale.ROOT,
                            "Mobile/VR scene declares %d planar reflections (max %d).",
                            input.planarReflectionCount(), MAX_MOBILE_PLANAR_REFLECTIONS),
                    "Keep <= 1 oblique clip-plane pass on mobile/VR and fall back to PMREM probes."
            ));
        }

        if (input.activePrimitives().contains(Primitive.VOLUMETRIC_FOG)
                && !input.volumetricSupported()
                && (!input.analyticalHeightFogFallbackEnabled() || !input.bakedAoFallbackEnabled())) {
            findings.add(new Finding(
                    "VOLUMETRIC_FOG_NOOP_FALLBACK_MISSING",
                    Primitive.VOLUMETRIC_FOG,
                    Severity.DEFECT,
                    "Volumetric fog is enabled on a backend where is_volumetric_supported() == false without analytical height-fog and baked AO fallback.",
                    "Enable analytical height-fog + sun-shafts and baked AO fallback for Godot Mobile / GLES 3.2."
            ));
        }

        double flashHz = input.emissiveBloomFlashHz();
        if (!Double.isFinite(flashHz) || flashHz < 0.0 || flashHz > MAX_WCAG_FLASH_HZ) {
            findings.add(new Finding(
                    "WCAG_BLOOM_FLASH_RATE_EXCEEDED",
                    Primitive.EMISSIVE_BLOOM,
                    Severity.DEFECT,
                    String.format(Locale.ROOT,
                            "Emissive bloom flash rate %.2f Hz exceeds WCAG 2.3.1 limit of %.1f Hz.",
                            flashHz, MAX_WCAG_FLASH_HZ),
                    "Clamp luminance strobe transitions to <= 3.0 Hz using Karis-averaged dual-filter bloom."
            ));
        }
    }

    private static ToneMapper checkToneMapper(SceneAuditInput input, List<Finding> findings) {
        if (input.toneMapper() == ToneMapper.ACES_FILMIC
                && Double.isFinite(input.highlightSaturation())
                && input.highlightSaturation() >= ACES_HIGHLIGHT_CHROMA_SKEW_THRESHOLD) {
            findings.add(new Finding(
                    "ACES_HIGHLIGHT_CHROMA_SKEW_ADVISORY",
                    Primitive.ACES_AND_AGX_TONE_MAPPING,
                    Severity.ADVISORY,
                    String.format(Locale.ROOT,
                            "ACESFilmic selected with high highlight saturation (%.2f >= %.2f); bright primaries may skew hue.",
                            input.highlightSaturation(), ACES_HIGHLIGHT_CHROMA_SKEW_THRESHOLD),
                    "Switch to AgX or KhronosPbrNeutral for hue-preserving bright saturated highlights."
            ));
            return ToneMapper.AGX;
        }
        return input.toneMapper();
    }

    /**
     * Renders an HTML-escaped XSS-safe Allure visual diagnostic report using StAX
     * {@link XMLStreamWriter} serialization.
     *
     * @param result audit result to render
     * @return sanitized HTML snippet
     */
    public static String renderAllureReportHtml(AuditResult result) {
        Objects.requireNonNull(result, "result");
        StringWriter sw = new StringWriter(512);
        try {
            XMLStreamWriter writer = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(sw);
            try {
                String safeSceneId = stripInvalidXmlChars(result.sceneId());
                writer.writeStartElement("div");
                writer.writeAttribute("class", "shaft-pbr-realism-audit");
                writer.writeAttribute("data-scene", safeSceneId);
                writer.writeAttribute("data-status", result.passed() ? "PASS" : "FAIL");

                writer.writeStartElement("h3");
                writer.writeCharacters("PBR Visual Realism & Color-Space Audit: ");
                writer.writeCharacters(safeSceneId);
                writer.writeEndElement();

                writer.writeStartElement("p");
                writer.writeCharacters("Status: ");
                writer.writeStartElement("strong");
                writer.writeCharacters(result.passed() ? "PASS" : "DEFECT");
                writer.writeEndElement();
                writer.writeCharacters(" | Primitives: " + result.activePrimitiveCount()
                        + " | Defects: " + result.defectCount()
                        + " | Advisories: " + result.advisoryCount()
                        + " | Recommended Tone Mapper: " + result.recommendedToneMapper().name());
                writer.writeEndElement();

                if (!result.findings().isEmpty()) {
                    writer.writeStartElement("ul");
                    for (Finding f : result.findings()) {
                        writer.writeStartElement("li");
                        writer.writeAttribute("data-severity", f.severity().name());
                        writer.writeAttribute("data-code", stripInvalidXmlChars(f.code()));
                        writer.writeCharacters("[" + f.severity().name() + "] "
                                + stripInvalidXmlChars(f.message())
                                + " \u2014 "
                                + stripInvalidXmlChars(f.remediation()));
                        writer.writeEndElement();
                    }
                    writer.writeEndElement();
                }

                writer.writeEndElement();
            } finally {
                writer.close();
            }
        } catch (XMLStreamException ex) {
            throw new IllegalStateException("Failed to render PBR realism Allure HTML report", ex);
        }
        // StAX uses double-quoted attributes and leaves apostrophes unescaped; encode ' for single-quote context safety.
        return sw.toString().replace("'", "&#39;");
    }

    /**
     * Escapes HTML special characters ({@code &}, {@code <}, {@code >}, {@code "}, {@code '}).
     *
     * @param raw raw string, possibly {@code null}
     * @return escaped string, or empty string when {@code raw} is {@code null} or empty
     */
    public static String escapeHtml(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static String stripInvalidXmlChars(String raw) {
        int len = raw.length();
        for (int i = 0; i < len; ) {
            int cp = raw.codePointAt(i);
            if (!isValidXmlChar(cp)) {
                return stripInvalidXmlCharsSlow(raw, i);
            }
            i += Character.charCount(cp);
        }
        return raw;
    }

    private static String stripInvalidXmlCharsSlow(String raw, int firstInvalid) {
        int len = raw.length();
        StringBuilder sb = new StringBuilder(len);
        sb.append(raw, 0, firstInvalid);
        for (int i = firstInvalid; i < len; ) {
            int cp = raw.codePointAt(i);
            if (isValidXmlChar(cp)) {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private static boolean isValidXmlChar(int cp) {
        return cp == 0x09
                || cp == 0x0A
                || cp == 0x0D
                || (cp >= 0x20 && cp <= 0xD7FF)
                || (cp >= 0xE000 && cp <= 0xFFFD)
                || (cp >= 0x10000 && cp <= 0x10FFFF);
    }
}
