package com.shaft.gui.internal.image;

import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.internal.ReportManagerHelper;
import com.shaft.tools.io.internal.SingleFileArtifactGuardrails;
import org.imgscalr.Scalr;

import javax.imageio.*;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.FileImageOutputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.RenderedImage;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.regex.Pattern;

/**
 * Manages the creation, frame-appending, and finalisation of animated GIF files that visualise
 * test execution steps in the SHAFT framework.
 *
 * <p>Each test thread gets its own GIF session through {@link ThreadLocal}, making this class safe
 * for parallel test execution. A new GIF is started automatically when the first screenshot is
 * captured; subsequent screenshots are appended as additional frames.
 *
 * <p>GIF creation is controlled by the {@code SHAFT.Properties.visuals.createAnimatedGif()} flag.
 * When disabled, all methods in this class are effectively no-ops.
 *
 * <p>Example (managed automatically by the SHAFT framework):
 * <pre>{@code
 * AnimatedGifManager.startOrAppendToAnimatedGif(screenshotBytes);
 * // ... test steps ...
 * String gifPath = AnimatedGifManager.attachAnimatedGif();
 * }</pre>
 */
@SuppressWarnings("ConstantValue")
public class AnimatedGifManager {
    protected static final Boolean DETAILED_GIF = true;
    protected static final Pattern LIGHTWEIGHT_GIF_PATTERN = Pattern.compile(
            "(.*validation.*)|(.*verify.*)|(.*assert.*)|(.*click.*)|(.*tap.*)|(.*key.*)|(.*navigate.*)|(.*type.*)");
    private static final int GIF_SIZE = 1280;
    private static final int SINGLE_FILE_GIF_SIZE = 960;
    private static final ThreadLocal<GifSession> gifSession = new ThreadLocal<>();
    private static final ThreadLocal<String> gifRelativePathWithFileName = ThreadLocal.withInitial(() -> "");
    private static final ThreadLocal<Boolean> retryAutoEnabled = ThreadLocal.withInitial(() -> false);
    private static final DateTimeFormatter GIF_FILENAME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private final ImageWriter gifWriter;
    private final ImageWriteParam imageWriteParam;
    private final IIOMetadata imageMetaData;

    /**
     * Creates a new GifSequenceWriter
     *
     * @param outputStream        the ImageOutputStream to be written to
     * @param imageType           one of the imageTypes specified in BufferedImage
     * @param timeBetweenFramesMS the time between frames in milliseconds
     * @throws IOException if no gif ImageWriters are found
     */
    protected AnimatedGifManager(ImageOutputStream outputStream, int imageType, int timeBetweenFramesMS) throws IOException {
        gifWriter = getWriter();
        imageWriteParam = gifWriter.getDefaultWriteParam();
        var imageTypeSpecifier = ImageTypeSpecifier.createFromBufferedImageType(imageType);

        imageMetaData = gifWriter.getDefaultImageMetadata(imageTypeSpecifier, imageWriteParam);

        String metaFormatName = imageMetaData.getNativeMetadataFormatName();

        IIOMetadataNode root = (IIOMetadataNode) imageMetaData.getAsTree(metaFormatName);

        IIOMetadataNode graphicsControlExtensionNode = getNode(root, "GraphicControlExtension");

        graphicsControlExtensionNode.setAttribute("disposalMethod", "none");
        graphicsControlExtensionNode.setAttribute("userInputFlag", "FALSE");
        graphicsControlExtensionNode.setAttribute("transparentColorFlag", "FALSE");
        graphicsControlExtensionNode.setAttribute("delayTime", Integer.toString(Math.round(timeBetweenFramesMS / 10.0f)));
        graphicsControlExtensionNode.setAttribute("transparentColorIndex", "0");

        IIOMetadataNode commentsNode = getNode(root, "CommentExtensions");
        commentsNode.setAttribute("CommentExtension", "Created by MAH");

        IIOMetadataNode appExtensionsNode = getNode(root, "ApplicationExtensions");

        var child = new IIOMetadataNode("ApplicationExtension");

        child.setAttribute("applicationID", "NETSCAPE");
        child.setAttribute("authenticationCode", "2.0");

        var loop = 0;

        child.setUserObject(new byte[]{0x1, (byte) (loop & 0xFF), (byte) ((loop >> 8) & 0xFF)});
        appExtensionsNode.appendChild(child);

        imageMetaData.setFromTree(metaFormatName, root);

        gifWriter.setOutput(outputStream);

        gifWriter.prepareWriteSequence(null);
    }

