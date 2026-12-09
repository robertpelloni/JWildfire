package org.jwildfire.create.tina.swing;

import java.util.List;

import org.jwildfire.create.tina.palette.RGBColor;
import org.jwildfire.create.tina.base.Flame;
import org.jwildfire.create.tina.base.Layer;
import org.jwildfire.create.tina.palette.RGBPalette;
import org.jwildfire.create.tina.randomgradient.RandomGradientGenerator;
import org.jwildfire.create.tina.randomgradient.RandomGradientGeneratorList;
import org.jwildfire.create.tina.palette.SimilarGradientCreator;

/**
 * Flame-file and palette-generation dispatch extracted from TinaController
 * (decomposition slice 3). The three palette-generator buttons (random,
 * create-similar, grab-from-flame) and the layer-append merge all funnel into
 * the same apply-palette cascade (set palette -> set last gradient -> refresh
 * palette UI -> refresh flame image), but each caller wraps it with a
 * DIFFERENT ordering of saveUndoPoint / key-frame table rebuild / guards -
 * divergence that was invisible inside the 7,000-line controller and is now
 * pinned by tests here.
 *
 * <p>Behavior identical to the original bodies, quirks preserved:
 * <ul>
 * <li>random: rebuilds the key-frame table BEFORE saveUndoPoint; guards on
 *     flame only (a null layer NPEs where it always did);</li>
 * <li>similar: saveUndoPoint BEFORE key-frame creation; guards flame AND
 *     layer; never rebuilds the key-frame table;</li>
 * <li>grab: no guards at all (the caller checks the file); nulls the
 *     key-frame list and rebuilds the table BETWEEN setLastGradient and
 *     refreshPaletteUI.</li>
 * </ul>
 */
public final class TinaPaletteOps {

  private TinaPaletteOps() {
    // static entry points only
  }

  /** Controller-side state and refresh callbacks (implemented by TinaController). */
  public interface Hooks {
    Flame currentFlame();

    Layer currentLayer();

    List<RGBColor> paletteKeyFrames();

    void setPaletteKeyFrames(List<RGBColor> pKeyFrames);

    /** Row count source for the palette table (the random-points field). */
    int paletteRandomPointCount();

    /** Selected random-gradient generator name (the generator combo box). */
    String paletteRandomGeneratorName();

    boolean paletteFadeSelected();

    boolean paletteUniformWidthSelected();

    void saveUndoPoint();

    void setLastGradient(RGBPalette pPalette);

    void refreshPaletteUI(RGBPalette pPalette);

    void rebuildPaletteColorsTable();

    /** Short-form refresh: quick render, mouse up, downscale 1, re-render, no cache. */
    void refreshFlameImage();
  }

  /**
   * Append every layer of pSrc to pDest; returns whether any layer was added
   * (the controller uses this to choose its status message). Pure merge - no
   * undo point, no refresh: callers own those (the load handler does exactly
   * one undo init after a replace, and none after an append).
   */
  public static boolean appendLayers(Flame pDest, Flame pSrc) {
    for (Layer layer : pSrc.getLayers()) {
      pDest.getLayers().add(layer);
    }
    return pSrc.getLayers().size() > 0;
  }

  /** The shared tail of every palette change. */
  private static void applyPalette(Hooks h, RGBPalette pPalette) {
    h.currentLayer().setPalette(pPalette);
    h.setLastGradient(pPalette);
    h.refreshPaletteUI(pPalette);
    h.refreshFlameImage();
  }

  /** Random palette button: table rebuild precedes the undo point (original order). */
  public static void randomPalette(Hooks h) {
    if (h.currentFlame() == null) {
      return;
    }
    RandomGradientGenerator gradientGen = RandomGradientGeneratorList.getRandomGradientGeneratorInstance(h.paletteRandomGeneratorName());
    h.setPaletteKeyFrames(gradientGen.generateKeyFrames(h.paletteRandomPointCount()));
    h.rebuildPaletteColorsTable();
    RGBPalette palette = RandomGradientGenerator.generatePalette(h.paletteKeyFrames(), h.paletteFadeSelected(), h.paletteUniformWidthSelected());
    h.saveUndoPoint();
    applyPalette(h, palette);
  }

  /** Create-similar button: undo point first, guards flame AND layer, no table rebuild. */
  public static void similarPalette(Hooks h) {
    if (h.currentFlame() == null || h.currentLayer() == null) {
      return;
    }
    h.saveUndoPoint();
    h.setPaletteKeyFrames(new SimilarGradientCreator().createKeyFrames(h.currentLayer().getPalette().getTransformedColors()));
    RGBPalette palette = RandomGradientGenerator.generatePalette(h.paletteKeyFrames(), h.paletteFadeSelected(), h.paletteUniformWidthSelected());
    applyPalette(h, palette);
  }

  /**
   * Grab-from-flame button (the caller has already picked the flame and
   * extracted its palette): key-frame list is discarded, the undo point lands
   * before the model write, and the table rebuild sits INSIDE the cascade
   * (original order preserved exactly).
   */
  public static void grabPalette(Hooks h, RGBPalette pPalette) {
    h.setPaletteKeyFrames(null);
    h.saveUndoPoint();
    h.currentLayer().setPalette(pPalette);
    h.setLastGradient(pPalette);
    h.rebuildPaletteColorsTable();
    h.refreshPaletteUI(pPalette);
    h.refreshFlameImage();
  }
}
