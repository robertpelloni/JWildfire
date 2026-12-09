package org.jwildfire.create.tina.swing;

/**
 * Keyboard interaction dispatch extracted from TinaController (final staged
 * slice 4 of its decomposition). The editor's arrow/number-key handling was a
 * large switch inside an anonymous KeyAdapter: one modifier ladder written
 * out four times (alt = rotate/scale, ctrl = 0.1 step, shift = 10.0 step,
 * plain = 1.0 step) plus routing by the current mouse-drag mode. That
 * dispatch logic is now a pure, headless-testable function of
 * (key code, modifiers, drag mode); the controller keeps only the
 * re-entrancy flag and the focus handling around it.
 *
 * <p>Behavior identical to the original switch, quirks preserved and pinned:
 * the arrow-key gradient deltas are (0,-1)/(0,1)/(1,1)/(1,-1) — note up is
 * (1,+1), the asymmetry is original; modifier precedence is
 * alt > ctrl > shift > plain; number keys select gradient colors 0/1 only in
 * GRADIENT mode.
 */
public final class TinaKeyDispatch {

  private TinaKeyDispatch() {
    // static dispatch only
  }

  /** Controller-side actions (implemented by TinaController). */
  public interface Hooks {
    MouseDragOperation currentDragOperation();

    void xFormRotateLeft();

    void xFormRotateRight();

    void xFormEnlarge();

    void xFormShrink();

    void xFormMoveLeft(double pStep);

    void xFormMoveRight(double pStep);

    void xFormMoveUp(double pStep);

    void xFormMoveDown(double pStep);

    /** @param pAxis 0 = horizontal marker pair, 1 = vertical (see the quirk note in the class doc). */
    void gradientMarkerMove(int pAxis, int pDelta);

    void gradientMarkerSelectColor(int pIndex);
  }

  /**
   * The modifier step ladder, shared by all four arrows. Alt is handled
   * separately (it maps to rotate/scale, not to a move), so this covers the
   * ctrl/shift/plain cases with the original precedence: ctrl beats shift.
   */
  static double moveStep(boolean pCtrl, boolean pShift) {
    if (pCtrl) {
      return 0.1;
    }
    if (pShift) {
      return 10.0;
    }
    return 1.0;
  }

  /** Java AWT key codes, named because the original used bare numbers. */
  static final int KEY_LEFT = 37;
  static final int KEY_UP = 38;
  static final int KEY_RIGHT = 39;
  static final int KEY_DOWN = 40;
  static final int KEY_1 = 49;
  static final int KEY_2 = 50;

  /**
   * Dispatch one key press. Unknown key codes and non-applicable drag modes
   * are silent no-ops, exactly as the original switch.
   */
  public static void keyPressed(Hooks h, int pKeyCode, boolean pAlt, boolean pCtrl, boolean pShift) {
    MouseDragOperation op = h.currentDragOperation();
    switch (pKeyCode) {
      case KEY_LEFT:
        if (op == MouseDragOperation.MOVE_TRIANGLE) {
          if (pAlt) {
            h.xFormRotateLeft();
          }
          else {
            h.xFormMoveLeft(moveStep(pCtrl, pShift));
          }
        }
        else if (op == MouseDragOperation.GRADIENT) {
          h.gradientMarkerMove(0, -1);
        }
        break;
      case KEY_RIGHT:
        if (op == MouseDragOperation.MOVE_TRIANGLE) {
          if (pAlt) {
            h.xFormRotateRight();
          }
          else {
            h.xFormMoveRight(moveStep(pCtrl, pShift));
          }
        }
        else if (op == MouseDragOperation.GRADIENT) {
          h.gradientMarkerMove(0, 1);
        }
        break;
      case KEY_UP:
        if (op == MouseDragOperation.MOVE_TRIANGLE) {
          if (pAlt) {
            h.xFormEnlarge();
          }
          else {
            h.xFormMoveUp(moveStep(pCtrl, pShift));
          }
        }
        else if (op == MouseDragOperation.GRADIENT) {
          h.gradientMarkerMove(1, 1);
        }
        break;
      case KEY_DOWN:
        if (op == MouseDragOperation.MOVE_TRIANGLE) {
          if (pAlt) {
            h.xFormShrink();
          }
          else {
            h.xFormMoveDown(moveStep(pCtrl, pShift));
          }
        }
        else if (op == MouseDragOperation.GRADIENT) {
          h.gradientMarkerMove(1, -1);
        }
        break;
      case KEY_1:
        if (op == MouseDragOperation.GRADIENT) {
          h.gradientMarkerSelectColor(0);
        }
        break;
      case KEY_2:
        if (op == MouseDragOperation.GRADIENT) {
          h.gradientMarkerSelectColor(1);
        }
        break;
      default: // unknown keys: nothing to do
        break;
    }
  }
}
