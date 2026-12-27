package com.shaft.tools.io.internal;

import com.shaft.properties.internal.Properties;

import javax.annotation.Nullable;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/** Companion size guardrails for GIFs, Appium videos, and page snapshots under {@code allure.singleFile=true}. */
public final class SingleFileArtifactGuardrails {
  static final long BYTES_PER_KIB = 1024L;
  static final long BYTES_PER_MIB = 1024L * 1024L;
  static final long SINGLE_FILE_TRACE_DOM_CAP_BYTES = 4L * BYTES_PER_MIB;
  private static final DateTimeFormatter DIR_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
  private static final AtomicLong SNAPSHOT_SEQ = new AtomicLong();

  private SingleFileArtifactGuardrails() {
    throw new IllegalStateException("Utility class");
  }

  /**
   * Classified and size-bounded page-source snapshot payload.
   *
   * @param attachmentType Allure handler category
   * @param logLabel checkpoint label
   * @param fileExtension canonical extension
   * @param contentType canonical MIME type
   * @param inlineContent bounded UTF-8 text
   * @param truncated whether content exceeded {@code pageSnapshotMaxKb}
   * @param sidecarPath persisted full-snapshot path when truncated
   */
  public record SnapshotPayload(
      String attachmentType, String logLabel, String fileExtension, String contentType,
      String inlineContent, boolean truncated, String sidecarPath) {}

  /**
   * Returns {@code true} when {@code allure.singleFile} is enabled.
   *
   * @return single-file report state
   */
  public static boolean isSingleFileMode() {
    try {
      return Properties.allure == null || Properties.allure.singleFile();
    } catch (RuntimeException ignored) {
      return true;
    }
  }

  /**
   * Evaluates {@code whenToTakePageSourceSnapshot} for element actions, honoring {@code Never} on failure.
   *
   * @param passFailStatus {@code Boolean.FALSE} on failure, {@code Boolean.TRUE} on pass
   * @return {@code true} when page source should be captured
   */
  public static boolean shouldCaptureActionPageSnapshot(@Nullable Boolean passFailStatus) {
    String raw = Properties.visuals == null ? "Never" : Properties.visuals.whenToTakePageSourceSnapshot();
    String policy = raw == null ? "never" : raw.trim().toLowerCase(Locale.ROOT);
    return switch (policy) {
      case "never", "" -> false;
      case "always" -> true;
      default -> Boolean.FALSE.equals(passFailStatus);
    };
  }

  /**
   * Filters step attachments so only stack-trace text is appended to {@code statusDetails.trace}.
   *
   * @param attachment three-element SHAFT step attachment tuple
   * @return {@code true} for exception/stack-trace strings only
   */
  public static boolean isStackTraceAttachment(@Nullable List<Object> attachment) {
    if (attachment == null || attachment.size() <= 2 || !(attachment.get(2) instanceof CharSequence text)) {
      return false;
    }
    if (text.isEmpty() || attachment.get(0) == null) return false;
    String type = attachment.get(0).toString().toLowerCase(Locale.ROOT);
    return type.contains("stack trace") || type.contains("exception");
  }

  /**
   * Classifies MHTML, HTML, and Appium XML page snapshots and enforces {@code pageSnapshotMaxKb} in single-file mode.
   *
   * @param rawSnapshot raw snapshot string
   * @param actionLabel action or validation label
   * @return classified and bounded {@link SnapshotPayload}
   */
  public static SnapshotPayload guardPageSnapshot(@Nullable String rawSnapshot, @Nullable String actionLabel) {
    String safe = rawSnapshot == null ? "" : rawSnapshot;
    Kind k = classify(safe);
    int maxKb = Properties.reporting == null ? 512 : Properties.reporting.pageSnapshotMaxKb();
    if (safe.isEmpty() || !isSingleFileMode() || maxKb <= 0) {
      return new SnapshotPayload(k.type(), k.label(), k.ext(), k.mime(), safe, false, "");
    }
    long maxBytes = maxKb * BYTES_PER_KIB;
    byte[] utf8 = safe.getBytes(StandardCharsets.UTF_8);
    if (utf8.length <= maxBytes) {
      return new SnapshotPayload(k.type(), k.label(), k.ext(), k.mime(), safe, false, "");
    }
    String saved = persistSnapshot(utf8, actionLabel, k.ext());
    String prefix = utf8Prefix(utf8, (int) Math.min(Integer.MAX_VALUE, maxBytes));
    String note = notice(k.markup(), utf8.length, maxBytes, saved);
    return new SnapshotPayload(k.type(), k.label(), k.ext(), k.mime(), prefix + System.lineSeparator() + note, true, saved);
  }

