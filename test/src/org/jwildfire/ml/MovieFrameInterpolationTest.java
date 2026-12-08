package org.jwildfire.ml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

/**
 * Contract for {@link MovieFrameInterpolation} + {@link MlFrameInterpolator}:
 * the frame-count/interleave contract (n + (n-1)*factor, alphas at
 * j/(factor+1) between consecutive inputs), pass-through cases, loud failures
 * on bad input, the no-partial-output cleanup guarantee, and the honest
 * ML-unavailable diagnostic. The ML stack itself is stubbed here - the seam
 * is ARGB-level on purpose so these contracts run on any machine.
 */
public class MovieFrameInterpolationTest {

  private static final int W = 8;
  private static final int H = 4;

  /** Paints alpha into the red channel: lets tests assert exact positions. */
  private static final MovieFrameInterpolation.FrameInterpolator ALPHA_PROBE =
      (a, b, w, h, alpha) -> {
        int[] out = new int[a.length];
        java.util.Arrays.fill(out, 0xFF000000 | (Math.round((float) (alpha * 255)) << 16));
        return out;
      };

  private static File outDir(String name) throws IOException {
    File dir = new File("build", "mfinterp-test-" + name + "-" + System.nanoTime());
    if (!dir.mkdirs()) {
      throw new IOException("cannot create " + dir);
    }
    return dir;
  }

  private static void writeSolidPng(File dir, String name, int argb, int w, int h)
      throws IOException {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    int[] px = new int[w * h];
    java.util.Arrays.fill(px, argb);
    img.setRGB(0, 0, w, h, px, 0, w);
    ImageIO.write(img, "png", new File(dir, name));
  }

  private static int[] readPng(File f) throws IOException {
    BufferedImage img = ImageIO.read(f);
    return img.getRGB(0, 0, img.getWidth(), img.getHeight(), null, 0, img.getWidth());
  }

  private static int red(int argb) {
    return (argb >> 16) & 0xFF;
  }

  private static int pngCount(File dir) {
    File[] fs = dir.listFiles((d, n) -> n.endsWith(".png"));
    return fs == null ? 0 : fs.length;
  }

  @Test
  public void interleaveContractCountsAndAlphas() throws IOException {
    File in = outDir("in");
    // Three distinct solid frames so originals are recognizable in the output.
    writeSolidPng(in, "a.png", 0xFF200000, W, H);
    writeSolidPng(in, "b.png", 0xFF400000, W, H);
    writeSolidPng(in, "c.png", 0xFF600000, W, H);
    File out = outDir("out");

    MovieFrameInterpolation.Result result = MovieFrameInterpolation.interpolateSequence(
        in, 2, out, "seq", ALPHA_PROBE);

    assertEquals(3, result.inputFrames);
    // n + (n-1)*factor = 3 + 2*2 = 7.
    assertEquals(7, result.outputFrames);
    assertEquals(7, pngCount(out));
    // Interleave: F0, I(1/3), I(2/3), F1, I(1/3), I(2/3), F2.
    int[][] frames = new int[7][];
    for (int i = 0; i < 7; i++) {
      frames[i] = readPng(new File(out, "seq_" + String.format("%04d", i) + ".png"));
    }
    assertEquals(0x20, red(frames[0][0]), "frame 0 is input A");
    assertEquals(0x40, red(frames[3][0]), "frame 3 is input B");
    assertEquals(0x60, red(frames[6][0]), "frame 6 is input C");
    assertEquals(85, red(frames[1][0]), "alpha 1/3 -> 85");
    assertEquals(170, red(frames[2][0]), "alpha 2/3 -> 170");
    assertEquals(85, red(frames[4][0]), "pair (B,C) repeats the alpha ladder");
    assertEquals(170, red(frames[5][0]));
  }

  @Test
  public void singleFramePassesThrough() throws IOException {
    File in = outDir("one-in");
    writeSolidPng(in, "only.png", 0xFF123456, W, H);
    File out = outDir("one-out");
    MovieFrameInterpolation.Result result = MovieFrameInterpolation.interpolateSequence(
        in, 5, out, "solo", ALPHA_PROBE);
    assertEquals(1, result.outputFrames);
    assertEquals(0xFF123456, readPng(new File(out, "solo_0000.png"))[0]);
  }

  @Test
  public void factorZeroCopiesExactly() throws IOException {
    File in = outDir("copy-in");
    for (int i = 0; i < 3; i++) {
      writeSolidPng(in, "f" + i + ".png", 0xFF000000 | (i * 32) << 16, W, H);
    }
    File out = outDir("copy-out");
    assertEquals(3, MovieFrameInterpolation.interpolateSequence(
        in, 0, out, "copy", ALPHA_PROBE).outputFrames);
    for (int i = 0; i < 3; i++) {
      assertEquals(i * 32, red(readPng(new File(out, "copy_" + String.format("%04d", i) + ".png"))[0]),
          "factor 0 must copy inputs in order");
    }
  }

