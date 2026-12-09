package org.jwildfire.visualizer.xr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Ordering and failure contracts for the per-eye frame loop, exercised
 * against a scripted fake session — no headset, no runtime. The contracts are
 * exactly the OpenXR semantics the eventual swapchain binding depends on:
 * one begin/end/submit per frame, acquire/render/release per eye in view
 * order, and a begun frame ALWAYS ended even when the renderer blows up.
 */
public class XrFrameLoopTest {

  private static final XrStereoMath.FovAngles FOV =
      new XrStereoMath.FovAngles(-0.5f, 0.5f, 0.5f, -0.5f);

  /** Scripted session that logs every seam call. Subclassable for failure injection. */
  private static class FakeSession implements XrFrameLoop.FrameSession {
    final List<String> log = new ArrayList<>();
    XrFrameLoop.EyeView[] views = {
        new XrFrameLoop.EyeView(0, -0.032f, 0, 0, FOV),
        new XrFrameLoop.EyeView(1, 0.032f, 0, 0, FOV) };

    @Override public void waitFrame() { log.add("wait"); }
    @Override public void beginFrame() { log.add("begin"); }
    @Override public XrFrameLoop.EyeView[] locateViews() { log.add("locate"); return views; }
    @Override public Object acquireEye(int eyeIndex) { log.add("acquire" + eyeIndex); return "target" + eyeIndex; }
    @Override public void releaseEye(int eyeIndex, Object target) {
      assertEquals("target" + eyeIndex, target, "release must get the acquired target back");
      log.add("release" + eyeIndex);
    }
    @Override public void endFrame() { log.add("end"); }
    @Override public void submitFrame() { log.add("submit"); }
  }

  /** Renderer that logs per-eye calls and can be told to blow up on a given eye. */
  private static final class FakeRenderer implements XrFrameLoop.EyeRenderer {
    final List<String> log = new ArrayList<>();
    final List<float[]> projs = new ArrayList<>();
    int failOnEye = -1;

    @Override
    public void renderEye(XrFrameLoop.EyeView view, float[] projectionMatrix, Object target) {
      log.add("render" + view.index() + ":" + target);
      projs.add(projectionMatrix);
      if (view.index() == failOnEye) {
        throw new IllegalStateException("renderer exploded on eye " + view.index());
      }
    }
  }

  @Test
  public void frameOrderingContract() {
    FakeSession session = new FakeSession();
    FakeRenderer renderer = new FakeRenderer();
    new XrFrameLoop(session, renderer, 0.1f, 100.0f).renderFrame();
    // Session sees the compositor calls; render events land in the renderer's log.
    assertEquals(List.of("wait", "begin", "locate",
        "acquire0", "release0", "acquire1", "release1",
        "end", "submit"), session.log);
    assertEquals(List.of("render0:target0", "render1:target1"), renderer.log);
  }

  @Test
  public void perEyeProjectionsMatchPerEyeFov() {
    FakeSession session = new FakeSession();
    FakeRenderer renderer = new FakeRenderer();
    // Distinct per-eye FOVs: projections must be computed per view, not shared.
    session.views = new XrFrameLoop.EyeView[] {
        new XrFrameLoop.EyeView(0, -0.032f, 0, 0, FOV),
        new XrFrameLoop.EyeView(1, 0.032f, 0, 0,
            new XrStereoMath.FovAngles(-1.0f, 1.0f, 0.5f, -0.5f)) };
    new XrFrameLoop(session, renderer, 0.1f, 100.0f).renderFrame();
    assertEquals(2, renderer.projs.size());
    assertTrue(renderer.projs.get(0)[0] != renderer.projs.get(1)[0],
        "different per-eye FOVs must give different projections");
  }

  @Test
  public void rendererFailureStillEndsTheFrame() {
    FakeSession session = new FakeSession();
    FakeRenderer renderer = new FakeRenderer();
    renderer.failOnEye = 1;
    IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> new XrFrameLoop(session, renderer, 0.1f, 100.0f).renderFrame());
    assertTrue(e.getMessage().contains("eye 1"), e.getMessage());
    // The failed eye was still released, the begun frame was ended exactly
    // once, and the frame was NOT submitted.
    assertEquals(List.of("wait", "begin", "locate",
        "acquire0", "release0", "acquire1", "release1", "end"), session.log);
    assertEquals(List.of("render0:target0", "render1:target1"), renderer.log);
  }

  @Test
  public void locateFailureStillEndsTheFrame() {
    FakeSession session = new FakeSession() {
      @Override public XrFrameLoop.EyeView[] locateViews() {
        log.add("locate");
        throw new IllegalStateException("tracking lost");
      }
    };
    FakeRenderer renderer = new FakeRenderer();
    assertThrows(IllegalStateException.class,
        () -> new XrFrameLoop(session, renderer, 0.1f, 100.0f).renderFrame());
    assertEquals(List.of("wait", "begin", "locate", "end"), session.log,
        "a begun frame must end even when view locate fails");
    assertTrue(renderer.log.isEmpty(), "no eye rendered when tracking is lost");
  }

  @Test
  public void fewerThanTwoViewsIsRejected() {
    FakeSession session = new FakeSession();
    session.views = new XrFrameLoop.EyeView[] { session.views[0] };
    IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> new XrFrameLoop(session, new FakeRenderer(), 0.1f, 100.0f).renderFrame());
    assertTrue(e.getMessage().contains("2 views"), e.getMessage());
    // Rejected frames still unwind the begun frame (session stays healthy).
    assertTrue(session.log.contains("end"));
    assertTrue(!session.log.contains("submit"));
  }

  @Test
  public void constructorValidation() {
    FakeSession session = new FakeSession();
    FakeRenderer renderer = new FakeRenderer();
    assertThrows(NullPointerException.class, () -> new XrFrameLoop(null, renderer, 0.1f, 100f));
    assertThrows(NullPointerException.class, () -> new XrFrameLoop(session, null, 0.1f, 100f));
    assertThrows(IllegalArgumentException.class, () -> new XrFrameLoop(session, renderer, 0f, 100f));
    assertThrows(IllegalArgumentException.class, () -> new XrFrameLoop(session, renderer, 10f, 1f));
  }
}
