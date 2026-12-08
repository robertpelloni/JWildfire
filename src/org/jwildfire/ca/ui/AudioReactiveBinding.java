package org.jwildfire.ca.ui;

/**
 * Audio-reactive parameter binding for the Engine Lab: maps live FFT band
 * levels (0..1) to engine parameter values with per-param base offset,
 * sensitivity, exponential smoothing, and clamping into each row's legal
 * range. Headless and deterministic - the panel feeds it a live
 * {@link SpectrumSource}, tests feed synthetic spectra.
 */
public final class AudioReactiveBinding {

  /** Normalized spectrum bands in 0..1. */
  public interface SpectrumSource {
    int bands();

    float level(int band);
  }

  private final int[] base;
  private final int[] min;
  private final int[] max;
  private final double[] sensitivity;
  private final double smoothing;
  private final double[] smoothed;
  private final int bandCount;

  /**
   * @param base        resting values (silence settles here), one per param
   * @param min         per-param lower clamp (row legal minimum)
   * @param max         per-param upper clamp (row legal maximum)
   * @param bandCount   how many spectrum bands the source provides
   * @param sensitivity per-param drive: fraction of the param's range moved
   *                    at full-scale band level
   * @param smoothing   EMA factor toward new levels (0..1; 1 = no smoothing)
   */
  public AudioReactiveBinding(int[] base, int[] min, int[] max, int bandCount,
      double[] sensitivity, double smoothing) {
    if (base.length != min.length || base.length != max.length || base.length != sensitivity.length) {
      throw new IllegalArgumentException("binding array lengths must match");
    }
    this.base = base.clone();
    this.min = min.clone();
    this.max = max.clone();
    this.sensitivity = sensitivity.clone();
    this.bandCount = Math.max(0, bandCount);
    this.smoothing = Math.max(0.0, Math.min(1.0, smoothing));
    this.smoothed = new double[base.length];
  }

  /**
   * Pulls the current band levels and returns the new parameter values.
   * Param i is driven by band i (params beyond the band count stay at base).
   * Values are always inside [min, max]; silence decays params back to base.
   */
  public int[] update(SpectrumSource source) {
    int[] values = new int[base.length];
    for (int i = 0; i < base.length; i++) {
      if (i < bandCount && source != null && i < source.bands()) {
        float level = source.level(i);
        if (!Float.isFinite(level)) {
          level = 0.0f;
        }
        level = Math.max(0.0f, Math.min(1.0f, level));
        smoothed[i] = smoothing * level + (1.0 - smoothing) * smoothed[i];
      } else {
        smoothed[i] = smoothing * 0.0 + (1.0 - smoothing) * smoothed[i];
      }
      long delta = Math.round(sensitivity[i] * smoothed[i] * (max[i] - min[i]));
      long value = (long) base[i] + delta;
      values[i] = (int) Math.max(min[i], Math.min(max[i], value));
    }
    return values;
  }

  /** Current smoothed band levels (for diagnostics/tests). */
  public double[] smoothedLevels() {
    return smoothed.clone();
  }
}
