package org.jwildfire.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Golden-image regression test for the flame renderer (IDEAS.md: "a
 * deterministic, seeded render harness (golden-image flame test) to catch
 * visual regressions").
 *
 * Design: a full-pixel golden is brittle across JVMs (float summation order,
 * thread scheduling). Instead the golden is a coarse perceptual signature -
 * an 8x6 grid of mean luminance plus global per-channel means - compared with
 * a per-value tolerance. Structural invariants (size, non-blank, dynamic
 * range) are asserted independently of the golden.
 *
 * To (re)generate the golden after an INTENTIONAL visual change:
 *   RENDER_GOLDEN_UPDATE=true gradlew test --tests org.jwildfire.render.RenderGoldenTest
 * (env var, because Gradle's forked test JVM never sees -D flags on the
 * Gradle command line; the system property form works in plain-JUnit runs.)
 * Review the diff of test/resources/golden/flame-signature.txt before committing.
 */
public class RenderGoldenTest {

  private static final int WIDTH = 64;
  private static final int HEIGHT = 48;
  private static final File GOLDEN = new File("test/resources/golden/flame-signature.txt");
  private static final int TOLERANCE = 6; // per-signature-value slack for float/threading jitter

  @Test
  public void testFixedFlameMatchesGoldenSignature() throws IOException {
    int[] pixels = RenderHarness.renderPixels(RenderHarness.fixedFlame(), WIDTH, HEIGHT);
    assertEquals(WIDTH * HEIGHT, pixels.length, "render size");

    // Structural invariants: the image must be a real, non-blank render.
    int minLum = 255, maxLum = 0;
    boolean[] buckets = new boolean[16];
    for (int pixel : pixels) {
      int lum = luminance(pixel);
      minLum = Math.min(minLum, lum);
      maxLum = Math.max(maxLum, lum);
      buckets[lum >> 4] = true;
    }
    assertTrue(maxLum - minLum >= 32, "dynamic range too small: " + (maxLum - minLum));
    int distinctBuckets = 0;
    for (boolean b : buckets) {
      if (b) {
        distinctBuckets++;
      }
    }
    // Not-blank smoke bar (richness regressions are the golden signature's job):
    // a real render spreads across at least a quarter of the luminance buckets.
    assertTrue(distinctBuckets >= 4, "image nearly blank: " + distinctBuckets + " luminance buckets");

    int[] signature = computeSignature(pixels);

    boolean update = Boolean.getBoolean("render.golden.update")
        || "true".equalsIgnoreCase(System.getenv("RENDER_GOLDEN_UPDATE"));
    if (update) {
      writeGolden(signature);
      System.out.println("[render-golden] regenerated " + GOLDEN);
      return;
    }
    if (!GOLDEN.isFile()) {
      fail("Golden file missing: " + GOLDEN + ". Run with -Drender.golden.update=true to create it.");
    }
    int[] golden = readGolden();
    assertEquals(golden.length, signature.length, "golden signature size");
    for (int i = 0; i < signature.length; i++) {
      int diff = Math.abs(signature[i] - golden[i]);
      if (diff > TOLERANCE) {
        fail("signature[" + i + "] drifted: rendered=" + signature[i]
            + " golden=" + golden[i] + " (tolerance " + TOLERANCE + "). If the visual "
            + "change is intentional, regenerate with -Drender.golden.update=true.");
      }
    }
  }

  /** 48-cell luminance grid (8 cols x 6 rows) + 3 global channel means. */
  private static int[] computeSignature(int[] pixels) {
    int[] signature = new int[48 + 3];
    long[] lumSum = new long[48];
    long[] lumCount = new long[48];
    long rSum = 0, gSum = 0, bSum = 0;
    for (int y = 0; y < HEIGHT; y++) {
      for (int x = 0; x < WIDTH; x++) {
        int pixel = pixels[y * WIDTH + x];
        int cell = (y * 6 / HEIGHT) * 8 + (x * 8 / WIDTH);
        lumSum[cell] += luminance(pixel);
        lumCount[cell]++;
        rSum += (pixel >> 16) & 0xFF;
        gSum += (pixel >> 8) & 0xFF;
        bSum += pixel & 0xFF;
      }
    }
    for (int i = 0; i < 48; i++) {
      signature[i] = (int) (lumSum[i] / Math.max(1, lumCount[i]));
    }
    long n = (long) WIDTH * HEIGHT;
    signature[48] = (int) (rSum / n);
    signature[49] = (int) (gSum / n);
    signature[50] = (int) (bSum / n);
    return signature;
  }

  private static int luminance(int argb) {
    int r = (argb >> 16) & 0xFF;
    int g = (argb >> 8) & 0xFF;
    int b = argb & 0xFF;
    return (r + g + b) / 3;
  }

  private static void writeGolden(int[] signature) throws IOException {
    GOLDEN.getParentFile().mkdirs();
    StringBuilder sb = new StringBuilder(
        "# Render golden signature - see RenderGoldenTest. Regenerate with -Drender.golden.update=true\n");
    for (int v : signature) {
      sb.append(v).append('\n');
    }
    Files.write(GOLDEN.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  private static int[] readGolden() throws IOException {
    List<Integer> values = new ArrayList<>();
    for (String line : Files.readAllLines(GOLDEN.toPath(), StandardCharsets.UTF_8)) {
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        continue;
      }
      values.add(Integer.parseInt(trimmed));
    }
    int[] result = new int[values.size()];
    for (int i = 0; i < result.length; i++) {
      result[i] = values.get(i);
    }
    return result;
  }
}
