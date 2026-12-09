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

/**
 * Pure stereo math for the OpenXR per-eye frame loop: per-eye projection from
 * OpenXR FOV angles and per-eye view translation from the interpupillary
 * distance. No LWJGL, no runtime, no headset — the whole point is that the
 * frame loop's geometry layer is testable on any machine, while the
 * GL/swapchain binding stays runtime-gated in {@link OpenXRBridge}.
 *
 * <p>Matrices are row-major {@code float[16]} with column-vector convention
 * ({@code p' = M * p}), matching the classic OpenGL layout: translation lives
 * in slots 3, 7, 11; {@code m[15] = 1}.</p>
 *
 * <p><b>Why the tan-based asymmetric frustum:</b> OpenXR reports each view's
 * frustum as four angles ({@code XrFovf}: angleLeft/Right/Up/Down) rather than
 * an aspect + vertical FOV, because real headset optics are asymmetric. The
 * projection below is the standard OpenXR-SDK construction — every conforming
 * runtime's per-eye matrices are built from exactly these formulas.</p>
 */
public final class XrStereoMath {

  private XrStereoMath() {
  }

  /**
   * OpenXR {@code XrFovf} equivalent: the four half-angles of a view frustum,
   * in radians, with the OpenXR sign convention — angleLeft and angleDown are
   * negative, angleRight and angleUp are positive (e.g. a symmetric 90&deg;
   * horizontal FOV is &plusmn;&pi;/4).
   */
  public record FovAngles(float angleLeft, float angleRight, float angleUp, float angleDown) {
    public FovAngles {
      if (!Float.isFinite(angleLeft) || !Float.isFinite(angleRight)
          || !Float.isFinite(angleUp) || !Float.isFinite(angleDown)) {
        throw new IllegalArgumentException("FOV angles must be finite");
      }
      if (!(angleLeft < angleRight)) {
        throw new IllegalArgumentException("angleLeft must be < angleRight: " + angleLeft + " vs " + angleRight);
      }
      if (!(angleDown < angleUp)) {
        throw new IllegalArgumentException("angleDown must be < angleUp: " + angleDown + " vs " + angleUp);
      }
      if (Math.abs(angleLeft) >= Math.PI / 2 || Math.abs(angleRight) >= Math.PI / 2
          || Math.abs(angleUp) >= Math.PI / 2 || Math.abs(angleDown) >= Math.PI / 2) {
        throw new IllegalArgumentException("FOV angles must stay within (-pi/2, pi/2)");
      }
    }
  }

  /**
   * Per-eye projection matrix from OpenXR FOV angles (the asymmetric-frustum
   * construction every conforming runtime uses):
   * {@code l = tan(angleLeft)} etc., then the off-center frustum mapping onto
   * NDC with {@code z in [-1, 1]} (OpenGL depth range).
   */
  public static float[] fovProjection(FovAngles fov, float near, float far) {
    if (!(near > 0) || !(far > near) || !Float.isFinite(near) || !Float.isFinite(far)) {
      throw new IllegalArgumentException("need 0 < near < far, got near=" + near + " far=" + far);
    }
    double l = Math.tan(fov.angleLeft());
    double r = Math.tan(fov.angleRight());
    double u = Math.tan(fov.angleUp());
    double d = Math.tan(fov.angleDown());
    float[] m = new float[16];
    m[0] = (float) (2.0 / (r - l));
    m[2] = (float) ((r + l) / (r - l));
    m[5] = (float) (2.0 / (u - d));
    m[6] = (float) ((u + d) / (u - d));
    m[10] = -(far + near) / (far - near);
    m[11] = -2.0f * far * near / (far - near);
    m[14] = -1.0f;
    return m;
  }

  /**
   * Eye position in head space for a stereo pair: eye 0 (left) at
   * {@code -ipd/2} on X, eye 1 (right) at {@code +ipd/2}. Head space is
   * right-handed with the viewer looking down -Z (OpenGL convention).
   */
  public static float[] eyeOffset(int eyeIndex, float ipdMeters) {
    if (eyeIndex != 0 && eyeIndex != 1) {
      throw new IllegalArgumentException("stereo eye index must be 0 (left) or 1 (right), got " + eyeIndex);
    }
    if (!Float.isFinite(ipdMeters) || ipdMeters < 0) {
      throw new IllegalArgumentException("ipd must be finite and >= 0, got " + ipdMeters);
    }
    return new float[] { eyeIndex == 0 ? -ipdMeters / 2 : ipdMeters / 2, 0.0f, 0.0f };
  }

  /** View matrix for an eye at the given head-space position (identity rotation). */
  public static float[] viewMatrix(float[] eyePos) {
    if (eyePos == null || eyePos.length != 3
        || !Float.isFinite(eyePos[0]) || !Float.isFinite(eyePos[1]) || !Float.isFinite(eyePos[2])) {
      throw new IllegalArgumentException("eyePos must be 3 finite floats");
    }
    float[] m = identity();
    m[3] = -eyePos[0];
    m[7] = -eyePos[1];
    m[11] = -eyePos[2];
    return m;
  }

  /** Row-major 4x4 identity. */
  public static float[] identity() {
    return new float[] { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1 };
  }

  /** Row-major 4x4 multiply: {@code out = a * b} (column-vector convention). */
  public static float[] mul(float[] a, float[] b) {
    float[] out = new float[16];
    for (int row = 0; row < 4; row++) {
      for (int col = 0; col < 4; col++) {
        float sum = 0;
        for (int k = 0; k < 4; k++) {
          sum += a[row * 4 + k] * b[k * 4 + col];
        }
        out[row * 4 + col] = sum;
      }
    }
    return out;
  }

  /**
   * Project a world point through view + projection: returns
   * {@code {ndcX, ndcY, ndcZ, w}}. A point is in front of the eye iff
   * {@code w > 0}; divide by {@code w} for NDC (callers do their own clipping).
   */
  public static float[] project(float[] proj, float[] view, float[] point) {
    if (point == null || point.length != 3
        || !Float.isFinite(point[0]) || !Float.isFinite(point[1]) || !Float.isFinite(point[2])) {
      throw new IllegalArgumentException("point must be 3 finite floats");
    }
    // view * p (affine view: the w component stays 1)
    double x = view[0] * point[0] + view[1] * point[1] + view[2] * point[2] + view[3];
    double y = view[4] * point[0] + view[5] * point[1] + view[6] * point[2] + view[7];
    double z = view[8] * point[0] + view[9] * point[1] + view[10] * point[2] + view[11];
    // proj * (view * p)
    double cx = proj[0] * x + proj[1] * y + proj[2] * z + proj[3];
    double cy = proj[4] * x + proj[5] * y + proj[6] * z + proj[7];
    double cz = proj[8] * x + proj[9] * y + proj[10] * z + proj[11];
    double cw = proj[12] * x + proj[13] * y + proj[14] * z + proj[15];
    return new float[] { (float) cx, (float) cy, (float) cz, (float) cw };
  }
}
