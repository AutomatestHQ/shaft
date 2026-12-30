package com.shaft.mcp.visual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ShaftAsciiAndMeshicPatternOracleTest {

    private static byte[] minimalPngHeader(
            int width,
            int height,
            int chunkLen,
            String chunkType,
            int bitDepth,
            int colorType,
            int compression,
            int filter,
            int interlace,
            boolean validCrc) {
        ByteBuffer buf = ByteBuffer.allocate(33);
        buf.put(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        buf.putInt(chunkLen);
        buf.put(chunkType.getBytes(StandardCharsets.US_ASCII));
        buf.putInt(width);
        buf.putInt(height);
        buf.put((byte) bitDepth);
        buf.put((byte) colorType);
        buf.put((byte) compression);
        buf.put((byte) filter);
        buf.put((byte) interlace);
        byte[] arr = buf.array();
        CRC32 crc = new CRC32();
        crc.update(arr, 12, 17);
        int crcValue = (int) crc.getValue();
        buf.putInt(validCrc ? crcValue : crcValue ^ 0xFF);
        return arr;
    }

    @Test
    void enforcesCaliberPaletteAndRejectsForbiddenColors() {
        assertEquals("caliber-v1", ShaftAsciiAndMeshicPatternOracle.PALETTE_ID);
        assertEquals("#00335C", ShaftAsciiAndMeshicPatternOracle.LIGHT_HEX);
        assertEquals("#005596", ShaftAsciiAndMeshicPatternOracle.ACCENT_HEX);
        assertEquals("#FFFFFF", ShaftAsciiAndMeshicPatternOracle.DARK_HEX);
        assertEquals("#0F172A", ShaftAsciiAndMeshicPatternOracle.DARK_CANVAS_HEX);
        assertEquals("#64748B", ShaftAsciiAndMeshicPatternOracle.DARK_BORDER_HEX);
        assertEquals("#C4162A", ShaftAsciiAndMeshicPatternOracle.FORBIDDEN_HEX);
        assertEquals("#526378", ShaftAsciiAndMeshicPatternOracle.FORBIDDEN_TITANIUM_HEX);
        assertEquals("#484848", ShaftAsciiAndMeshicPatternOracle.FORBIDDEN_LEGACY_CHARCOAL_HEX);

        assertTrue(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#00335C", "#FFFFFF"));
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean(" #005596 ", " #0f172a "));
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#64748B", "#FFFFFF"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#C4162A", "#FFFFFF"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#00335C", " #c4162aff "));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#526378", "#FFFFFF"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#00335C", " #526378cc "));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#484848", "#FFFFFF"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#00335C", " #48484880 "));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("", "#FFFFFF"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#00335C", "rgb(0,0,0)"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean(null, "#FFFFFF"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isPaletteMonochromeClean("#00335C", null));
    }

    @Test
    void validatesMoatMatrixTouchesAndBounds() {
        String[] moat = ShaftAsciiAndMeshicPatternOracle.defaultShaftMoatMatrix();
        assertEquals(0, ShaftAsciiAndMeshicPatternOracle.countMoatTouches(moat));

        // Defensive copy check
        String[] mutatedCopy = ShaftAsciiAndMeshicPatternOracle.defaultShaftMoatMatrix();
        mutatedCopy[0] = "ssssssssssssssssss";
        assertEquals(0, ShaftAsciiAndMeshicPatternOracle.countMoatTouches(
                ShaftAsciiAndMeshicPatternOracle.defaultShaftMoatMatrix()));

        // Border placement exercises all four out-of-bounds guards
        String[] border = moat.clone();
        border[0] = "v................s";
        border[19] = "s................v";
        assertEquals(0, ShaftAsciiAndMeshicPatternOracle.countMoatTouches(border));

        String[] broken = moat.clone();
        broken[1] = "..vvvvvvs.ssssss..";
        assertEquals(2, ShaftAsciiAndMeshicPatternOracle.countMoatTouches(broken));

        String[] verticalTouch = moat.clone();
        verticalTouch[2] = "..s....v..s....s..";
        assertEquals(4, ShaftAsciiAndMeshicPatternOracle.countMoatTouches(verticalTouch));

        assertThrows(IllegalArgumentException.class, () -> ShaftAsciiAndMeshicPatternOracle.countMoatTouches(null));
        assertThrows(IllegalArgumentException.class,
                () -> ShaftAsciiAndMeshicPatternOracle.countMoatTouches(new String[19]));

        @Nullable String[] nullRow = moat.clone();
        nullRow[3] = null;
        assertThrows(IllegalArgumentException.class, () -> ShaftAsciiAndMeshicPatternOracle.countMoatTouches(nullRow));

        String[] shortRow = moat.clone();
        shortRow[4] = "....";
        assertThrows(IllegalArgumentException.class, () -> ShaftAsciiAndMeshicPatternOracle.countMoatTouches(shortRow));

        String[] longRow = moat.clone();
        longRow[4] = "...................";
        assertThrows(IllegalArgumentException.class, () -> ShaftAsciiAndMeshicPatternOracle.countMoatTouches(longRow));
    }

    @Test
    void selectsAndRendersFiveAdaptiveBannerTiers() {
        assertEquals(1, ShaftAsciiAndMeshicPatternOracle.selectBannerTier(100, true, false, false, false));
        assertEquals(2, ShaftAsciiAndMeshicPatternOracle.selectBannerTier(60, true, false, false, false));
        assertEquals(3, ShaftAsciiAndMeshicPatternOracle.selectBannerTier(40, true, false, false, false));
        assertEquals(4, ShaftAsciiAndMeshicPatternOracle.selectBannerTier(80, false, true, false, false));
        assertEquals(5, ShaftAsciiAndMeshicPatternOracle.selectBannerTier(80, false, false, false, false));
        assertEquals(5, ShaftAsciiAndMeshicPatternOracle.selectBannerTier(100, true, false, true, false));
        assertEquals(5, ShaftAsciiAndMeshicPatternOracle.selectBannerTier(100, true, false, false, true));

        String b1 = ShaftAsciiAndMeshicPatternOracle.renderBanner(100, true, false, false, false);
        assertTrue(b1.contains("caliber-v1") && b1.contains("tier=1")
                && b1.contains("#00335C") && b1.contains("#FFFFFF"));
        assertFalse(b1.contains("#484848") || b1.contains("shaft-monochrome-v1"));

        String b2 = ShaftAsciiAndMeshicPatternOracle.renderBanner(60, true, false, false, false);
        assertTrue(b2.contains("tier=2") && b2.contains("\n---"));

        String b3Compact = ShaftAsciiAndMeshicPatternOracle.renderBanner(34, true, false, false, false);
        assertTrue(b3Compact.startsWith("SHAFT | tier=3\n"));

        String b3Tiny = ShaftAsciiAndMeshicPatternOracle.renderBanner(10, true, false, false, false);
        String[] tinyLines = b3Tiny.split("\n", -1);
        assertEquals(9, tinyLines[0].length());
        assertEquals("-".repeat(9), tinyLines[1]);

        String b4 = ShaftAsciiAndMeshicPatternOracle.renderBanner(80, false, true, false, false);
        assertTrue(b4.contains("tier=4"));

        String b5 = ShaftAsciiAndMeshicPatternOracle.renderBanner(100, true, false, true, false);
        assertTrue(b5.contains("tier=5") && !b5.contains("\u001b["));
    }

    @Test
    void sanitizesSvgWithHardenedAllowlistAndCountsNodes() {
        String safeSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\">"
                + "<!-- <path d='ignored'/> -->"
                + "<defs><linearGradient id=\"g\"><stop offset=\"0\" stop-color=\"#00335C\"/>"
                + "<stop offset=\"1\" stop-color=\"#005596\"/></linearGradient></defs>"
                + "<path fill=\"url(#g)\" stroke=\"#64748B\" d=\"M0,0h4v4z\"/>"
                + "<rect width=\"2\" height=\"2\" fill=\"#0F172A\"/><circle r=\"1\" fill=\"#FFFFFF\"/>"
                + "<ellipse rx=\"1\" ry=\"2\"/><polygon points=\"0,0 1,1 0,1\"/>"
                + "<polyline points=\"0,0 1,1\"/><line x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"/></svg>";
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isSvgSafe(safeSvg));
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isSvgSafe("<svg><path fill=\"rgb(72, 72, 72.5)\"/></svg>"));
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isSvgSafe("<svg><path fill=\"rgb(72, 72, 72%)\"/></svg>"));
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isSvgSafe(
                "<svg><path fill=\"#005596\" style=\"/* rgb(72, 72, 72) */\"/></svg>"));
        assertEquals(7, ShaftAsciiAndMeshicPatternOracle.countSvgNodes(safeSvg));
        assertEquals(0, ShaftAsciiAndMeshicPatternOracle.countSvgNodes(null));
        assertEquals(0, ShaftAsciiAndMeshicPatternOracle.countSvgNodes("<svg><!-- open comment <path/>"));
        assertEquals(1, ShaftAsciiAndMeshicPatternOracle.countSvgNodes("<svg><svg:path d=\"M0,0\"/></svg>"));
        assertEquals(0, ShaftAsciiAndMeshicPatternOracle.countSvgNodes("<svg><path-foo/><line-break/><rect.x/></svg>"));

        String[] rejected = {
                null,
                "   ",
                "hello",
                "<div><img src=\"http://evil\"/></div>",
                "<svg><path fill=\"#c4162a\"/></svg>",
                "<svg><path fill=\"&#x23;C4162A\"/></svg>",
                "<svg><path fill=\"#c4162aff\"/></svg>",
                "<svg><path fill=\"rgb(196, 22, 42)\"/></svg>",
                "<svg><path fill=\"rgb(/*c*/196.0, 22.0, 42.0)\"/></svg>",
                "<svg><text>#C4162A</text></svg>",
                "<svg><path fill=\"#526378\"/></svg>",
                "<svg><path fill=\"&#x23;526378\"/></svg>",
                "<svg><path fill=\"#526378cc\"/></svg>",
                "<svg><path fill=\"rgb(82, 99, 120)\"/></svg>",
                "<svg><path fill=\"rgba(/*c*/82.0, 99.0, 120.0, 0.5)\"/></svg>",
                "<svg><text>#526378</text></svg>",
                "<svg><path fill=\"#484848\"/></svg>",
                "<svg><path fill=\"&#x23;484848\"/></svg>",
                "<svg><path fill=\"#48484880\"/></svg>",
                "<svg><path fill=\"rgb(72, 72, 72)\"/></svg>",
                "<svg><path fill=\"rgb(72/*a*/72/*b*/72)\"/></svg>",
                "<svg><path fill=\"rgb(196/*a*/22/*b*/42)\"/></svg>",
                "<svg><path fill=\"rgb(82/*a*/99/*b*/120)\"/></svg>",
                "<svg><path fill=\"rgba(/*c*/72.0, 72.0, 72.0, 0.5)\"/></svg>",
                "<svg><text>#484848</text></svg>",
                "<!DOCTYPE svg><svg/>",
                "<!ENTITY x \"y\"><svg/>",
                "<?xml-stylesheet type=\"text/xsl\" href=\"evil.xsl\"?><svg/>",
                "<?pi evil?><svg/>",
                "<svg/><?pi evil?>",
                "<svg><script>alert(1)</script></svg>",
                "<svg xmlns:s=\"http://www.w3.org/2000/svg\"><s:script>alert(1)</s:script></svg>",
                "<x:svg xmlns:x=\"http://www.w3.org/1999/xhtml\"/>",
                "<svg><foreignObject/></svg>",
                "<svg><style>@import url(http://169.254.169.254/);</style></svg>",
                "<svg><animate attributeName=\"href\" values=\"javascript:alert(1)\"/></svg>",
                "<svg onload=\"x()\"/>",
                "<svg xml:base=\"http://169.254.169.254/\"/>",
                "<svg><path style=\"background:u\\72l(evil.png)\"/></svg>",
                "<svg><path style=\"@\\69mport 'evil.css'\"/></svg>",
                "<svg><path href=\" http://169.254.169.254/\"/></svg>",
                "<svg><path href=\"//169.254.169.254/x\"/></svg>",
                "<svg><path xlink:href=\"file:///etc/passwd\"/></svg>",
                "<svg><path href=\"&#106;avascript:alert(1)\"/></svg>",
                "<svg><path href=\"#\"/></svg>",
                "<svg><path fill=\"url(#)\"/></svg>",
                "<svg><path fill='url(\")'/></svg>",
                "<svg><path fill=\"url(')\"/></svg>",
                "<svg><path fill=\"url(http://evil/x\"/></svg>",
                "<svg><path fill=\"url(http://evil/x)\"/></svg>",
                "<svg><path fill=\"url('data:image/svg+xml,x')\"/></svg>",
                "<svg><path style=\"background:url(http://evil/x)\"/></svg>",
                "<svg><?pi evil?></svg>"
        };
        for (String sample : rejected) {
            assertFalse(ShaftAsciiAndMeshicPatternOracle.isSvgSafe(sample), "Expected reject for: " + sample);
        }
    }

    @Test
    void checksPngColorType6AndGoldenSha256() {
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 8, 6, 0, 0, 0, true)));
        assertTrue(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 16, 6, 0, 0, 1, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 8, 2, 0, 0, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(0, 16, 13, "IHDR", 8, 6, 0, 0, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 0, 13, "IHDR", 8, 6, 0, 0, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 4, 6, 0, 0, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 8, 6, 1, 0, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 8, 6, 0, 1, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 8, 6, 0, 0, 2, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IHDR", 8, 6, 0, 0, 0, false)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 12, "IHDR", 8, 6, 0, 0, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(
                minimalPngHeader(16, 16, 13, "IDAT", 8, 6, 0, 0, 0, true)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(null));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(new byte[32]));
        byte[] badSig = minimalPngHeader(16, 16, 13, "IHDR", 8, 6, 0, 0, 0, true);
        badSig[0] = 0;
        assertFalse(ShaftAsciiAndMeshicPatternOracle.isRgbaPngColorType6(badSig));

        byte[] sample = "shaft-oracle-v1".getBytes(StandardCharsets.UTF_8);
        String digest = ShaftAsciiAndMeshicPatternOracle.sha256Hex(sample);
        assertEquals(64, digest.length());
        assertTrue(ShaftAsciiAndMeshicPatternOracle.matchesGoldenDigest(sample, digest));
        assertTrue(ShaftAsciiAndMeshicPatternOracle.matchesGoldenDigest(
                sample, " " + digest.toUpperCase(Locale.ROOT) + " "));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.matchesGoldenDigest(sample, "0".repeat(64)));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.matchesGoldenDigest(sample, "\u0000" + digest + "\u0000"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.matchesGoldenDigest(sample, "not-hex"));
        assertFalse(ShaftAsciiAndMeshicPatternOracle.matchesGoldenDigest(sample, null));
    }
}
