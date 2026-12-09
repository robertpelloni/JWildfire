package org.jwildfire.create.tina.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JSlider;

import org.jwildfire.create.tina.base.Flame;
import org.jwildfire.create.tina.base.Layer;
import org.jwildfire.create.tina.base.XForm;
import org.jwildfire.create.tina.palette.RGBPalette;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for {@link TinaFieldEdits}, the field-edit dispatch cluster
 * extracted from TinaController. The load-bearing properties: the
 * guard/write/refresh shape and its per-kind asymmetries are pinned exactly as
 * the original nine inline bodies behaved (including the quirks we deliberately
 * preserved), enter/leave is exception-safe, and the palette-"modified"
 * reflection survives as one shared helper.
 */
public class TinaFieldEditsTest {

  /** Recording write-side with a controllable re-entrancy gate. */
  private static final class FakeSession implements TinaFieldEdits.Session {
    final List<String> events = new ArrayList<>();
    boolean blocked;
    final List<Object> writeTargets = new ArrayList<>();
    Object rawDefaultTarget;
    RuntimeException writeThrows;

    @Override
    public boolean tryEnter() {
      if (blocked) {
        return false;
      }
      events.add("enter");
      return true;
    }

    @Override
    public void leave() {
      events.add("leave");
    }

    @Override
    public void writeBySlider(Object pTarget, JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
      if (writeThrows != null) {
        events.add("writeBySlider!");
        throw writeThrows;
      }
      writeTargets.add(pTarget);
      events.add("writeBySlider:" + pProperty);
    }

    @Override
    public void writeByTextField(Object pTarget, JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
      if (writeThrows != null) {
        events.add("writeByTextField!");
        throw writeThrows;
      }
      writeTargets.add(pTarget);
      events.add("writeByTextField:" + pProperty);
    }

    @Override
    public double rawProperty(Object pDefaultTarget, String pProperty) {
      rawDefaultTarget = pDefaultTarget;
      events.add("raw:" + pProperty);
      return 3.5;
    }

    @Override
    public void paletteImgChanged() {
      events.add("paletteImg");
    }

    @Override
    public void flameImageChanged(boolean pMouseDown) {
      events.add("flameImg:" + pMouseDown);
    }
  }

  private static final class FakeView implements TinaFieldEdits.ViewState {
    Flame flame;
    Layer layer;
    XForm xForm;

    @Override
    public Flame currentFlame() {
      return flame;
    }

    @Override
    public Layer currentLayer() {
      return layer;
    }

    @Override
    public XForm currentXForm() {
      return xForm;
    }
  }

  private static FakeView populated() {
    FakeView v = new FakeView();
    v.flame = new Flame();
    v.layer = v.flame.getFirstLayer();
    v.xForm = new XForm();
    return v;
  }

  /** The reflection the original body used to flip RGBPalette's private flag. */
  private static boolean paletteModified(RGBPalette p) throws Exception {
    Field f = RGBPalette.class.getDeclaredField("modified");
    f.setAccessible(true);
    return f.getBoolean(p);
  }

  @Test
  public void paletteSliderEditWritesMarksAndRefreshesInOrder() throws Exception {
    FakeView v = populated();
    FakeSession s = new FakeSession();
    RGBPalette palette = v.layer.getPalette();
    // start from "not modified" so the shared marking helper is observable
    Field f = RGBPalette.class.getDeclaredField("modified");
    f.setAccessible(true);
    f.setBoolean(palette, false);

    TinaFieldEdits.paletteSliderChanged(s, v, new JSlider(), new JWFNumberField(), "redExponent", 10.0, true);

    assertEquals(List.of("enter", "writeBySlider:redExponent", "paletteImg", "flameImg:true", "leave"),
        s.events, "guard -> write -> mark+palette refresh -> flame refresh -> release");
    assertEquals(List.of(palette), s.writeTargets, "the palette is the write target");
    assertTrue(paletteModified(palette), "edit marks the palette modified");
  }

  @Test
  public void paletteTextFieldResetReadsDefaultFromFreshFlame() throws Exception {
    FakeView v = populated();
    FakeSession s = new FakeSession();
    JWFNumberField field = new JWFNumberField();

    TinaFieldEdits.paletteTextFieldReset(s, v, new JSlider(), field, "redExponent", 10.0);

    // Reset means "out of the box value" from a FRESH model instance - pinned
    // quirk from the original body that UI users rely on.
    assertEquals(RGBPalette.class, s.rawDefaultTarget.getClass(),
        "default read target is a fresh palette, not the current one");
    assertEquals(3.5, ((Number) field.getValue()).doubleValue(), 1e-12, "field first gets the default value");
    assertEquals(List.of("enter", "raw:redExponent", "writeByTextField:redExponent", "paletteImg", "flameImg:false", "leave"),
        s.events, "setValue precedes the write, then the palette+flame refresh");
  }

