package org.jwildfire.ca.ui;

/**
 * False-color mapping for scalar fields (the Engine Lab heatmap view).
 * Pure math, headless: normalize a float field to [0,1] and sample a color
 * ramp. NaN/Inf values clamp to the ramp floor; a constant field maps to the
 * ramp floor (single color, no division by zero).
 */
public final class FieldPalette {

  private FieldPalette() {
  }

  /** Blue - cyan - yellow - red heat ramp, 256 ARGB entries. */
  public static final int[] HEAT_RAMP = buildHeatRamp();

  private static int[] buildHeatRamp() {
    int[] ramp = new int[256];
    for (int i = 0; i < 256; i++) {
      double t = i / 255.0;
      int r, g, b;
      if (t < 0.33) {
        double u = t / 0.33;
        r = 0;
        g = (int) (255 * u);
        b = 255;
      } else if (t < 0.66) {
        double u = (t - 0.33) / 0.33;
        r = (int) (255 * u);
        g = 255;
        b = (int) (255 * (1 - u));
      } else {
        double u = (t - 0.66) / 0.34;
        r = 255;
        g = (int) (255 * (1 - u));
        b = 0;
      }
      ramp[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
    }
    return ramp;
  }

  /**
   * Maps a scalar field to ARGB pixels through the given ramp, normalized to
   * the field's own [min, max]. Contract (pinned by FieldPaletteTest):
   * - field minimum maps to ramp[0], maximum to ramp[ramp.length-1]
   * - larger values sample later (monotone) ramp positions
   * - a constant field maps entirely to ramp[0]
   * - NaN/Inf map to ramp[0] and never leak into the output
   */
  public static int[] toArgb(float[] field, int[] ramp) {
    int[] out = new int[field.length];
    float min = Float.POSITIVE_INFINITY;
    float max = Float.NEGATIVE_INFINITY;
    for (float v : field) {
      if (Float.isFinite(v)) {
        min = Math.min(min, v);
        max = Math.max(max, v);
      }
    }
    float range = max - min;
    for (int i = 0; i < field.length; i++) {
      float v = field[i];
      if (!Float.isFinite(v)) {
        out[i] = ramp[0];
        continue;
      }
      if (range <= 0.0f) {
        out[i] = ramp[0];
        continue;
      }
      double t = (v - min) / range;
      int idx = (int) Math.round(t * (ramp.length - 1));
      idx = Math.max(0, Math.min(ramp.length - 1, idx));
      out[i] = ramp[idx];
    }
    return out;
  }
}