    /**
     * Marks whether GIF capture was temporarily auto-enabled for a retry attempt.
     *
     * @param active {@code true} when auto-enabled by {@code RetryAnalyzer}
     */
    public static void markRetryAutoEnabled(boolean active) {
        if (active) retryAutoEnabled.set(true);
        else retryAutoEnabled.remove();
    }

    /**
     * Finalises and attaches the current thread's animated GIF to the Allure report, then
     * resets the thread-local GIF state so a new GIF can be started for the next test.
     *
     * <p>This method is a no-op when {@code SHAFT.Properties.visuals.createAnimatedGif()}
     * is {@code false} or when no GIF has been started for the current thread.
     *
     * <p>Example:
     * <pre>{@code
     * String gifPath = AnimatedGifManager.attachAnimatedGif();
     * }</pre>
     *
     * @return the relative file-system path of the attached GIF, or an empty string if nothing was attached
     */
    public static String attachAnimatedGif() {
        try {
            GifSession session = gifSession.get();
            if (session != null && !gifRelativePathWithFileName.get().isEmpty()) {
                try {
                    String gifRelativePath = session.gifPath();
                    var gifFile = Paths.get(gifRelativePath);
                    if (Boolean.TRUE.equals(retryAutoEnabled.get())
                            && SingleFileArtifactGuardrails.isSingleFileMode()
                            && Boolean.TRUE.equals(ReportManagerHelper.isCurrentTestPassed())) {
                        session.discard();
                        Files.deleteIfExists(gifFile);
                        return "";
                    }
                    session.finish();
                    if (!Properties.visuals.createAnimatedGif() || !session.hasFrames()) return "";
                    int maxMb = Properties.reporting == null ? 4 : Properties.reporting.singleFileMaxGifMb();
                    SingleFileArtifactGuardrails.attachMediaWithSingleFileBudget(
                            "Animated Gif", String.valueOf(System.currentTimeMillis()), gifFile, maxMb);
                    return gifRelativePath;
                } catch (IOException | NullPointerException | IllegalStateException e) {
                    ReportManagerHelper.logDiscrete(e);
                } finally {
                    gifSession.remove();
                    gifRelativePathWithFileName.remove();
                }
            }
            return "";
        } finally {
            retryAutoEnabled.remove();
        }
    }

    /**
     * Appends a screenshot frame to the current thread's animated GIF, or starts a new GIF
     * if one has not yet been created for the current thread.
     *
     * <p>This method is a no-op when {@code SHAFT.Properties.visuals.createAnimatedGif()}
     * is {@code false}.
     *
     * <p>Example:
     * <pre>{@code
     * byte[] screenshot = ((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES);
     * AnimatedGifManager.startOrAppendToAnimatedGif(screenshot);
     * }</pre>
     *
     * @param screenshot the raw PNG screenshot bytes to append as the next GIF frame;
     *                   if {@code null} the call is silently ignored
     */
    public static void startOrAppendToAnimatedGif(byte[] screenshot) {
        startOrAppendToAnimatedGif(screenshot, false);
    }

    /**
     * Appends a screenshot frame to the current thread's animated GIF, optionally skipping
     * SHAFT watermark overlay when the screenshot bytes already include it.
     *
     * @param screenshot          the raw PNG screenshot bytes to append as the next GIF frame;
     *                            if {@code null} the call is silently ignored
     * @param alreadyWatermarked  {@code true} when the frame already contains the SHAFT watermark
     */
    public static void startOrAppendToAnimatedGif(byte[] screenshot, boolean alreadyWatermarked) {
        // ensure that animatedGif is started, else force start it
        if (Properties.visuals.createAnimatedGif() && screenshot != null) {
            if (gifRelativePathWithFileName.get().isEmpty()) {
                startAnimatedGif(screenshot, alreadyWatermarked);
                return;
            }
            appendToAnimatedGif(screenshot, alreadyWatermarked);
        }
    }

    private static void appendToAnimatedGif(byte[] screenshot, boolean alreadyWatermarked) {
        GifSession session = gifSession.get();
        if (session != null) {
            session.enqueue(screenshot, shouldApplyWatermark(alreadyWatermarked));
        }
    }

