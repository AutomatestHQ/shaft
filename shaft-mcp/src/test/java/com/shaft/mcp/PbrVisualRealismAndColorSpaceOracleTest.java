/* SPDX-License-Identifier: Apache-2.0 */
package com.shaft.mcp;

import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.AuditResult;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.ColorSpace;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.Finding;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.Primitive;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.SceneAuditInput;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.Severity;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.TargetProfile;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.TextureBinding;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.TextureChannel;
import com.shaft.mcp.PbrVisualRealismAndColorSpaceOracle.ToneMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

class PbrVisualRealismAndColorSpaceOracleTest {

    private static List<TextureBinding> validBindings() {
        return List.of(
                new TextureBinding("hero_albedo.png", TextureChannel.ALBEDO, ColorSpace.SRGB_COLOR_SPACE),
                new TextureBinding("hero_emissive.png", TextureChannel.EMISSIVE, ColorSpace.SRGB_COLOR_SPACE),
                new TextureBinding("hero_normal.png", TextureChannel.NORMAL, ColorSpace.NO_COLOR_SPACE_LINEAR),
                new TextureBinding("hero_rough.png", TextureChannel.ROUGHNESS, ColorSpace.NO_COLOR_SPACE_LINEAR),
                new TextureBinding("hero_metal.png", TextureChannel.METALLIC, ColorSpace.NO_COLOR_SPACE_LINEAR),
                new TextureBinding("hero_ao.png", TextureChannel.AO, ColorSpace.NO_COLOR_SPACE_LINEAR)
        );
    }

    @Test
    void validTwelvePrimitiveScenePassesWithZeroDefects() {
        SceneAuditInput input = new SceneAuditInput(
                "scene-valid-12",
                "Calibrate ORM linear maps, MikkTSpace normals, roughness >= 0.045, and AgX tone mapping",
                TargetProfile.DESKTOP_FORWARD_PLUS,
                true,
                true,
                true,
                EnumSet.allOf(Primitive.class),
                validBindings(),
                0.0, 0.0, 1.0,
                0.28,
                0.04,
                0.015,
                1,
                1.5,
                ToneMapper.AGX,
                0.85
        );

        AuditResult result = PbrVisualRealismAndColorSpaceOracle.audit(input);
        Assertions.assertTrue(result.passed());
        Assertions.assertEquals(0, result.defectCount());
        Assertions.assertEquals(0, result.advisoryCount());
        Assertions.assertEquals(12, result.activePrimitiveCount());
        Assertions.assertEquals(1.0, result.normalLength(), 1e-6);
        Assertions.assertEquals(0.0784, result.filamentAlpha(), 1e-6);
        Assertions.assertEquals(ToneMapper.AGX, result.recommendedToneMapper());

        String html = PbrVisualRealismAndColorSpaceOracle.renderAllureReportHtml(result);
        Assertions.assertTrue(html.contains("data-status=\"PASS\""));
        Assertions.assertTrue(html.contains("<strong>PASS</strong>"));
        Assertions.assertFalse(html.contains("<ul>"));
    }

