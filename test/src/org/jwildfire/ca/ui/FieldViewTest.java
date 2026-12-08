package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Contract for the FieldView adapters: the heatmap toggle flips the
 * rendering of the scalar field and both modes produce valid opaque ARGB.
 */
public class FieldViewTest {

  @Test
  public void testPhysarumToggleChangesOutput() {
    VoCEngineAdapters.PhysarumAdapter adapter = new VoCEngineAdapters.PhysarumAdapter();
    adapter.init(64, 64);
    adapter.setNumAgents(200);
    adapter.init(64, 64);
    for (int i = 0; i < 25; i++) {
      adapter.tick();
    }

    assertTrue(adapter.supportsHeatmap());
    assertFalse(adapter.isHeatmap(), "default is the plain encoding");

    int[] plain = adapter.getArgb().clone();
    adapter.setHeatmap(true);
    assertTrue(adapter.isHeatmap());
    int[] heat = adapter.getArgb().clone();
    adapter.setHeatmap(false);
    assertFalse(adapter.isHeatmap());

    assertNotEquals(plain[0], heat[0], 0, "mode flip changes at least the background color");
    assertOpaque(heat);
    assertOpaque(plain);
  }

  @Test
  public void testFluidToggleChangesOutput() {
    VoCEngineAdapters.FluidAdapter adapter = new VoCEngineAdapters.FluidAdapter();
    adapter.init(64, 64);
    for (int i = 0; i < 30; i++) {
      adapter.tick();
    }
    int[] plain = adapter.getArgb().clone();
    adapter.setHeatmap(true);
    int[] heat = adapter.getArgb().clone();
    assertNotEquals(plain.length, 0);
    assertOpaque(heat);
    // LBM plain encoding is blue-tinted (blue channel always maxed); the heat
    // ramp floor is pure blue too, so compare mid-field: with a developed flow
    // at least one pixel must differ between the two mappings.
    boolean differs = false;
    for (int i = 0; i < plain.length; i += 17) {
      if (plain[i] != heat[i]) {
        differs = true;
        break;
      }
    }
    assertTrue(differs, "heatmap mapping differs from the plain encoding");
  }

  @Test
  public void testPlainAdaptersDoNotClaimFieldView() {
    VoCEngineAdapters.VoCEngineAdapter conway = new VoCEngineAdapters.GridCAAdapter(
        new org.jwildfire.ca.ConwayLifeEngine(), VoCEngineAdapters::conwayPalette);
    assertFalse(conway instanceof FieldView, "state-palette adapters are not FieldView");
  }

  private static void assertOpaque(int[] argb) {
    for (int i = 0; i < argb.length; i += 13) {
      assertEquals(0xFF, argb[i] >>> 24, "opaque ARGB at " + i);
    }
  }
}
