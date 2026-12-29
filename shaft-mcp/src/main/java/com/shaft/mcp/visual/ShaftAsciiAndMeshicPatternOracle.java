package com.shaft.mcp.visual;

import org.jspecify.annotations.Nullable;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/**
 * Pure-JDK 17 visual oracle for SHAFT Engine ASCII banners and clean-room
 * Meshic-inspired procedural SVG/PNG artifacts.
 *
 * <p>Palette invariant: {@code caliber-v1} ({@code #00335C} Deep Navy / {@code #005596} Krypton
 * Sapphire / {@code #FFFFFF} dark foreground / {@code #0F172A} dark canvas / {@code #64748B}
 * dark border), strictly 0% {@code #C4162A}, {@code #526378}, and {@code #484848}. Zero external
 * Maven dependencies.
 */
public final class ShaftAsciiAndMeshicPatternOracle {

    /** Canonical Caliber v2.1 two-tone palette identifier. */
    public static final String PALETTE_ID = "caliber-v1";
    /** Deep Navy structural steel light-mode foreground hex color. */
    public static final String LIGHT_HEX = "#00335C";
    /** Krypton Sapphire primary accent hex color. */
    public static final String ACCENT_HEX = "#005596";
    /** Dark-mode primary foreground hex color. */
    public static final String DARK_HEX = "#FFFFFF";
    /** Stealth Obsidian dark canvas hex color. */
    public static final String DARK_CANVAS_HEX = "#0F172A";
    /** Interactive border hex color meeting 3.75:1 contrast (SC 1.4.11). */
    public static final String DARK_BORDER_HEX = "#64748B";
    /** Forbidden Chaos-only Cyber Garnet hex color. */
    public static final String FORBIDDEN_HEX = "#C4162A";
    /** Forbidden Chaos-only Anodized Titanium hex color. */
    public static final String FORBIDDEN_TITANIUM_HEX = "#526378";
    /** Retired legacy monochrome charcoal hex color. */
    public static final String FORBIDDEN_LEGACY_CHARCOAL_HEX = "#484848";

    private static final String[] FORBIDDEN_HEX_COLORS = {
            FORBIDDEN_HEX, FORBIDDEN_TITANIUM_HEX, FORBIDDEN_LEGACY_CHARCOAL_HEX
    };

    private static final String SVG_NAMESPACE = "http://www.w3.org/2000/svg";
    private static final int MOAT_ROWS = 20;
    private static final int MOAT_COLS = 18;
    private static final int PNG_IHDR_TOTAL_BYTES = 33;
    private static final int[][] ORTHOGONAL_DIRS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
    private static final byte[] PNG_HEADER_BYTES = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private static final Set<String> ALLOWED_SVG_TAGS = Set.of(
            "svg", "g", "path", "rect", "circle", "ellipse", "polygon", "polyline", "line",
            "defs", "lineargradient", "radialgradient", "stop", "clippath", "mask",
            "title", "desc", "text", "tspan");

