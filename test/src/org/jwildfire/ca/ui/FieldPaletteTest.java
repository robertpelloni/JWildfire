package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Contract for the false-color field mapping: ramp ends, monotonicity,
 * constant-field degenerate case, and NaN/Inf containment.
 */
public class FieldPaletteTest {

  @Test
  public void testFieldExtremesMapToRampEnds() {
    float[] field = { -3.0f, 0.0f, 5.0f, 100.0f };
    int[] ramp = { 0xFF111111, 0xFF222222, 0xFF333333, 0xFF444444 };
    int[] out = FieldPalette.toArgb(field, ramp);
    assertEquals(0xFF111111, out[0], "field min -> ramp floor");
    assertEquals(0xFF444444, out[3], "field max -> ramp ceiling");
  }

  @Test
  public void testMonotonicFieldMapsMonotonically() {
    float[] field = new float[256];
    for (int i = 0; i < field.length; i++) {
      field[i] = i;
    }
    int[] out = FieldPalette.toArgb(field, FieldPalette.HEAT_RAMP);
    int prev = 0;
    for (int argb : out) {
      int idx = indexOf(FieldPalette.HEAT_RAMP, argb);
      assertTrue(idx >= prev, "larger field values sample later ramp positions");
      prev = idx;
    }
    assertEquals(FieldPalette.HEAT_RAMP[0], out[0]);
    assertEquals(FieldPalette.HEAT_RAMP[255], out[255]);
  }

  @Test
  public void testConstantFieldIsSingleColor() {
    float[] field = { 42.0f, 42.0f, 42.0f, 42.0f };
    int[] out = FieldPalette.toArgb(field, FieldPalette.HEAT_RAMP);
    for (int argb : out) {
      assertEquals(FieldPalette.HEAT_RAMP[0], argb, "constant field -> ramp floor");
    }
  }

  @Test
  public void testNanAndInfinityClampToRampFloor() {
    float[] field = { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1.0f, 2.0f };
    int[] out = FieldPalette.toArgb(field, FieldPalette.HEAT_RAMP);
    assertEquals(FieldPalette.HEAT_RAMP[0], out[0], "NaN -> ramp floor");
    assertEquals(FieldPalette.HEAT_RAMP[0], out[1], "+Inf -> ramp floor");
    assertEquals(FieldPalette.HEAT_RAMP[0], out[2], "-Inf -> ramp floor");
    // The finite values still map across the ramp (min=1 -> floor, max=2 -> ceil).
    assertEquals(FieldPalette.HEAT_RAMP[0], out[3]);
    assertEquals(FieldPalette.HEAT_RAMP[255], out[4]);
    for (int argb : out) {
      assertTrue((argb >>> 24) == 0xFF, "output is opaque ARGB");
    }
  }

  private static int indexOf(int[] ramp, int argb) {
    for (int i = 0; i < ramp.length; i++) {
      if (ramp[i] == argb) {
        return i;
      }
    }
    return -1;
  }
}
