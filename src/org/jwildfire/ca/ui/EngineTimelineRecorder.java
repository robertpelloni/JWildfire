package org.jwildfire.ca.ui;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;

import org.jwildfire.ca.ui.VoCEngineAdapters.VoCEngineAdapter;

/**
 * Records an engine's evolution to numbered PNG frames plus an animated GIF
 * (IDEAS.md: "Engine timeline recorder ... pairs with Easy Movie Maker and
 * the OBJ sequence export"). Headless over the same {@link VoCEngineAdapter}
 * contract the Engine Lab preview renders through, so every frame is exactly
 * what the preview would have shown at that step.
 *
 * Why no WebM here: Java ships no muxer and bolting on a native encoder would
 * duplicate the Easy Movie Maker video path. The numbered PNGs are the
 * ffmpeg-friendly handoff; the animated GIF is the zero-dependency playable
 * preview. The GIF frame delay is fixed at 100ms because engines step abstract
 * generations with no wall-clock contract - a fixed display cadence is the
 * honest choice over fake "real-time" timing.
 */
public final class EngineTimelineRecorder {

  /** GIF display delay in hundredths of a second (10 = 100ms per frame). */
  private static final int GIF_DELAY_CENTIS = 10;

  private EngineTimelineRecorder() {
  }

  /**
   * Records the adapter's evolution into {@code outDir}.
   *
   * Frame contract (tested): frame 0 is the state after the first
   * {@code stride} steps; then every {@code stride}-th step; the final state
   * is always captured even between strides. So for {@code steps > 0} the
   * frame count is ceil(steps / stride), and for {@code steps <= 0} exactly
   * one frame (the current state) is written. {@code stride} is clamped to
   * >= 1.
   *
   * Output: {@code baseName_0000.png} ... {@code baseName_NNNN.png} and, when
   * {@code alsoGif}, one looping {@code baseName.gif} holding every frame.
   * NOTE: recording advances the adapter exactly {@code steps} ticks - the
   * caller's preview (if any) ends on the final recorded state.
   *
   * @param width  expected frame width; validated against getArgb().length
   * @param height expected frame height
   * @return the number of PNG frames written
   */
  public static int record(VoCEngineAdapter adapter, int width, int height,
      int steps, int stride, File outDir, String baseName, boolean alsoGif)
      throws IOException {
    if (adapter == null) {
      throw new IOException("no adapter to record");
    }
    if (baseName == null || baseName.trim().isEmpty()) {
      throw new IOException("empty output base name");
    }
    if (width <= 0 || height <= 0) {
      throw new IOException("bad frame size " + width + "x" + height);
    }
    if (!outDir.isDirectory() && !outDir.mkdirs()) {
      throw new IOException("cannot create output dir " + outDir);
    }
    int safeSteps = Math.max(0, steps);
    int safeStride = Math.max(1, stride);

    List<BufferedImage> frames = new ArrayList<>();
    if (safeSteps == 0) {
      frames.add(capture(adapter, width, height));
    } else {
      for (int s = 1; s <= safeSteps; s++) {
        adapter.tick();
        if (s % safeStride == 0 || s == safeSteps) {
          frames.add(capture(adapter, width, height));
        }
      }
    }

    for (int i = 0; i < frames.size(); i++) {
      File png = new File(outDir, baseName + "_" + String.format("%04d", i) + ".png");
      if (!ImageIO.write(frames.get(i), "png", png)) {
        throw new IOException("no PNG writer available");
      }
    }
    if (alsoGif) {
      writeGif(frames, new File(outDir, baseName + ".gif"));
    }
    return frames.size();
  }

  /** Snapshots one adapter frame; size mismatch is a hard error, not a crop. */
  private static BufferedImage capture(VoCEngineAdapter adapter, int width, int height)
      throws IOException {
    int[] argb = adapter.getArgb();
    if (argb.length != width * height) {
      throw new IOException("adapter frame is " + argb.length + " px, expected "
          + (width * height));
    }
    BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    img.setRGB(0, 0, width, height, argb, 0, width);
    return img;
  }

  /**
   * Writes every frame into one looping animated GIF. The loop extension
   * (NETSCAPE2.0) is only emitted on the first frame per the format's
   * convention; readers honor the first occurrence.
   */
  private static void writeGif(List<BufferedImage> frames, File file) throws IOException {
    ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
    try (ImageOutputStream ios = ImageIO.createImageOutputStream(file)) {
      writer.setOutput(ios);
      writer.prepareWriteSequence(null);
      ImageWriteParam param = writer.getDefaultWriteParam();
      for (int i = 0; i < frames.size(); i++) {
        IIOMetadata meta = writer.getDefaultImageMetadata(
            new ImageTypeSpecifier(frames.get(i)), param);
        applyGifAnimation(meta, i == 0);
        writer.writeToSequence(new IIOImage(frames.get(i), null, meta), param);
      }
      writer.endWriteSequence();
    } finally {
      writer.dispose();
    }
  }

  private static void applyGifAnimation(IIOMetadata meta, boolean firstFrame) throws IOException {
    final String format = "javax_imageio_gif_image_1.0";
    IIOMetadataNode root = (IIOMetadataNode) meta.getAsTree(format);
    IIOMetadataNode gce = new IIOMetadataNode("GraphicControlExtension");
    gce.setAttribute("disposalMethod", "none");
    gce.setAttribute("userInputFlag", "FALSE");
    gce.setAttribute("transparentColorFlag", "FALSE");
    gce.setAttribute("delayTime", Integer.toString(GIF_DELAY_CENTIS));
    gce.setAttribute("transparentColorIndex", "0");
    root.appendChild(gce);
    if (firstFrame) {
      IIOMetadataNode app = new IIOMetadataNode("ApplicationExtensions");
      IIOMetadataNode ext = new IIOMetadataNode("ApplicationExtension");
      ext.setAttribute("applicationID", "NETSCAPE");
      ext.setAttribute("authenticationCode", "2.0");
      // 3-byte loop block: sub-block id 1, iteration count 0 = loop forever.
      ext.setUserObject(new byte[] { 0x1, 0x0, 0x0 });
      app.appendChild(ext);
      root.appendChild(app);
    }
    meta.setFromTree(format, root);
  }
}
