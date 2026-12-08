package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Contract for the audio-reactive binding: silence settles to base, full
 * scale drives to (and clamps at) the extremes, band-to-param mapping is
 * independent per param, and same input sequences are deterministic.
 */
public class AudioReactiveBindingTest {

  /** Fake spectrum source with directly settable band levels. */
  private static final class FakeSource implements AudioReactiveBinding.SpectrumSource {
    final float[] levels;

    FakeSource(float... levels) {
      this.levels = levels;
    }

    @Override
    public int bands() {
      return levels.length;
    }

    @Override
    public float level(int band) {
      return levels[band];
    }
  }

  private static AudioReactiveBinding newBinding(double sensitivity) {
    // Two params resting at 50 in [0, 100], one per band.
    return new AudioReactiveBinding(
        new int[] { 50, 50 }, new int[] { 0, 0 }, new int[] { 100, 100 },
        2, new double[] { sensitivity, sensitivity }, 1.0);
  }

  @Test
  public void testSilenceSettlesToBase() {
    AudioReactiveBinding binding = newBinding(1.0);
    binding.update(new FakeSource(1.0f, 1.0f)); // drive up first
    int[] quiet = null;
    FakeSource silence = new FakeSource(0.0f, 0.0f);
    for (int i = 0; i < 5; i++) {
      quiet = binding.update(silence);
    }
    assertArrayEquals(new int[] { 50, 50 }, quiet, "silence decays back to base");
  }

  @Test
  public void testFullScaleReachesRangeClamp() {
    AudioReactiveBinding binding = newBinding(1.0);
    int[] values = binding.update(new FakeSource(1.0f, 1.0f));
    assertEquals(100, values[0], "full-scale band + sensitivity 1 reaches max");
    assertEquals(100, values[1]);

    AudioReactiveBinding soft = newBinding(0.25);
    int[] softValues = soft.update(new FakeSource(1.0f, 1.0f));
    assertEquals(75, softValues[0], "sensitivity 0.25 moves a quarter of the range");
  }

  @Test
  public void testOversensitivityClampsAtMax() {
    AudioReactiveBinding binding = new AudioReactiveBinding(
        new int[] { 90 }, new int[] { 0 }, new int[] { 100 }, 1,
        new double[] { 5.0 }, 1.0);
    int[] values = binding.update(new FakeSource(1.0f));
    assertEquals(100, values[0], "overshoot clamps at max, never escapes");
  }

  @Test
  public void testBandsMapToIndependentParams() {
    AudioReactiveBinding binding = newBinding(1.0);
    int[] values = binding.update(new FakeSource(1.0f, 0.0f));
    assertEquals(100, values[0], "band 0 drives param 0");
    assertEquals(50, values[1], "band 1 silent: param 1 stays at base");
  }

  @Test
  public void testSameSequenceIsDeterministic() {
    float[][] sequence = { { 0.2f, 0.9f }, { 0.7f, 0.1f }, { 0.5f, 0.5f }, { 0.0f, 0.0f } };
    int[][] runs = new int[2][];
    for (int run = 0; run < 2; run++) {
      AudioReactiveBinding binding = new AudioReactiveBinding(
          new int[] { 50, 50 }, new int[] { 0, 0 }, new int[] { 100, 100 },
          2, new double[] { 0.5, 0.8 }, 0.4);
      int[] last = null;
      for (float[] frame : sequence) {
        last = binding.update(new FakeSource(frame));
      }
      runs[run] = last;
    }
    assertArrayEquals(runs[0], runs[1], "same input sequence -> same outputs");
  }

  @Test
  public void testNaNLevelsAreTreatedAsSilence() {
    AudioReactiveBinding binding = newBinding(1.0);
    int[] values = binding.update(new FakeSource(Float.NaN, Float.POSITIVE_INFINITY));
    assertEquals(50, values[0], "NaN band level is silence");
    assertEquals(50, values[1], "Inf band level is silence");
  }

  @Test
  public void testMismatchedLengthsAreRejected() {
    assertThrows(IllegalArgumentException.class, () -> new AudioReactiveBinding(
        new int[] { 1 }, new int[] { 0, 0 }, new int[] { 2 }, 1,
        new double[] { 0.5 }, 0.5));
    assertTrue(true); // fail-by-exception, not by value
  }
}