    @Test
    void detectsSrgbColorSpaceOnOrmAndVaguePrompt() {
        List<TextureBinding> badBindings = List.of(
                new TextureBinding("wall_orm_rough.png", TextureChannel.ROUGHNESS, ColorSpace.SRGB_COLOR_SPACE),
                new TextureBinding("wall_normal.png", TextureChannel.NORMAL, ColorSpace.SRGB_COLOR_SPACE),
                new TextureBinding("wall_metal.png", TextureChannel.METALLIC, ColorSpace.SRGB_COLOR_SPACE),
                new TextureBinding("wall_ao.png", TextureChannel.AO, ColorSpace.SRGB_COLOR_SPACE),
                new TextureBinding("wall_emissive.png", TextureChannel.EMISSIVE, ColorSpace.NO_COLOR_SPACE_LINEAR),
                new TextureBinding("wall_albedo.png", TextureChannel.ALBEDO, ColorSpace.NO_COLOR_SPACE_LINEAR)
        );
        SceneAuditInput input = new SceneAuditInput(
                "scene-srgb-bug",
                "Please make it realistic",
                TargetProfile.DESKTOP_FORWARD_PLUS,
                true,
                false,
                false,
                EnumSet.of(Primitive.ROUGHNESS_MAPPING, Primitive.NORMAL_MAPPING),
                badBindings,
                0.0, 0.0, 1.0,
                0.35,
                0.04,
                0.02,
                2,
                0.0,
                ToneMapper.KHRONOS_PBR_NEUTRAL,
                0.4
        );

        AuditResult result = PbrVisualRealismAndColorSpaceOracle.audit(input);
        Assertions.assertFalse(result.passed());
        Assertions.assertEquals(7, result.defectCount());
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("PROMPT_UNGROUNDED_REALISM") && f.primitive() == null));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("COLOR_SPACE_MISMATCH_ROUGHNESS")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("COLOR_SPACE_MISMATCH_NORMAL")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("COLOR_SPACE_MISMATCH_METALLIC")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("COLOR_SPACE_MISMATCH_AO")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("COLOR_SPACE_MISMATCH_EMISSIVE")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("COLOR_SPACE_MISMATCH_ALBEDO")));
        Assertions.assertTrue(TextureChannel.ALBEDO.isPerceptual());
        Assertions.assertFalse(TextureChannel.ROUGHNESS.isPerceptual());
        Assertions.assertEquals(ColorSpace.SRGB_COLOR_SPACE, TextureChannel.ALBEDO.requiredColorSpace());
        Assertions.assertEquals(ColorSpace.NO_COLOR_SPACE_LINEAR, TextureChannel.ROUGHNESS.requiredColorSpace());
    }

    @Test
    void flagsFp16RoughnessFireflyAndNonUnitNormalAndMobilePlanarBudget() {
        SceneAuditInput input = new SceneAuditInput(
                "scene-fp16-firefly",
                "Audit mobile hero shader",
                TargetProfile.MOBILE_VR_GLES32,
                true,
                true,
                true,
                EnumSet.of(Primitive.ROUGHNESS_MAPPING, Primitive.NORMAL_MAPPING, Primitive.PLANAR_REFLECTIONS),
                validBindings(),
                0.5, 0.5, 1.5,
                0.01,
                0.01,
                0.0,
                2,
                1.0,
                ToneMapper.AGX,
                0.5
        );

        AuditResult result = PbrVisualRealismAndColorSpaceOracle.audit(input);
        Assertions.assertFalse(result.passed());
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("FP16_ROUGHNESS_FIREFLY_RISK")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("NORMAL_NOT_UNIT_LENGTH")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("FRESNEL_F0_OUT_OF_RANGE")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("SHADOW_NORMAL_BIAS_NON_POSITIVE")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("MOBILE_PLANAR_REFLECTION_BUDGET_EXCEEDED")));
    }

    @Test
    void catchesGodotMobileVolumetricFogNoOpTrap() {
        SceneAuditInput input = new SceneAuditInput(
                "scene-godot-mobile-fog",
                "Godot 4.8 mobile renderer check",
                TargetProfile.MOBILE_VR_GLES32,
                false,
                false,
                true,
                EnumSet.of(Primitive.VOLUMETRIC_FOG),
                validBindings(),
                0.0, 0.0, 1.0,
                0.4,
                0.04,
                0.02,
                1,
                0.5,
                ToneMapper.ACES_FILMIC,
                0.90
        );

        AuditResult result = PbrVisualRealismAndColorSpaceOracle.audit(input);
        Assertions.assertFalse(result.passed());
        Assertions.assertEquals(1, result.defectCount());
        Assertions.assertEquals(1, result.advisoryCount());
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("VOLUMETRIC_FOG_NOOP_FALLBACK_MISSING")));
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("ACES_HIGHLIGHT_CHROMA_SKEW_ADVISORY")));
        Assertions.assertEquals(ToneMapper.AGX, result.recommendedToneMapper());

        // Missing baked AO fallback alone must still fail; enabling both passes.
        SceneAuditInput missingAo = new SceneAuditInput(
                "scene-godot-mobile-no-ao",
                "",
                TargetProfile.MOBILE_VR_GLES32,
                false,
                true,
                false,
                EnumSet.of(Primitive.VOLUMETRIC_FOG),
                validBindings(),
                0.0, 0.0, 1.0,
                0.045,
                0.02,
                0.001,
                1,
                3.0,
                ToneMapper.ACES_FILMIC,
                0.5
        );
        AuditResult missingAoResult = PbrVisualRealismAndColorSpaceOracle.audit(missingAo);
        Assertions.assertFalse(missingAoResult.passed());
        Assertions.assertTrue(missingAoResult.findings().stream()
                .anyMatch(f -> f.code().equals("VOLUMETRIC_FOG_NOOP_FALLBACK_MISSING")));
        Assertions.assertEquals(ToneMapper.ACES_FILMIC, missingAoResult.recommendedToneMapper());

        SceneAuditInput bothFallbacks = new SceneAuditInput(
                "scene-godot-mobile-ok",
                null,
                TargetProfile.MOBILE_VR_GLES32,
                false,
                true,
                true,
                EnumSet.of(Primitive.VOLUMETRIC_FOG),
                null,
                0.0, 0.0, 1.0,
                1.0,
                1.0,
                0.01,
                0,
                0.0,
                ToneMapper.ACES_FILMIC,
                Double.NaN
        );
        Assertions.assertTrue(PbrVisualRealismAndColorSpaceOracle.audit(bothFallbacks).passed());
    }

    @Test
    void rejectsWcagBloomStrobeAndEscapesAllureHtmlForXss() {
        SceneAuditInput input = new SceneAuditInput(
                "scene<script>alert('x&y')</script>",
                "Audit \"emissive\" bloom strobe rate",
                TargetProfile.DESKTOP_FORWARD_PLUS,
                true,
                true,
                true,
                EnumSet.of(Primitive.EMISSIVE_BLOOM),
                validBindings(),
                0.0, 0.0, 1.0,
                0.25,
                0.04,
                0.01,
                1,
                6.5,
                ToneMapper.AGX,
                0.5
        );

        AuditResult result = PbrVisualRealismAndColorSpaceOracle.audit(input);
        Assertions.assertFalse(result.passed());
        Assertions.assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("WCAG_BLOOM_FLASH_RATE_EXCEEDED")));

        String html = PbrVisualRealismAndColorSpaceOracle.renderAllureReportHtml(result);
        Assertions.assertTrue(html.startsWith("<div class=\"shaft-pbr-realism-audit\""));
        Assertions.assertFalse(html.contains("<script>"));
        Assertions.assertFalse(html.contains("'"));
        Assertions.assertTrue(html.contains("&lt;script&gt;alert(&#39;x&amp;y&#39;)&lt;/script&gt;"));
        Assertions.assertTrue(html.contains("data-code=\"WCAG_BLOOM_FLASH_RATE_EXCEEDED\""));
        Assertions.assertTrue(html.contains("\u2014"));
    }

    @Test
    void handlesNonFiniteMathBoundariesNullCollectionsAndControlChars() {
        Assertions.assertTrue(Double.isNaN(PbrVisualRealismAndColorSpaceOracle.computeSchlickFresnel(Double.NaN, 0.5)));
        Assertions.assertTrue(Double.isNaN(PbrVisualRealismAndColorSpaceOracle.computeSchlickFresnel(0.04, Double.POSITIVE_INFINITY)));
        Assertions.assertEquals(0.04, PbrVisualRealismAndColorSpaceOracle.computeSchlickFresnel(0.04, 2.0), 1e-12);
        Assertions.assertEquals(1.0, PbrVisualRealismAndColorSpaceOracle.computeSchlickFresnel(0.04, -1.0), 1e-12);

        Assertions.assertEquals("", PbrVisualRealismAndColorSpaceOracle.escapeHtml(null));
        Assertions.assertEquals("", PbrVisualRealismAndColorSpaceOracle.escapeHtml(""));
        Assertions.assertEquals("&lt;&gt;&amp;&quot;&#39;a", PbrVisualRealismAndColorSpaceOracle.escapeHtml("<>&\"'a"));

        SceneAuditInput nonFinite = new SceneAuditInput(
                "scene\u0000\u0007ok\t\n\r\uD83D\uDE00",
                null,
                TargetProfile.DESKTOP_FORWARD_PLUS,
                true,
                false,
                false,
                null,
                null,
                1e200, 0.0, Double.NaN,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NaN,
                0,
                -0.5,
                ToneMapper.AGX,
                0.0
        );
        AuditResult result = PbrVisualRealismAndColorSpaceOracle.audit(nonFinite);
        Assertions.assertFalse(result.passed());
        Assertions.assertEquals(0, result.activePrimitiveCount());
        Assertions.assertTrue(Double.isNaN(result.normalLength()));
        Assertions.assertTrue(Double.isNaN(result.filamentAlpha()));
        Assertions.assertTrue(Double.isNaN(result.schlickGrazingSample()));
        Assertions.assertEquals(5, result.defectCount());

        String html = PbrVisualRealismAndColorSpaceOracle.renderAllureReportHtml(result);
        Assertions.assertFalse(html.contains("\u0000"));
        Assertions.assertFalse(html.contains("\u0007"));
        Assertions.assertTrue(html.contains("\uD83D\uDE00"));

        List<Finding> mutable = new ArrayList<>();
        mutable.add(new Finding("INFO_PASS", Primitive.PROCEDURAL_NOISE, Severity.PASS, "ok", "none"));
        AuditResult copied = new AuditResult("id", true, 0, 0, 1, 1.0, 0.1, 0.1, ToneMapper.AGX, mutable);
        mutable.clear();
        Assertions.assertEquals(1, copied.findings().size());
        Assertions.assertTrue(new AuditResult("id", true, 0, 0, 0, 1.0, 0.1, 0.1, ToneMapper.AGX, null).findings().isEmpty());

        SceneAuditInput upperInput = new SceneAuditInput(
                "upper-bounds",
                "   ",
                TargetProfile.DESKTOP_FORWARD_PLUS,
                true,
                false,
                false,
                EnumSet.noneOf(Primitive.class),
                List.of(),
                0.0, 0.0, 0.5,
                1.2,
                1.2,
                -0.1,
                0,
                Double.NaN,
                ToneMapper.ACES_FILMIC,
                0.72
        );
        AuditResult upperResult = PbrVisualRealismAndColorSpaceOracle.audit(upperInput);
        Assertions.assertEquals(5, upperResult.defectCount());
        Assertions.assertEquals(1, upperResult.advisoryCount());
        Assertions.assertEquals(ToneMapper.AGX, upperResult.recommendedToneMapper());
        Assertions.assertEquals(Severity.PASS, copied.findings().get(0).severity());

        SceneAuditInput highNormal = new SceneAuditInput(
                "high-normal",
                "Calibrated scene",
                TargetProfile.DESKTOP_FORWARD_PLUS,
                true,
                true,
                true,
                EnumSet.of(Primitive.WATER_CAUSTICS, Primitive.SUBSURFACE_SCATTERING),
                validBindings(),
                0.0, 0.0, 1.03,
                0.5,
                0.04,
                0.01,
                0,
                3.1,
                ToneMapper.AGX,
                0.5
        );
        AuditResult highNormalRes = PbrVisualRealismAndColorSpaceOracle.audit(highNormal);
        Assertions.assertTrue(highNormalRes.findings().stream().anyMatch(f -> f.code().equals("NORMAL_NOT_UNIT_LENGTH")));
        Assertions.assertTrue(highNormalRes.findings().stream().anyMatch(f -> f.code().equals("WCAG_BLOOM_FLASH_RATE_EXCEEDED")));
    }
}