    protected static void startAnimatedGif(byte[] screenshot) {
        startAnimatedGif(screenshot, false);
    }

    private static void startAnimatedGif(byte[] screenshot, boolean alreadyWatermarked) {
        if (Properties.visuals.createAnimatedGif() && screenshot != null) {
            String gifPath = Paths.get(Properties.paths.video(),
                    GIF_FILENAME_FORMATTER.format(ZonedDateTime.now(ZoneId.systemDefault())),
                    System.currentTimeMillis() + ".gif").toString();
            GifSession session = new GifSession(gifPath, Properties.visuals.animatedGifFrameDelay());
            gifSession.set(session);
            gifRelativePathWithFileName.set(gifPath);
            session.enqueue(screenshot, shouldApplyWatermark(alreadyWatermarked));
        }
    }

    private static boolean shouldApplyWatermark(boolean alreadyWatermarked) {
        return !alreadyWatermarked && Properties.visuals.screenshotParamsWatermark();
    }

    /**
     * Returns the first available GIF ImageWriter using
     * ImageIO.getImageWritersBySuffix("gif").
     *
     * @return a GIF ImageWriter object
     * @throws IIOException if no GIF image writers are returned
     */
    private static ImageWriter getWriter() throws IIOException {
        Iterator<ImageWriter> iterator = ImageIO.getImageWritersBySuffix("gif");
        if (!iterator.hasNext()) {
            throw new IIOException("No GIF Image Writers Exist");
        } else {
            return iterator.next();
        }
    }

    /**
     * Returns an existing child node, or creates and returns a new child node (if
     * the requested node does not exist).
     *
     * @param rootNode the <tt>IIOMetadataNode</tt> to search for the child node.
     * @param nodeName the name of the child node.
     * @return the child node, if found or a new node created with the given name.
     */
    private static IIOMetadataNode getNode(IIOMetadataNode rootNode, String nodeName) {
        int nNodes = rootNode.getLength();
        for (var i = 0; i < nNodes; i++) {
            if (rootNode.item(i).getNodeName().compareToIgnoreCase(nodeName) == 0) {
                return ((IIOMetadataNode) rootNode.item(i));
            }
        }
        var node = new IIOMetadataNode(nodeName);
        rootNode.appendChild(node);
        return (node);
    }

    /**
     * Writes the given image as the next frame in the GIF sequence using the current thread's
     * {@link ImageWriter} and metadata.
     *
     * <p>Example:
     * <pre>{@code
     * gifManager.writeToSequence(bufferedImage);
     * }</pre>
     *
     * @param img the image frame to write to the GIF sequence
     * @throws IOException if an I/O error occurs while writing the frame
     */
    protected void writeToSequence(RenderedImage img) throws IOException {
        gifWriter.writeToSequence(new IIOImage(img, null, imageMetaData), imageWriteParam);
    }

    /**
     * Close this GifSequenceWriter object. This does not close the underlying
     * stream, just finishes off the GIF.
     *
     * @throws IOException if an error occurs during writing.
     */
    protected void close() throws IOException {
        gifWriter.endWriteSequence();
    }

