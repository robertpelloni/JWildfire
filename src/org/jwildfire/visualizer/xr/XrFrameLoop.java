/*
  JWildfire - an image and animation processor written in Java
  Copyright (C) 1995-2011 Andreas Maschke

  This is free software; you can redistribute it and/or modify it under the terms of the GNU Lesser
  General Public License as published by the Free Software Foundation; either version 2.1 of the
  License, or (at your option) any later version.

  This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
  even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
  Lesser General Public License for more details.

  You should have received a copy of the GNU Lesser General Public License along with this software;
  if not, write to the Free Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
  02110-1301 USA.
*/

package org.jwildfire.visualizer.xr;

import java.util.Objects;

/**
 * The OpenXR per-eye frame loop — the documented follow-up to
 * {@link OpenXRBridge}'s lifecycle prototype. This is the orchestration core:
 * one frame = wait &rarr; begin &rarr; for each eye (locate &rarr; acquire &rarr;
 * render &rarr; release) &rarr; end &rarr; submit. The two seams map 1:1 onto
 * the real runtime calls, so the eventual GL/swapchain binding
 * ({@code XR_KHR_opengl_enable}, {@code xrAcquireSwapchainImage}) plugs in
 * behind {@link FrameSession} without touching this loop:
 *
 * <ul>
 *   <li>{@code waitFrame()} = {@code xrWaitFrame}</li>
 *   <li>{@code beginFrame()} = {@code xrBeginFrame}</li>
 *   <li>{@code locateViews()} = {@code xrLocateViews} (stereo = 2 views)</li>
 *   <li>{@code acquireEye}/{@code releaseEye} = swapchain image acquire/release</li>
 *   <li>{@code endFrame()} = {@code xrEndFrame}</li>
 *   <li>{@code submitFrame()} = composition submission of the released layers</li>
 * </ul>
 *
 * <p><b>Why the try/finally shape:</b> OpenXR semantics say a begun frame MUST
 * be ended — leaking a begun frame wedges the session. So a renderer failure
 * mid-eye still releases that eye's target and ends the frame (best-effort,
 * secondary failures swallowed so the original exception survives), and a
 * failed frame is never submitted. That contract is unit-tested against a
 * scripted fake session, no headset required.</p>
 */
public final class XrFrameLoop {

  /** One eye's per-frame locate result: head-space eye position + FOV. */
  public record EyeView(int index, float eyeX, float eyeY, float eyeZ, XrStereoMath.FovAngles fov) {
    public EyeView {
      if (index < 0) {
        throw new IllegalArgumentException("eye index must be >= 0");
      }
      if (!Float.isFinite(eyeX) || !Float.isFinite(eyeY) || !Float.isFinite(eyeZ)) {
        throw new IllegalArgumentException("eye position must be finite");
      }
      Objects.requireNonNull(fov, "fov");
    }
  }

  /** Runtime seam: the OpenXR frame/compositor calls (see class doc for the mapping). */
  public interface FrameSession {
    void waitFrame();

    void beginFrame();

    /** Per-frame view locate; stereo must return at least 2 views. */
    EyeView[] locateViews();

    /** Acquire this eye's render target (a swapchain image on the real runtime). */
    Object acquireEye(int eyeIndex);

    void releaseEye(int eyeIndex, Object target);

    void endFrame();

    void submitFrame();
  }

  /** Consumer seam: renders one eye (engine frames, geometry, whatever feeds the compositor). */
  public interface EyeRenderer {
    void renderEye(EyeView view, float[] projectionMatrix, Object target);
  }

  private final FrameSession session;
  private final EyeRenderer renderer;
  private final float near;
  private final float far;

  public XrFrameLoop(FrameSession session, EyeRenderer renderer, float near, float far) {
    this.session = Objects.requireNonNull(session, "session");
    this.renderer = Objects.requireNonNull(renderer, "renderer");
    if (!(near > 0) || !(far > near) || !Float.isFinite(near) || !Float.isFinite(far)) {
      throw new IllegalArgumentException("need 0 < near < far, got near=" + near + " far=" + far);
    }
    this.near = near;
    this.far = far;
  }

  /** Render exactly one full stereo frame. See class doc for the ordering contract. */
  public void renderFrame() {
    session.waitFrame();
    session.beginFrame();
    boolean ended = false;
    try {
      XrFrameLoop.EyeView[] views = session.locateViews();
      if (views == null || views.length < 2) {
        throw new IllegalStateException("stereo frame loop needs at least 2 views, got "
            + (views == null ? "null" : views.length));
      }
      for (EyeView view : views) {
        Object target = session.acquireEye(view.index());
        try {
          float[] proj = XrStereoMath.fovProjection(view.fov(), near, far);
          renderer.renderEye(view, proj, target);
        }
        finally {
          session.releaseEye(view.index(), target);
        }
      }
      session.endFrame();
      ended = true;
      session.submitFrame();
    }
    finally {
      if (!ended) {
        // A begun frame must always be ended or the runtime session wedges.
        // Secondary failures here must not mask the original exception.
        try {
          session.endFrame();
        }
        catch (Throwable ignored) {
          // best-effort unwind; the original failure is what callers see
        }
      }
    }
  }
}