    private static final Pattern HEX_COLOR_PATTERN =
            Pattern.compile("^#[0-9A-F]{6}(?:[0-9A-F]{2})?$");
    private static final Pattern HEX_64_PATTERN =
            Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern CSS_COMMENT_PATTERN =
            Pattern.compile("/\\*[\\s\\S]*?\\*/");
    private static final Pattern FORBIDDEN_RGB_PATTERN =
            Pattern.compile(
                    "rgba?\\s*\\(\\s*(?:"
                            + "196(?:\\.0+)?\\s*[,\\s]\\s*22(?:\\.0+)?\\s*[,\\s]\\s*42(?:\\.0+)?"
                            + "|82(?:\\.0+)?\\s*[,\\s]\\s*99(?:\\.0+)?\\s*[,\\s]\\s*120(?:\\.0+)?"
                            + "|72(?:\\.0+)?\\s*[,\\s]\\s*72(?:\\.0+)?\\s*[,\\s]\\s*72(?:\\.0+)?"
                            + ")(?=\\s*[,/)])",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_OPEN_PATTERN =
            Pattern.compile("url\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern DANGEROUS_STYLE_PATTERN =
            Pattern.compile("@import|expression\\s*\\(|javascript:|vbscript:|data:|https?:|file:|ftp:|//",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern SVG_NODE_PATTERN =
            Pattern.compile("<(?:[a-zA-Z0-9_-]+:)?(?:path|rect|circle|ellipse|polygon|polyline|line)(?=[\\s/>])",
                    Pattern.CASE_INSENSITIVE);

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

    private static final ErrorHandler STRICT_XML_ERRORS = new ErrorHandler() {
        @Override
        public void warning(SAXParseException exception) throws SAXException {
            throw exception;
        }

        @Override
        public void error(SAXParseException exception) throws SAXException {
            throw exception;
        }

        @Override
        public void fatalError(SAXParseException exception) throws SAXException {
            throw exception;
        }
    };

    private ShaftAsciiAndMeshicPatternOracle() {
    }

    /**
     * Returns a defensive copy of the default 18x20 SHAFT subpixel moat matrix.
     *
     * @return 20 rows of 18-character moat grid strings
     */
    public static String[] defaultShaftMoatMatrix() {
        return SHAFT_MOAT_18X20.clone();
    }

    /**
     * Verifies that both colors are valid {@code #RRGGBB}/{@code #RRGGBBAA} hex strings and
     * neither matches forbidden {@code #C4162A}, {@code #526378}, or {@code #484848}.
     *
     * @param lightHex light-mode hex color
     * @param darkHex dark-mode hex color
     * @return {@code true} when both colors are valid hex strings and free of forbidden colors
     */
    public static boolean isPaletteMonochromeClean(@Nullable String lightHex, @Nullable String darkHex) {
        if (lightHex == null || darkHex == null) {
            return false;
        }
        String light = lightHex.strip().toUpperCase(Locale.ROOT);
        String dark = darkHex.strip().toUpperCase(Locale.ROOT);
        return HEX_COLOR_PATTERN.matcher(light).matches()
                && HEX_COLOR_PATTERN.matcher(dark).matches()
                && !isForbiddenHex(light)
                && !isForbiddenHex(dark);
    }

    private static boolean isForbiddenHex(String upperHex) {
        for (String forbidden : FORBIDDEN_HEX_COLORS) {
            if (upperHex.startsWith(forbidden)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Counts 4-neighbor orthogonal touches between {@code 'v'} and {@code 's'} in an 18x20 matrix.
     *
     * @param matrix 20-row by 18-column grid
     * @return count of directed orthogonal touches between {@code 'v'} and {@code 's'}
     * @throws IllegalArgumentException if matrix dimensions are invalid or any row is null
     */
    public static int countMoatTouches(@Nullable String @Nullable [] matrix) {
        if (matrix == null || matrix.length != MOAT_ROWS) {
            throw new IllegalArgumentException("Expected 20 rows in SHAFT moat matrix");
        }
        String[] validated = new String[MOAT_ROWS];
        for (int r = 0; r < MOAT_ROWS; r++) {
            String row = matrix[r];
            if (row == null || row.length() != MOAT_COLS) {
                throw new IllegalArgumentException("Expected 18 columns at row " + r);
            }
            validated[r] = row;
        }
        int touches = 0;
        for (int r = 0; r < MOAT_ROWS; r++) {
            touches += countRowTouches(validated, r, validated[r]);
        }
        return touches;
    }

    private static int countRowTouches(String[] matrix, int rowIndex, String row) {
        int touches = 0;
        for (int c = 0; c < MOAT_COLS; c++) {
            char ch = row.charAt(c);
            if (ch != 'v' && ch != 's') {
                continue;
            }
            char other = ch == 'v' ? 's' : 'v';
            for (int[] dir : ORTHOGONAL_DIRS) {
                int nr = rowIndex + dir[0];
                int nc = c + dir[1];
                if (nr >= 0 && nr < MOAT_ROWS && nc >= 0 && nc < MOAT_COLS
                        && matrix[nr].charAt(nc) == other) {
                    touches++;
                }
            }
        }
        return touches;
    }

    /**
     * Selects the adaptive CLI banner tier (1..5) from terminal capabilities.
     *
     * @param columns terminal width in columns
     * @param stdoutTty whether stdout is attached to a TTY
     * @param hasDevTty whether {@code /dev/tty} is available
     * @param screenReader whether screen-reader mode is enabled
     * @param noColor whether {@code NO_COLOR} mode is enabled
     * @return banner tier in range {@code [1, 5]}
     */
    public static int selectBannerTier(
            int columns, boolean stdoutTty, boolean hasDevTty, boolean screenReader, boolean noColor) {
        if (screenReader || noColor) {
            return 5;
        }
        if (!stdoutTty && hasDevTty) {
            return 4;
        }
        if (!stdoutTty) {
            return 5;
        }
        if (columns >= 88) {
            return 1;
        }
        if (columns >= 54) {
            return 2;
        }
        return 3;
    }

    /**
     * Renders the 5-tier adaptive SHAFT Engine CLI banner without ANSI escapes in tier 5.
     *
     * @param columns terminal width in columns
     * @param stdoutTty whether stdout is attached to a TTY
     * @param hasDevTty whether {@code /dev/tty} is available
     * @param screenReader whether screen-reader mode is enabled
     * @param noColor whether {@code NO_COLOR} mode is enabled
     * @return rendered banner text
     */
    public static String renderBanner(
            int columns, boolean stdoutTty, boolean hasDevTty, boolean screenReader, boolean noColor) {
        int tier = selectBannerTier(columns, stdoutTty, hasDevTty, screenReader, noColor);
        if (tier == 5) {
            return "[SHAFT Engine] " + PALETTE_ID + " | tier=5 | semantic-header";
        }
        int maxWidth = Math.max(1, columns - 1);
        String full = "SHAFT Engine | " + PALETTE_ID + " | tier=" + tier;
        String line1 = full.length() <= maxWidth ? full : "SHAFT | tier=" + tier;
        if (line1.length() > maxWidth) {
            line1 = line1.substring(0, maxWidth);
        }
        String rule = "-".repeat(line1.length());
        if (tier == 1) {
            return "  +==+  " + line1 + "\n  |SH|  " + rule + "\n  +==+  light=" + LIGHT_HEX + " dark=" + DARK_HEX;
        }
        return line1 + "\n" + rule;
    }

    /**
     * Performs a fail-closed XML DOM allowlist SVG check rejecting DOCTYPE/XXE, scripts,
     * foreignObject, stylesheets, animations, event handlers, {@code xml:base}, CSS escapes,
     * external/unclosed URLs, top-level processing instructions, foreign namespaces, non-SVG
     * roots, and forbidden {@code #C4162A}, {@code #526378}, and {@code #484848}
     * (including entity-decoded and {@code rgb(...)} forms).
     *
     * @param svg SVG markup text
     * @return {@code true} when SVG parses cleanly and satisfies the strict allowlist
     */
    public static boolean isSvgSafe(@Nullable String svg) {
        if (svg == null || svg.isBlank()) {
            return false;
        }
        String upper = svg.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY") || upper.contains("<?XML-STYLESHEET")) {
            return false;
        }
        Document doc = parseHardenedXml(svg);
        if (doc == null) {
            return false;
        }
        Element root = doc.getDocumentElement();
        if (root == null || !"svg".equals(localNameLower(root)) || !isAllowedSvgNamespace(root)) {
            return false;
        }
        return validateSvgSubtree(doc);
    }

    private static @Nullable Document parseHardenedXml(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(STRICT_XML_ERRORS);
            return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (ParserConfigurationException | SAXException | IOException e) {
            return null;
        }
    }

    private static boolean isAllowedSvgNamespace(Element element) {
        String ns = element.getNamespaceURI();
        return ns == null || SVG_NAMESPACE.equals(ns);
    }

    private static boolean validateSvgSubtree(Node root) {
        Deque<Node> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            Node node = stack.pop();
            short type = node.getNodeType();
            if (type == Node.PROCESSING_INSTRUCTION_NODE) {
                return false;
            }
            if ((type == Node.TEXT_NODE || type == Node.CDATA_SECTION_NODE)
                    && containsForbiddenColor(node.getNodeValue())) {
                return false;
            }
            if (type == Node.ELEMENT_NODE && !validateElement((Element) node)) {
                return false;
            }
            NodeList children = node.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                stack.push(children.item(i));
            }
        }
        return true;
    }

    private static boolean validateElement(Element element) {
        if (!ALLOWED_SVG_TAGS.contains(localNameLower(element)) || !isAllowedSvgNamespace(element)) {
            return false;
        }
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            if (!isSafeAttribute((Attr) attrs.item(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeAttribute(Attr attr) {
        String name = localNameLower(attr);
        String value = attr.getValue();
        if (name.startsWith("on") || "base".equals(name) || containsForbiddenColor(value)) {
            return false;
        }
        if ("href".equals(name) && !isFragmentOnlyRef(value)) {
            return false;
        }
        if ("style".equals(name) && isUnsafeStyle(value)) {
            return false;
        }
        return allCssUrlsAreFragments(value);
    }

    private static boolean isUnsafeStyle(String value) {
        return value.indexOf('\\') >= 0 || DANGEROUS_STYLE_PATTERN.matcher(value).find();
    }

    private static String localNameLower(Node node) {
        String local = node.getLocalName();
        String name = local != null ? local : node.getNodeName();
        return name.toLowerCase(Locale.ROOT);
    }

    private static boolean containsForbiddenColor(@Nullable String text) {
        if (text == null) {
            return false;
        }
        String uncommented = CSS_COMMENT_PATTERN.matcher(text).replaceAll(" ");
        String upper = uncommented.toUpperCase(Locale.ROOT);
        for (String forbidden : FORBIDDEN_HEX_COLORS) {
            if (upper.contains(forbidden)) {
                return true;
            }
        }
        return FORBIDDEN_RGB_PATTERN.matcher(uncommented).find();
    }

    private static boolean isFragmentOnlyRef(String raw) {
        String cleaned = raw.strip();
        return cleaned.startsWith("#") && cleaned.length() > 1;
    }

    private static boolean allCssUrlsAreFragments(String value) {
        Matcher matcher = URL_OPEN_PATTERN.matcher(value);
        int pos = 0;
        while (matcher.find(pos)) {
            int close = value.indexOf(')', matcher.end());
            if (close < 0) {
                return false;
            }
            String target = value.substring(matcher.end(), close).strip();
            if (target.length() >= 2
                    && ((target.startsWith("\"") && target.endsWith("\""))
                    || (target.startsWith("'") && target.endsWith("'")))) {
                target = target.substring(1, target.length() - 1).strip();
            }
            if (!isFragmentOnlyRef(target)) {
                return false;
            }
            pos = close + 1;
        }
        return true;
    }

    /**
     * Counts compound {@code <path>} and primitive geometry nodes outside XML comments.
     *
     * @param svg SVG markup text
     * @return total matched geometry node count
     */
    public static int countSvgNodes(@Nullable String svg) {
        if (svg == null) {
            return 0;
        }
        String stripped = stripXmlComments(svg);
        int total = 0;
        Matcher matcher = SVG_NODE_PATTERN.matcher(stripped);
        while (matcher.find()) {
            total++;
        }
        return total;
    }

    private static String stripXmlComments(String input) {
        StringBuilder out = new StringBuilder(input.length());
        int i = 0;
        while (i < input.length()) {
            if (input.startsWith("<!--", i)) {
                int end = input.indexOf("-->", i + 4);
                if (end < 0) {
                    break;
                }
                out.append(' ');
                i = end + 3;
            } else {
                out.append(input.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    /**
     * Asserts that PNG bytes carry a valid PNG signature, complete 33-byte {@code IHDR} chunk,
     * valid RGBA fields ({@code color_type == 6}, positive dimensions, valid bit depth/filter/
     * compression/interlace), and matching chunk CRC-32.
     *
     * @param pngBytes raw PNG bytes
     * @return {@code true} when header is a valid RGBA PNG {@code IHDR}
     */
    public static boolean isRgbaPngColorType6(byte @Nullable [] pngBytes) {
        if (pngBytes == null || pngBytes.length < PNG_IHDR_TOTAL_BYTES || !hasPngSignature(pngBytes)) {
            return false;
        }
        ByteBuffer buf = ByteBuffer.wrap(pngBytes);
        return hasValidRgbaIhdrFields(pngBytes, buf) && hasMatchingIhdrCrc(pngBytes, buf);
    }

    private static boolean hasPngSignature(byte[] pngBytes) {
        for (int i = 0; i < PNG_HEADER_BYTES.length; i++) {
            if (pngBytes[i] != PNG_HEADER_BYTES[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasValidRgbaIhdrFields(byte[] pngBytes, ByteBuffer buf) {
        int ihdrLen = buf.getInt(8);
        String chunkType = new String(pngBytes, 12, 4, StandardCharsets.US_ASCII);
        int bitDepth = pngBytes[24] & 0xFF;
        int colorType = pngBytes[25] & 0xFF;
        int compression = pngBytes[26] & 0xFF;
        int filter = pngBytes[27] & 0xFF;
        int interlace = pngBytes[28] & 0xFF;
        return ihdrLen == 13
                && "IHDR".equals(chunkType)
                && buf.getInt(16) > 0
                && buf.getInt(20) > 0
                && (bitDepth == 8 || bitDepth == 16)
                && colorType == 6
                && compression == 0
                && filter == 0
                && (interlace == 0 || interlace == 1);
    }

    private static boolean hasMatchingIhdrCrc(byte[] pngBytes, ByteBuffer buf) {
        CRC32 crc = new CRC32();
        crc.update(pngBytes, 12, 17);
        return (int) crc.getValue() == buf.getInt(29);
    }

    /**
     * Computes the lowercase SHA-256 hex digest for deterministic golden comparisons.
     *
     * @param payload input byte array
     * @return 64-character lowercase hex digest
     */
    public static String sha256Hex(byte[] payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(payload));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable in JDK 17 runtime", e);
        }
    }

    /**
     * Performs a constant-time equality check against a strict 64-char golden SHA-256 hex digest.
     *
     * @param payload input byte array
     * @param expectedHex expected SHA-256 hex digest
     * @return {@code true} when digests match
     */
    public static boolean matchesGoldenDigest(byte[] payload, @Nullable String expectedHex) {
        if (expectedHex == null) {
            return false;
        }
        String candidate = expectedHex.strip();
        if (!HEX_64_PATTERN.matcher(candidate).matches()) {
            return false;
        }
        String actual = sha256Hex(payload);
        return MessageDigest.isEqual(
                actual.getBytes(StandardCharsets.US_ASCII),
                candidate.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }
}
