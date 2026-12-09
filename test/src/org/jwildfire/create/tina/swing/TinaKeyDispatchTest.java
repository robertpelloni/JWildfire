package org.jwildfire.create.tina.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Contract tests for {@link TinaKeyDispatch} (decomposition slice 4). The
 * load-bearing properties: the modifier step ladder with its original
 * precedence (alt maps to rotate/scale, ctrl beats shift for step size), the
 * MOVE_TRIANGLE vs GRADIENT routing, the arrow-key gradient deltas including
 * the preserved up-is-(1,+1) asymmetry, and silent no-ops everywhere else.
 */
public class TinaKeyDispatchTest {

  /** Recording hooks; each action captured as an event string. */
  private static final class FakeHooks implements TinaKeyDispatch.Hooks {
    MouseDragOperation op = MouseDragOperation.MOVE_TRIANGLE;
    final List<String> events = new ArrayList<>();

    @Override
    public MouseDragOperation currentDragOperation() {
      return op;
    }

    @Override
    public void xFormRotateLeft() {
      events.add("rotateLeft");
    }

    @Override
    public void xFormRotateRight() {
      events.add("rotateRight");
    }

    @Override
    public void xFormEnlarge() {
      events.add("enlarge");
    }

    @Override
    public void xFormShrink() {
      events.add("shrink");
    }

    @Override
    public void xFormMoveLeft(double pStep) {
      events.add("moveLeft:" + pStep);
    }

    @Override
    public void xFormMoveRight(double pStep) {
      events.add("moveRight:" + pStep);
    }

    @Override
    public void xFormMoveUp(double pStep) {
      events.add("moveUp:" + pStep);
    }

    @Override
    public void xFormMoveDown(double pStep) {
      events.add("moveDown:" + pStep);
    }

    @Override
    public void gradientMarkerMove(int pAxis, int pDelta) {
      events.add("markerMove:" + pAxis + "," + pDelta);
    }

    @Override
    public void gradientMarkerSelectColor(int pIndex) {
      events.add("selectColor:" + pIndex);
    }
  }

  @Test
  public void moveStepLadderHasOriginalPrecedence() {
    assertEquals(0.1, TinaKeyDispatch.moveStep(true, true), 1e-12, "ctrl beats shift");
    assertEquals(0.1, TinaKeyDispatch.moveStep(true, false), 1e-12);
    assertEquals(10.0, TinaKeyDispatch.moveStep(false, true), 1e-12);
    assertEquals(1.0, TinaKeyDispatch.moveStep(false, false), 1e-12);
  }

  @Test
  public void arrowKeysMoveWithTheModifierLadder() {
    FakeHooks h = new FakeHooks();
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_LEFT, false, false, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_RIGHT, false, false, true);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_UP, false, true, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_DOWN, false, false, false);
    assertEquals(List.of("moveLeft:1.0", "moveRight:10.0", "moveUp:0.1", "moveDown:1.0"),
        h.events, "each arrow moves with its ladder step");
  }

  @Test
  public void altMapsToRotateAndScaleRegardlessOfOtherModifiers() {
    FakeHooks h = new FakeHooks();
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_LEFT, true, true, true);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_RIGHT, true, false, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_UP, true, false, true);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_DOWN, true, true, false);
    assertEquals(List.of("rotateLeft", "rotateRight", "enlarge", "shrink"),
        h.events, "alt wins over ctrl/shift (original precedence)");
  }

  @Test
  public void gradientModeRoutesArrowsToMarkerMovesWithPinnedDeltas() {
    FakeHooks h = new FakeHooks();
    h.op = MouseDragOperation.GRADIENT;
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_LEFT, false, false, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_RIGHT, false, false, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_UP, false, false, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_DOWN, false, false, false);
    // up is (1,+1) - the asymmetry is original and pinned so no refactor
    // "corrects" it silently.
    assertEquals(List.of("markerMove:0,-1", "markerMove:0,1", "markerMove:1,1", "markerMove:1,-1"),
        h.events);
  }

  @Test
  public void numberKeysSelectGradientColorsOnlyInGradientMode() {
    FakeHooks h = new FakeHooks();
    h.op = MouseDragOperation.GRADIENT;
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_1, false, false, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_2, false, false, false);
    assertEquals(List.of("selectColor:0", "selectColor:1"), h.events);

    h.events.clear();
    h.op = MouseDragOperation.MOVE_TRIANGLE;
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_1, false, false, false);
    TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_2, false, false, false);
    assertTrue(h.events.isEmpty(), "number keys do nothing outside GRADIENT mode");
  }

  @Test
  public void otherModesAndUnknownKeysAreSilentNoOps() {
    FakeHooks h = new FakeHooks();
    for (MouseDragOperation op : new MouseDragOperation[] {
        MouseDragOperation.VIEW, MouseDragOperation.ROTATE_TRIANGLE,
        MouseDragOperation.SCALE_TRIANGLE, MouseDragOperation.POINTS,
        MouseDragOperation.FOCUS, MouseDragOperation.NONE,
        MouseDragOperation.TRIANGLE_VIEW }) {
      h.op = op;
      TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_LEFT, false, false, false);
      TinaKeyDispatch.keyPressed(h, TinaKeyDispatch.KEY_1, false, false, false);
    }
    assertTrue(h.events.isEmpty(), "only MOVE_TRIANGLE and GRADIENT respond to keys");
    h.op = MouseDragOperation.MOVE_TRIANGLE;
    TinaKeyDispatch.keyPressed(h, 65 /* A */, false, false, false);
    TinaKeyDispatch.keyPressed(h, 27 /* ESC */, true, true, true);
    assertTrue(h.events.isEmpty(), "unknown key codes never dispatch");
  }
}