  /**
   * Returns {@code true} when passing test video attachment is suppressed ({@code videoAttachOnPass=false}).
   *
   * @return {@code true} when automatic video attachment should be skipped
   */
  public static boolean shouldSuppressPassingVideo() {
    boolean attachOnPass = Properties.reporting != null && Properties.reporting.videoAttachOnPass();
    return !attachOnPass && Boolean.TRUE.equals(ReportManagerHelper.isCurrentTestPassed());
  }

  /**
   * Normalizes configured mobile scale to Android {@code widthxheight}.
   *
   * @param scale scale string
   * @return Android video size token
   */
  public static String normalizeAndroidVideoSize(@Nullable String scale) {
    return cleanScale(scale).replace(':', 'x');
  }

  /**
   * Normalizes configured mobile scale to iOS {@code width:height}.
   *
   * @param scale scale string
   * @return iOS video scale token
   */
  public static String normalizeIosVideoScale(@Nullable String scale) {
    return cleanScale(scale).replace('x', ':');
  }

  /**
   * Materializes a stopped recording stream under {@code video.folder} and attaches it within {@code singleFileMaxVideoMb}.
   *
   * @param stream active video stream
   * @param testMethodName test method name
   * @return materialized recording path, or empty string when suppressed
   * @throws IOException on file write error
   */
  public static String saveAndAttachVideoStream(InputStream stream, @Nullable String testMethodName) throws IOException {
    if (shouldSuppressPassingVideo()) {
      com.shaft.tools.io.ReportManager.logDiscrete("Skipping automatic video attachment for passing test.");
      return "";
    }
    String base = sanitize(testMethodName == null || testMethodName.isBlank() ? "recording" : testMethodName);
    Path out = Path.of(Properties.paths.video(), DIR_TS.format(ZonedDateTime.now(ZoneId.systemDefault())),
        System.currentTimeMillis() + "_" + SNAPSHOT_SEQ.incrementAndGet() + "_" + base + ".mp4");
    Path parent = out.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Files.copy(stream, out, StandardCopyOption.REPLACE_EXISTING);
    int maxMb = Properties.reporting == null ? 5 : Properties.reporting.singleFileMaxVideoMb();
    attachMediaWithSingleFileBudget("Video Recording", testMethodName, out, maxMb);
    return out.toString();
  }

  /**
   * Attaches MP4/GIF inline when within {@code maxInlineMb}, or emits a compact HTML sidecar reference in single-file mode.
   *
   * @param attachmentType logical type
   * @param attachmentName logical name
   * @param mediaPath media path on disk
   * @param maxInlineMb inline MiB budget ({@code 0} always externalizes; {@code < 0} unlimited)
   * @return {@code true} when externalized to an HTML sidecar card
   * @throws IOException when stat fails
   */
  public static boolean attachMediaWithSingleFileBudget(
      String attachmentType, @Nullable String attachmentName, Path mediaPath, int maxInlineMb) throws IOException {
    long size = Files.size(mediaPath);
    Path fn = mediaPath.getFileName();
    String fileName = fn == null ? "artifact" : fn.toString();
    String safeName = (attachmentName == null || attachmentName.isBlank()) ? fileName : attachmentName;
    if (!shouldExternalize(size, maxInlineMb)) {
      AttachmentReporter.attachBasedOnFileType(
          attachmentType, fileName, mediaPath, attachmentType + " - " + safeName);
      return false;
    }
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    buf.writeBytes(sidecarHtml(attachmentType, safeName, mediaPath, size, maxInlineMb).getBytes(StandardCharsets.UTF_8));
    AttachmentReporter.attachBasedOnFileType(
        "html", safeName + "-sidecar.html", buf, attachmentType + " (Sidecar Reference) - " + safeName);
    return true;
  }

  /**
   * Computes a 64-bit {@code 9x8} horizontal-gradient perceptual dHash for GIF frame deduplication.
   *
   * @param image buffered image frame
   * @return 64-bit perceptual difference hash
   */
  public static long computeDHash64(BufferedImage image) {
    int w = Math.max(1, image.getWidth());
    int h = Math.max(1, image.getHeight());
    long hash = 0L;
    int bit = 0;
    for (int r = 0; r < 8; r++) {
      int y = Math.min(h - 1, (r * h) / 8);
      int prev = luma(image.getRGB(0, y));
      for (int c = 1; c <= 8; c++) {
        int cur = luma(image.getRGB(Math.min(w - 1, (c * w) / 9), y));
        if (cur > prev) hash |= (1L << bit);
        prev = cur;
        bit++;
      }
    }
    return hash;
  }

  static long effectiveActionDomBudgetBytes(long configuredBytes) {
    return isSingleFileMode() ? Math.min(configuredBytes, SINGLE_FILE_TRACE_DOM_CAP_BYTES) : configuredBytes;
  }

  private static boolean shouldExternalize(long sizeBytes, int maxMb) {
    return isSingleFileMode() && maxMb >= 0 && (maxMb == 0 || sizeBytes > maxMb * BYTES_PER_MIB);
  }

