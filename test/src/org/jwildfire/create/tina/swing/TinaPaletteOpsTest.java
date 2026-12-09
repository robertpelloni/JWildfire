package org.jwildfire.create.tina.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.jwildfire.create.tina.base.Flame;
import org.jwildfire.create.tina.base.Layer;
import org.jwildfire.create.tina.palette.RGBColor;
import org.jwildfire.create.tina.palette.RGBPalette;
import org.jwildfire.create.tina.randomgradient.RandomGradientGenerator;
import org.jwildfire.create.tina.randomgradient.RandomGradientGeneratorList;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for {@link TinaPaletteOps} (decomposition slice 3). The
 * load-bearing properties: the three palette-generator entry points each
 * preserve their ORIGINAL, mutually different cascade ordering (undo-point
 * placement, key-frame table rebuild placement, guard sets), the layer-append
 * merge is pure and reports whether anything was added, and the shared
 * apply-palette tail writes the layer, the last gradient and the refreshes in
 * order.
 */
public class TinaPaletteOpsTest {

  /** Recording hooks; every callback captured in order. */
  private static final class FakeHooks implements TinaPaletteOps.Hooks {
    Flame flame;
    Layer layer;
    List<RGBColor> keyFrames;
    boolean keyFramesSet;
    int pointCount = 4;
    boolean fade;
    boolean uniform;
    final List<String> events = new ArrayList<>();

    @Override
    public Flame currentFlame() {
      return flame;
    }

    @Override
    public Layer currentLayer() {
      return layer;
    }

    @Override
    public List<RGBColor> paletteKeyFrames() {
      return keyFrames;
    }

    @Override
    public void setPaletteKeyFrames(List<RGBColor> pKeyFrames) {
      keyFrames = pKeyFrames;
      keyFramesSet = true;
      events.add("setKeyFrames");
    }

    @Override
    public int paletteRandomPointCount() {
      return pointCount;
    }

    @Override
    public String paletteRandomGeneratorName() {
      // must be a REGISTERED generator name - a made-up one returns null
      return RandomGradientGeneratorList.DEFAULT_GENERATOR_NAME;
    }

    @Override
    public boolean paletteFadeSelected() {
      return fade;
    }

    @Override
    public boolean paletteUniformWidthSelected() {
      return uniform;
    }

    @Override
    public void saveUndoPoint() {
      events.add("saveUndoPoint");
    }

    @Override
    public void setLastGradient(RGBPalette pPalette) {
      events.add("setLastGradient");
    }

    @Override
    public void refreshPaletteUI(RGBPalette pPalette) {
      events.add("refreshPaletteUI");
    }

    @Override
    public void rebuildPaletteColorsTable() {
      events.add("rebuildPalette");
    }

    @Override
    public void refreshFlameImage() {
      events.add("refreshFlameImage");
    }
  }

  private static FakeHooks populated() {
    FakeHooks h = new FakeHooks();
    h.flame = new Flame();
    h.layer = h.flame.getFirstLayer();
    return h;
  }

  @Test
  public void appendLayersMergesAndReportsWhetherAnythingWasAdded() {
    Flame dest = new Flame();
    assertEquals(1, dest.getLayers().size(), "a fresh flame starts with one layer");
    Flame single = new Flame();
    assertTrue(TinaPaletteOps.appendLayers(dest, single), "src's own layer is appended");
    assertEquals(2, dest.getLayers().size());

    Flame two = new Flame();
    two.getLayers().clear();
    two.getLayers().add(new Layer());
    two.getLayers().add(new Layer());
    assertTrue(TinaPaletteOps.appendLayers(dest, two));
    assertEquals(4, dest.getLayers().size(), "both extra layers appended in order");
    assertEquals(2, two.getLayers().size(), "the source is untouched");

    // Empty src: nothing appended, false reported (the status-message signal).
    Flame stripped = new Flame();
    stripped.getLayers().clear();
    assertEquals(false, TinaPaletteOps.appendLayers(dest, stripped));
    assertEquals(4, dest.getLayers().size());
  }

  @Test
  public void randomPaletteRebuildsTableBeforeTheUndoPoint() {
    FakeHooks h = populated();
    TinaPaletteOps.randomPalette(h);
    assertEquals(List.of("setKeyFrames", "rebuildPalette", "saveUndoPoint",
        "setLastGradient", "refreshPaletteUI", "refreshFlameImage"),
        h.events, "random: table rebuild PRECEDES the undo point (original order)");
    assertTrue(h.keyFramesSet);
    assertEquals(4, h.keyFrames.size(), "key frame count comes from the random-points field");
  }

  @Test
  public void similarPaletteTakesTheUndoPointFirstAndNeverRebuildsTheTable() {
    FakeHooks h = populated();
    TinaPaletteOps.similarPalette(h);
    assertEquals(List.of("saveUndoPoint", "setKeyFrames",
        "setLastGradient", "refreshPaletteUI", "refreshFlameImage"),
        h.events, "similar: undo point FIRST, no table rebuild (original order)");
    assertTrue(h.keyFrames.size() > 0, "similar derives key frames from the current palette");
  }

  @Test
  public void grabPaletteDiscardsKeyFramesAndRebuildsInsideTheCascade() {
    FakeHooks h = populated();
    h.keyFrames = new ArrayList<>(List.of(new RGBColor(1, 2, 3)));
    RGBPalette full = RandomGradientGenerator.generatePalette(List.of(new RGBColor(1, 2, 3)), false, false);
    TinaPaletteOps.grabPalette(h, full);
    assertEquals(List.of("setKeyFrames", "saveUndoPoint",
        "setLastGradient", "rebuildPalette", "refreshPaletteUI", "refreshFlameImage"),
        h.events, "grab: key frames discarded, undo before the write, table rebuild INSIDE the cascade");
    assertNull(h.keyFrames);
  }

  @Test
  public void guardSetsMatchTheOriginalPerEntry() {
    FakeHooks h = populated();
    h.flame = null;
    TinaPaletteOps.randomPalette(h);
    TinaPaletteOps.similarPalette(h);
    assertTrue(h.events.isEmpty(), "no flame: random and similar are no-ops");

    // similar guards the layer too; random does not (a null layer NPEs there,
    // exactly as the original body did) - pinned so no refactor 'fixes' it.
    h.flame = new Flame();
    h.layer = null;
    TinaPaletteOps.similarPalette(h);
    assertTrue(h.events.isEmpty(), "no layer: similar is a no-op");
    boolean npe = false;
    try {
      TinaPaletteOps.randomPalette(h);
    }
    catch (NullPointerException ex) {
      npe = true;
    }
    assertTrue(npe, "randomPalette on a null layer NPEs where the original did");
    // grab is guard-free by design (the caller checks the file) - it NPEs too.
    boolean grabNpe = false;
    try {
      TinaPaletteOps.grabPalette(h, RandomGradientGenerator.generatePalette(List.of(new RGBColor(1, 2, 3)), false, false));
    }
    catch (NullPointerException ex) {
      grabNpe = true;
    }
    assertTrue(grabNpe, "grabPalette is guard-free like the original");
  }
}