    static BufferedImage prepareFrame(byte[] screenshot, boolean applyWatermark) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(screenshot));
        if (image == null) {
            return null;
        }
        image = resizeForGif(image);
        if (applyWatermark) {
            ScreenshotHelper.overlayShaftEngineLogo(image);
        }
        return image;
    }

    private static BufferedImage resizeForGif(BufferedImage image) {
        int maxDim = SingleFileArtifactGuardrails.isSingleFileMode() ? SINGLE_FILE_GIF_SIZE : GIF_SIZE;
        if (image.getWidth() > maxDim || image.getHeight() > maxDim) {
            image = Scalr.resize(image, Scalr.Method.BALANCED, maxDim);
        }
        if (image.getType() != BufferedImage.TYPE_CUSTOM) {
            return image;
        }
        BufferedImage converted = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = converted.createGraphics();
        graphics.drawImage(image, 0, 0, null);
        graphics.dispose();
        return converted;
    }

    private static Throwable unwrap(Throwable throwable) {
        return throwable instanceof CompletionException && throwable.getCause() != null
                ? throwable.getCause()
                : throwable;
    }

    private static byte[] toPngBytes(BufferedImage img) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static final class GifSession {
        private final String gifPath;
        private final int frameDelay;
        private final int maxFrames;
        private final List<byte[]> head = new ArrayList<>();
        private final Deque<byte[]> tail = new ArrayDeque<>();
        private CompletableFuture<Void> frames = CompletableFuture.completedFuture(null);
        private AnimatedGifManager manager;
        private ImageOutputStream outputStream;
        private boolean hasFrames;
        private long lastDHash;
        private int lastCenter;
        private int accepted;

        private GifSession(String gifPath, int frameDelay) {
            this.gifPath = gifPath;
            this.frameDelay = frameDelay;
            this.maxFrames = Properties.reporting == null ? 60 : Properties.reporting.animatedGifMaxFrames();
        }

        private String gifPath() {
            return gifPath;
        }

        private synchronized void enqueue(byte[] screenshot, boolean applyWatermark) {
            frames = frames.thenRunAsync(() -> writeFrame(screenshot, applyWatermark))
                    .exceptionally(throwable -> {
                        ReportManagerHelper.logDiscrete(unwrap(throwable));
                        return null;
                    });
        }

        private void discard() throws IOException {
            CompletableFuture<Void> pending;
            synchronized (this) { pending = frames; }
            pending.join();
            synchronized (this) { head.clear(); tail.clear(); }
            close();
        }

        private void finish() throws IOException {
            CompletableFuture<Void> pending;
            synchronized (this) { pending = frames; }
            pending.join();
            try {
                flushBounded();
            } finally {
                close();
            }
        }

        private synchronized boolean hasFrames() {
            return hasFrames;
        }

        private void writeFrame(byte[] screenshot, boolean applyWatermark) {
            try {
                BufferedImage image = prepareFrame(screenshot, applyWatermark);
                if (image == null) return;
                long dh = SingleFileArtifactGuardrails.computeDHash64(image);
                int center = image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
                synchronized (this) {
                    if (accepted > 0 && dh == lastDHash && center == lastCenter) return;
                    lastDHash = dh;
                    lastCenter = center;
                    accepted++;
                    if (maxFrames > 0) bufferFrame(toPngBytes(image));
                    else {
                        if (manager == null) open(image);
                        manager.writeToSequence(image);
                    }
                    hasFrames = true;
                }
            } catch (IOException | RuntimeException e) {
                ReportManagerHelper.logDiscrete(e);
            }
        }

        private void bufferFrame(byte[] png) {
            int headCap = Math.max(1, maxFrames / 4);
            int tailCap = Math.max(1, maxFrames - headCap);
            if (head.size() < headCap) { head.add(png); return; }
            if (maxFrames == 1) { head.set(0, png); return; }
            if (tail.size() >= tailCap) tail.removeFirst();
            tail.addLast(png);
        }

        private synchronized void flushBounded() throws IOException {
            if (maxFrames <= 0 || head.isEmpty()) return;
            List<byte[]> all = new ArrayList<>(head.size() + tail.size());
            all.addAll(head);
            all.addAll(tail);
            head.clear();
            tail.clear();
            boolean wroteAny = false;
            for (byte[] png : all) {
                BufferedImage frame = ImageIO.read(new ByteArrayInputStream(png));
                if (frame == null) continue;
                frame = normalizeFrameType(frame);
                if (manager == null) open(frame);
                manager.writeToSequence(frame);
                wroteAny = true;
            }
            hasFrames = wroteAny;
        }

        private static BufferedImage normalizeFrameType(BufferedImage frame) {
            if (frame.getType() != BufferedImage.TYPE_CUSTOM) {
                return frame;
            }
            BufferedImage rgb = new BufferedImage(frame.getWidth(), frame.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            try {
                g.drawImage(frame, 0, 0, null);
            } finally {
                g.dispose();
            }
            return rgb;
        }

        private void open(BufferedImage firstImage) throws IOException {
            File gifFile = new File(gifPath);
            Files.createDirectories(gifFile.toPath().getParent());
            outputStream = new FileImageOutputStream(gifFile);
            manager = new AnimatedGifManager(outputStream, firstImage.getType(), frameDelay);
        }

        private synchronized void close() throws IOException {
            IOException failure = null;
            if (manager != null) {
                try {
                    manager.close();
                } catch (IOException e) {
                    failure = e;
                }
            }
            if (outputStream != null) {
                try {
                    outputStream.close();
                } catch (IOException e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }
}