  private static int luma(int argb) {
    return (((argb >> 16) & 0xFF) * 77 + ((argb >> 8) & 0xFF) * 150 + (argb & 0xFF) * 29) >> 8;
  }

  private static String cleanScale(@Nullable String scale) {
    String s = scale == null ? "" : scale.trim().toLowerCase(Locale.ROOT);
    return s.matches("[1-9][0-9]{1,3}[:x][1-9][0-9]{1,3}") ? s : "540:960";
  }

  private record Kind(String type, String label, String ext, String mime, boolean markup) {}

  private static Kind classify(String raw) {
    int i = 0;
    while (i < raw.length() && (raw.charAt(i) == '\uFEFF' || Character.isWhitespace(raw.charAt(i)))) i++;
    String head = raw.substring(i, Math.min(raw.length(), i + 96));
    String low = head.toLowerCase(Locale.ROOT);
    if (head.startsWith("From: <Saved by Blink>") || low.contains("multipart/related")) {
      return new Kind("Page Snapshot", "page snapshot", ".mhtml", "multipart/related", false);
    }
    if (low.startsWith("<!doctype html") || low.startsWith("<html")) {
      return new Kind("Page HTML", "page HTML", ".html", "text/html", true);
    }
    if (low.startsWith("<?xml") || low.startsWith("<hierarchy") || low.startsWith("<appiumaut") || low.startsWith("<xcuielementtype")) {
      return new Kind("Page Source XML", "page XML", ".xml", "text/xml", true);
    }
    return new Kind("Page Source", "page source", ".txt", "text/plain", false);
  }

  private static String persistSnapshot(byte[] utf8, @Nullable String label, String ext) {
    try {
      Path dir = Path.of("target", "page-snapshots");
      Files.createDirectories(dir);
      String name = System.currentTimeMillis() + "-" + SNAPSHOT_SEQ.incrementAndGet() + "-"
          + sanitize(label == null ? "snapshot" : label) + ext;
      Path out = dir.resolve(name);
      Files.write(out, utf8);
      return displayPath(out);
    } catch (IOException ignored) {
      return "";
    }
  }

  static String utf8Prefix(byte[] utf8, int maxBytes) {
    int end = Math.min(utf8.length, Math.max(0, maxBytes));
    if (end < utf8.length && (utf8[end] & 0xC0) == 0x80) {
      while (end > 0 && (utf8[end - 1] & 0xC0) == 0x80) end--;
      if (end > 0) end--;
    }
    return new String(utf8, 0, end, StandardCharsets.UTF_8);
  }

  private static String notice(boolean markup, int orig, long cap, String saved) {
    String loc = saved.isEmpty() ? "target/page-snapshots/" : saved;
    String msg = "[SHAFT single-file guardrail] Truncated page snapshot from " + orig + " bytes to " + cap
        + " bytes (full artifact: " + loc + "; adjust pageSnapshotMaxKb).";
    return markup ? "<!-- " + msg.replace("--", "- -") + " -->" : msg;
  }

  private static String sidecarHtml(String type, String name, Path path, long size, int maxMb) {
    String rel = esc(displayPath(path));
    String mib = String.format(Locale.ROOT, "%.2f MiB (%d B)", size / (double) BYTES_PER_MIB, size);
    return "<!doctype html><html><head><meta charset=\"utf-8\"><style>body{font:13px/1.45 system-ui,sans-serif;padding:12px;margin:0}"
        + ".c{border:1px solid #d0d7de;border-radius:8px;padding:10px 14px}code{background:#eff1f3;padding:1px 4px;border-radius:4px}</style></head>"
        + "<body><div class=\"c\"><strong>" + esc(type) + " externalized by SHAFT single-file guardrail</strong>"
        + "<p><code>" + esc(name) + "</code> (" + mib + ") exceeds inline budget (" + maxMb + " MiB).</p>"
        + "<p>Local artifact path: <code>" + rel + "</code> (SHA-256: <code>" + sha16(path) + "</code>)</p></div></body></html>";
  }

  private static String sha16(Path file) {
    try (InputStream in = Files.newInputStream(file)) {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] buf = new byte[65536];
      int n;
      while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
      return HexFormat.of().formatHex(md.digest()).substring(0, 16);
    } catch (IOException | NoSuchAlgorithmException ignored) {
      return "unavailable";
    }
  }

  private static String displayPath(Path p) {
    Path abs = p.toAbsolutePath().normalize();
    Path cwd = Path.of("").toAbsolutePath().normalize();
    return (abs.startsWith(cwd) ? cwd.relativize(abs) : abs).toString().replace('\\', '/');
  }

  private static String sanitize(String v) {
    String c = v.replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
    return c.isEmpty() ? "artifact" : (c.length() > 48 ? c.substring(0, 48) : c);
  }

  private static String esc(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
  }
}