  @Test
  public void layerAndXformResetsUseTheirOwnFreshDefaults() {
    FakeView v = populated();
    FakeSession s = new FakeSession();
    TinaFieldEdits.layerTextFieldReset(s, v, new JSlider(), new JWFNumberField(), "centerX", 1.0);
    assertEquals(Layer.class, s.rawDefaultTarget.getClass(), "layer reset defaults from a fresh Layer");
    s.events.clear();
    TinaFieldEdits.xFormTextFieldReset(s, v, new JSlider(), new JWFNumberField(), "weight", 1.0);
    assertEquals(XForm.class, s.rawDefaultTarget.getClass(), "xform reset defaults from a fresh XForm");
  }

  @Test
  public void blockedSessionIsANoOp() {
    FakeView v = populated();
    FakeSession s = new FakeSession();
    s.blocked = true;
    TinaFieldEdits.paletteSliderChanged(s, v, new JSlider(), new JWFNumberField(), "red", 1.0, true);
    TinaFieldEdits.layerSliderChanged(s, v, new JSlider(), new JWFNumberField(), "centerX", 1.0);
    TinaFieldEdits.xFormSliderChanged(s, v, new JSlider(), new JWFNumberField(), "weight", 1.0);
    assertTrue(s.events.isEmpty(), "a re-entrant/blocked session sees no writes or refreshes");
  }

  @Test
  public void guardsMatchTheOriginalPerKindAsymmetries() {
    // Layer paths require flame AND layer; xform paths require flame AND xform.
    FakeView v = populated();
    v.layer = null;
    v.xForm = null;
    FakeSession s = new FakeSession();
    TinaFieldEdits.layerSliderChanged(s, v, new JSlider(), new JWFNumberField(), "centerX", 1.0);
    TinaFieldEdits.xFormTextFieldChanged(s, v, new JSlider(), new JWFNumberField(), "weight", 1.0);
    assertTrue(s.events.isEmpty(), "null layer / null xform are silent no-ops");

    // Xform paths never looked at the layer: flame + xform with a null layer
    // still writes (asymmetry preserved from the original bodies).
    v.xForm = new XForm();
    TinaFieldEdits.xFormSliderChanged(s, v, new JSlider(), new JWFNumberField(), "weight", 1.0);
    assertEquals(List.of("enter", "writeBySlider:weight", "flameImg:false", "leave"), s.events,
        "xform edits do not require a layer");

    // Palette paths only guard on the flame - a null layer NPEs exactly where
    // the original getCurrLayer().getPalette() did. Pinned so no refactor
    // "fixes" it silently and changes editor behavior.
    s.events.clear();
    v.flame = new Flame();
    assertThrows(NullPointerException.class,
        () -> TinaFieldEdits.paletteSliderChanged(s, v, new JSlider(), new JWFNumberField(), "red", 1.0, true));
  }

  @Test
  public void nullFlameIsASilentNoOpEverywhere() {
    FakeView v = new FakeView(); // flame null
    FakeSession s = new FakeSession();
    TinaFieldEdits.paletteSliderChanged(s, v, new JSlider(), new JWFNumberField(), "red", 1.0, true);
    TinaFieldEdits.paletteTextFieldChanged(s, v, new JSlider(), new JWFNumberField(), "red", 1.0, true);
    TinaFieldEdits.paletteTextFieldReset(s, v, new JSlider(), new JWFNumberField(), "red", 1.0);
    TinaFieldEdits.layerSliderChanged(s, v, new JSlider(), new JWFNumberField(), "centerX", 1.0);
    TinaFieldEdits.layerTextFieldChanged(s, v, new JSlider(), new JWFNumberField(), "centerX", 1.0);
    TinaFieldEdits.layerTextFieldReset(s, v, new JSlider(), new JWFNumberField(), "centerX", 1.0);
    TinaFieldEdits.xFormSliderChanged(s, v, new JSlider(), new JWFNumberField(), "weight", 1.0);
    TinaFieldEdits.xFormTextFieldChanged(s, v, new JSlider(), new JWFNumberField(), "weight", 1.0);
    TinaFieldEdits.xFormTextFieldReset(s, v, new JSlider(), new JWFNumberField(), "weight", 1.0);
    assertTrue(s.events.isEmpty(), "all nine entries are no-ops without a flame");
  }

  @Test
  public void enterAndLeavePairEvenWhenAWriteThrows() {
    FakeView v = populated();
    FakeSession s = new FakeSession();
    s.writeThrows = new IllegalStateException("boom");
    assertThrows(IllegalStateException.class,
        () -> TinaFieldEdits.layerSliderChanged(s, v, new JSlider(), new JWFNumberField(), "centerX", 1.0));
    assertEquals(List.of("enter", "writeBySlider!", "leave"), s.events,
        "the re-entrancy flag is released in a finally even on failure");
  }

  @Test
  public void markPaletteModifiedIsTheSingleSharedHelper() throws Exception {
    RGBPalette palette = new RGBPalette();
    Field f = RGBPalette.class.getDeclaredField("modified");
    f.setAccessible(true);
    f.setBoolean(palette, false);
    TinaFieldEdits.markPaletteModified(palette);
    assertTrue(paletteModified(palette), "the shared helper flips the private flag");
  }
}
