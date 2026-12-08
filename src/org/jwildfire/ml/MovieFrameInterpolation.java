package org.jwildfire.ml;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.imageio.ImageIO;

/**
 * File-level frame interpolation for Easy Movie Maker (TODO.md: "File-level
 * Easy Movie Maker hookup (frame extraction/encoding)" / ROADMAP.md: "Implement
 * video interpolation (FILM, RIFE) for Easy Movie Maker").
 *
 * Reads a directory of PNG frames and writes an interpolated sequence -
 * {@code n + (n-1)*factor} frames - inserting {@code factor} in-betweens per
 * consecutive pair at alphas 1/(factor+1) ... factor/(factor+1). This is the
 * handoff layer: the Engine Lab timeline recorder and the movie renderer both
 * produce numbered PNG sequences, and this turns any of them into a
 * slow-motion-ready sequence for ffmpeg/WebM encoding.
 *
 * Interpolation happens behind the {@link FrameInterpolator} seam at ARGB
 * level, so the contract is testable without a Python ML stack; the shipped
 * implementation is {@link MlFrameInterpolator} (FILM/RIFE over the RPC
 * bridge). There is deliberately NO fake interpolation fallback - if the ML
 * backend is down the call fails with its diagnostic and writes nothing,
 * rather than silently producing crossfades that would ship as "AI frames".
 */
public final class MovieFrameInterpolation {

  /** ARGB-level interpolation seam (one frame at position alpha in (0,1)). */
  @FunctionalInterface
  public interface FrameInterpolator {
    int[] interpolate(int[] frameA, int[] frameB, int width, int height, double alpha)
        throws IOException;
  }

  /** What was written: counts plus the directory. */
  public static final class Result {
    public final int inputFrames;
    public final int outputFrames;
    public final File outDir;

    Result(int inputFrames, int outputFrames, File outDir) {
      this.inputFrames = inputFrames;
      this.outputFrames = outputFrames;
      this.outDir = outDir;
    }
  }

  private MovieFrameInterpolation() {
  }

  /**
   * Interpolates every sorted {@code *.png} in {@code inDir} into
   * {@code outDir} as {@code baseName_0000.png} ... (0-based, same naming
   * contract as EngineTimelineRecorder).
   *
   * Frame contract (tested): output count = n + (n-1)*factor, where n is the
   * number of input frames. One input frame copies through as a single output
   * (there are no pairs to interpolate). {@code factor = 0} copies the inputs
   * exactly. All inputs must share dimensions.
   *
   * Failure contract (tested): any interpolation error deletes the frames
   * written so far and rethrows - a failed run never leaves a half-sequence
   * that a later encode step would silently consume.
   */
  public static Result interpolateSequence(File inDir, int factor, File outDir, String baseName,
      FrameInterpolator interp) throws IOException {
    if (interp == null) {
      throw new IOException("no interpolator");
    }
    if (baseName == null || baseName.trim().isEmpty()) {
      throw new IOException("empty output base name");
    }
    if (factor < 0) {
      throw new IOException("negative interpolation factor " + factor);
    }
    File[] files = inDir == null ? null
        : inDir.listFiles((d, name) -> name.toLowerCase().endsWith(".png"));
    if (files == null || files.length == 0) {
      throw new IOException("no PNG frames in " + inDir);
    }
    Arrays.sort(files);
    if (!outDir.isDirectory() && !outDir.mkdirs()) {
      throw new IOException("cannot create output dir " + outDir);
    }

    List<BufferedImage> inputs = new ArrayList<>();
    int width = 0;
    int height = 0;
    for (File file : files) {
      BufferedImage img = ImageIO.read(file);
      if (img == null) {
        throw new IOException("unreadable frame " + file.getName());
      }
      if (inputs.isEmpty()) {
        width = img.getWidth();
        height = img.getHeight();
      } else if (img.getWidth() != width || img.getHeight() != height) {
        throw new IOException("frame " + file.getName() + " is " + img.getWidth() + "x"
            + img.getHeight() + ", expected " + width + "x" + height);
      }
      inputs.add(img);
    }

    List<File> written = new ArrayList<>();
    try {
      int outIdx = 0;
      for (int k = 0; k < inputs.size(); k++) {
        if (k > 0) {
          int[] a = inputs.get(k - 1).getRGB(0, 0, width, height, null, 0, width);
          int[] b = inputs.get(k).getRGB(0, 0, width, height, null, 0, width);
          for (int j = 1; j <= factor; j++) {
            double alpha = (double) j / (factor + 1);
            int[] mid = interp.interpolate(a, b, width, height, alpha);
            written.add(writePng(mid, width, height, outDir, baseName, outIdx++));
          }
        }
        int[] frame = inputs.get(k).getRGB(0, 0, width, height, null, 0, width);
        written.add(writePng(frame, width, height, outDir, baseName, outIdx++));
      }
    } catch (IOException ex) {
      deleteQuietly(written);
      throw ex;
    } catch (RuntimeException ex) {
      deleteQuietly(written);
      throw new IOException("interpolation failed: " + ex, ex);
    }
    return new Result(inputs.size(), written.size(), outDir);
  }

  private static File writePng(int[] argb, int width, int height, File outDir, String baseName,
      int index) throws IOException {
    BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    img.setRGB(0, 0, width, height, argb, 0, width);
    File file = new File(outDir, baseName + "_" + String.format("%04d", index) + ".png");
    if (!ImageIO.write(img, "png", file)) {
      throw new IOException("no PNG writer available");
    }
    return file;
  }

  private static void deleteQuietly(List<File> files) {
    for (File file : files) {
      if (!file.delete()) {
        file.deleteOnExit();
      }
    }
  }
}