  @Test
  public void badInputsFailLoudly() throws IOException {
    File empty = outDir("empty");
    assertThrows(IOException.class, () -> MovieFrameInterpolation.interpolateSequence(
        empty, 1, outDir("o1"), "x", ALPHA_PROBE));
    File noPng = outDir("nopng");
    Files.write(new File(noPng, "notes.txt").toPath(), "hi".getBytes());
    assertThrows(IOException.class, () -> MovieFrameInterpolation.interpolateSequence(
        noPng, 1, outDir("o2"), "x", ALPHA_PROBE));
    assertThrows(IOException.class, () -> MovieFrameInterpolation.interpolateSequence(
        empty, -1, outDir("o3"), "x", ALPHA_PROBE));
    assertThrows(IOException.class, () -> MovieFrameInterpolation.interpolateSequence(
        empty, 1, outDir("o4"), " ", ALPHA_PROBE));
    assertThrows(IOException.class, () -> MovieFrameInterpolation.interpolateSequence(
        empty, 1, outDir("o5"), "x", null));
    // Dimension mismatch across frames.
    File mixed = outDir("mixed");
    writeSolidPng(mixed, "a.png", 0xFF101010, W, H);
    writeSolidPng(mixed, "b.png", 0xFF202020, W + 2, H);
    IOException ex = assertThrows(IOException.class,
        () -> MovieFrameInterpolation.interpolateSequence(mixed, 1, outDir("o6"), "x", ALPHA_PROBE));
    assertTrue(ex.getMessage().contains("expected"), "must name the size mismatch: " + ex.getMessage());
  }

  @Test
  public void interpolationFailureLeavesNoPartialOutput() throws IOException {
    File in = outDir("fail-in");
    for (int i = 0; i < 3; i++) {
      writeSolidPng(in, "f" + i + ".png", 0xFF000000 | (i * 32) << 16, W, H);
    }
    File out = outDir("fail-out");
    int[] calls = { 0 };
    MovieFrameInterpolation.FrameInterpolator explodes = (a, b, w, h, alpha) -> {
      if (++calls[0] >= 3) {
        throw new IOException("model exploded");
      }
      return new int[a.length];
    };
    IOException ex = assertThrows(IOException.class, () -> MovieFrameInterpolation.interpolateSequence(
        in, 2, out, "boom", explodes));
    assertTrue(ex.getMessage().contains("model exploded"), "diagnostic must survive: " + ex.getMessage());
    assertEquals(0, pngCount(out), "failed runs must leave no half-sequence");
  }

  @Test
  public void mlBridgeFailureSurfacesHonestDiagnostic() {
    // No Python stack here - the stub bridge fails like a dead RPC would, and
    // the interpolator must translate that into the documented diagnostic.
    MlBridge dead = new MlBridge() {
      @Override
      public MlTensor infer(String modelId, MlTensor input, Map<String, ?> params) throws MlException {
        throw new MlException("rpc unavailable");
      }

      @Override
      public boolean isAvailable() {
        return false;
      }

      @Override
      public void close() {
      }
    };
    MlFrameInterpolator interp = new MlFrameInterpolator(dead, VideoInterpolationWrapper.MODEL_FILM);
    IOException ex = assertThrows(IOException.class, () -> interp.interpolate(
        new int[W * H], new int[W * H], W, H, 0.5));
    assertTrue(ex.getMessage().startsWith("frame interpolation unavailable: "),
        "must carry the documented prefix: " + ex.getMessage());
  }

  @Test
  public void packUnpackRoundTripsExactly() throws IOException {
    int[] argb = new int[W * H];
    for (int i = 0; i < argb.length; i++) {
      argb[i] = 0xFF000000 | (i * 7 % 256) << 16 | (i * 13 % 256) << 8 | (i * 29 % 256);
    }
    MlTensor packed = MlFrameInterpolator.packArgb(argb, W, H);
    // Channel-first wire convention: [3, H, W], R plane first.
    assertEquals(3, packed.shape().length);
    assertEquals(3, packed.shape()[0]);
    assertEquals(H, packed.shape()[1]);
    assertEquals(W, packed.shape()[2]);
    int[] round = MlFrameInterpolator.unpackArgb(packed, W, H);
    for (int i = 0; i < argb.length; i++) {
      assertEquals(0xFF000000 | (argb[i] & 0xFFFFFF), round[i], "pixel " + i + " must round-trip");
    }
    // Wrong-size tensor fails loudly.
    assertThrows(IOException.class,
        () -> MlFrameInterpolator.unpackArgb(new MlTensor(new float[4], new long[] { 4 }), W, H));
  }
}
