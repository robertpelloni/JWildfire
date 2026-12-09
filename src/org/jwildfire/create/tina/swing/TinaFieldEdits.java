package org.jwildfire.create.tina.swing;

import java.lang.reflect.Field;

import javax.swing.JSlider;

import org.jwildfire.create.tina.base.Flame;
import org.jwildfire.create.tina.base.Layer;
import org.jwildfire.create.tina.base.XForm;
import org.jwildfire.create.tina.palette.RGBPalette;

/**
 * The field-edit dispatch cluster extracted from TinaController (first staged
 * slice of its decomposition). Every slider/textfield edit in the flame editor
 * follows one shape: re-entrancy guard -> property write through
 * FrameControlsUtil -> (palette edits only: mark the palette "modified" and
 * refresh its swatch) -> flame image refresh. TinaController had that shape
 * written out nine times, including the palette-"modified" reflection three
 * times; this class owns it once and the controller keeps thin delegating
 * methods with their original signatures (call sites unchanged).
 *
 * <p>Behavior is deliberately identical to the original bodies, including the
 * per-kind guard asymmetries: palette paths only require a current flame (a
 * missing layer NPEs exactly where it used to), layer paths require flame and
 * layer, xform paths require flame and xform. The reset paths read the default
 * property value from a fresh model instance (new Flame() / new XForm()) —
 * that quirk is preserved because UI users rely on "reset" meaning the
 * out-of-the-box value, not the current flame's value.
 */
public final class TinaFieldEdits {

  private TinaFieldEdits() {
    // static entry points only
  }

  /**
   * Read-side of the editor state. Implemented by TinaController with
   * lambdas delegating to getCurrFlame()/getCurrLayer()/getCurrXForm();
   * kept as an interface so this class stays headless-testable. Returning
   * null from the accessors is allowed and matches the original null
   * guards; {@link #currentPalette()} intentionally NPEs on a null layer
   * just like the original {@code getCurrLayer().getPalette()} calls did.
   */
  public interface ViewState {
    Flame currentFlame();

    Layer currentLayer();

    XForm currentXForm();

    default RGBPalette currentPalette() {
      return currentLayer().getPalette();
    }
  }

  /**
   * Write-side effects. TinaController implements these by forwarding to
   * its FrameControlsUtil and its refresh methods; tests implement them as
   * recording fakes. {@link #tryEnter()} encapsulates the {@code noRefresh}
   * re-entrancy flag: it must set the flag only when it returns true, and
   * {@link #leave()} must clear it in a finally.
   */
  public interface Session {
    boolean tryEnter();

    void leave();

    void writeBySlider(Object pTarget, JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale);

    void writeByTextField(Object pTarget, JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale);

    /** Raw (uncurved) property value from a model instance — used by the reset variants. */
    double rawProperty(Object pDefaultTarget, String pProperty);

    void paletteImgChanged();

    /**
     * @param pMouseDown forwarded as-is; the non-palette variants pass false
     *        exactly as the original hard-coded false, so the shape is uniform
     *        here but the semantics stay per-kind.
     */
    void flameImageChanged(boolean pMouseDown);
  }

  /**
   * Mark a palette as user-edited. The original duplicated this reflection
   * block three times; RGBPalette keeps a private "modified" flag that the
   * editor reads (and legacy code sets reflectively because the setter is
   * not part of the public surface). Failures are non-fatal by design: the
   * edit itself already landed, so a broken flag must not abort the refresh.
   */
  public static void markPaletteModified(RGBPalette pPalette) {
    try {
      Class<?> cls = pPalette.getClass();
      Field field = cls.getDeclaredField("modified");
      field.setAccessible(true);
      field.setBoolean(pPalette, true);
    }
    catch (Throwable ex) {
      ex.printStackTrace();
    }
  }

  // ---- palette paths: guard on flame only; write palette property ----

  public static void paletteSliderChanged(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale, boolean pMouseDown) {
    if (v.currentFlame() == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      RGBPalette palette = v.currentPalette();
      s.writeBySlider(palette, pSlider, pTextField, pProperty, pSliderScale);
      markPaletteModified(palette);
      s.paletteImgChanged();
      s.flameImageChanged(pMouseDown);
    }
    finally {
      s.leave();
    }
  }

  public static void paletteTextFieldChanged(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale, boolean pMouseDown) {
    if (v.currentFlame() == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      RGBPalette palette = v.currentPalette();
      s.writeByTextField(palette, pSlider, pTextField, pProperty, pSliderScale);
      markPaletteModified(palette);
      s.paletteImgChanged();
      s.flameImageChanged(pMouseDown);
    }
    finally {
      s.leave();
    }
  }

  public static void paletteTextFieldReset(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
    if (v.currentFlame() == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      // Reset = the out-of-the-box default from a fresh model instance.
      pTextField.setValue(s.rawProperty(new Flame().getFirstLayer().getPalette(), pProperty));
      RGBPalette palette = v.currentPalette();
      s.writeByTextField(palette, pSlider, pTextField, pProperty, pSliderScale);
      markPaletteModified(palette);
      s.paletteImgChanged();
      s.flameImageChanged(false);
    }
    finally {
      s.leave();
    }
  }

  // ---- layer paths: guard on flame + layer; refresh with mouseDown=false ----

  public static void layerSliderChanged(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
    if (v.currentFlame() == null || v.currentLayer() == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      s.writeBySlider(v.currentLayer(), pSlider, pTextField, pProperty, pSliderScale);
      s.flameImageChanged(false);
    }
    finally {
      s.leave();
    }
  }

  public static void layerTextFieldChanged(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
    if (v.currentFlame() == null || v.currentLayer() == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      s.writeByTextField(v.currentLayer(), pSlider, pTextField, pProperty, pSliderScale);
      s.flameImageChanged(false);
    }
    finally {
      s.leave();
    }
  }

  public static void layerTextFieldReset(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
    if (v.currentFlame() == null || v.currentLayer() == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      pTextField.setValue(s.rawProperty(new Flame().getFirstLayer(), pProperty));
      s.writeByTextField(v.currentLayer(), pSlider, pTextField, pProperty, pSliderScale);
      s.flameImageChanged(false);
    }
    finally {
      s.leave();
    }
  }

  // ---- xform paths: guard on flame + xform; refresh with mouseDown=false ----

  public static void xFormSliderChanged(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
    XForm xForm = v.currentXForm();
    if (v.currentFlame() == null || xForm == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      s.writeBySlider(xForm, pSlider, pTextField, pProperty, pSliderScale);
      s.flameImageChanged(false);
    }
    finally {
      s.leave();
    }
  }

  public static void xFormTextFieldChanged(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
    XForm xForm = v.currentXForm();
    if (v.currentFlame() == null || xForm == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      s.writeByTextField(xForm, pSlider, pTextField, pProperty, pSliderScale);
      s.flameImageChanged(false);
    }
    finally {
      s.leave();
    }
  }

  public static void xFormTextFieldReset(Session s, ViewState v,
      JSlider pSlider, JWFNumberField pTextField, String pProperty, double pSliderScale) {
    XForm xForm = v.currentXForm();
    if (v.currentFlame() == null || xForm == null) {
      return;
    }
    if (!s.tryEnter()) {
      return;
    }
    try {
      pTextField.setValue(s.rawProperty(new XForm(), pProperty));
      s.writeByTextField(xForm, pSlider, pTextField, pProperty, pSliderScale);
      s.flameImageChanged(false);
    }
    finally {
      s.leave();
    }
  }
}
