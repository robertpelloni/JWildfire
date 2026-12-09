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

import org.jwildfire.ca.export.ObjGeometry;

/**
 * Headless side-by-side (SBS) stereo render of engine geometry — the locally
 * verifiable form of "feed engine frames to the XR compositor". On a headset
 * the two eye buffers go to the swapchain via {@link XrFrameLoop}; here the
 * same per-eye projections land in one ARGB buffer (left half = left eye) that
 * any VR photo viewer or SBS player can show with real depth.
 *
 * <p>Auto-framing (the convenience overload): the head sits at the geometry's
 * bounding-box center pushed back on +Z far enough to see the whole cloud
 * (2.5x the scene radius, degenerate clouds floored at radius 1), and the
 * stereo separation is 2.5% of the scene radius. Real XR works in meters with
 * a physical IPD; the explicit overload takes those values directly.</p>
 *
 * <p>Rendering is a z-buffered point cloud (every vertex, vertex colors) — a
 * preview rasterizer, not a raster pipeline. Vertices with non-finite
 * coordinates are skipped rather than poisoning the frame.</p>
 */
public final class StereoSbsRenderer {

  private StereoSbsRenderer() {
  }

  /** Symmetric &plusmn;50&deg; FOV (typical HMD horizontal-ish coverage). */
  public static final XrStereoMath.FovAngles DEFAULT_FOV =
      new XrStereoMath.FovAngles((float) (-50.0 * Math.PI / 180), (float) (50.0 * Math.PI / 180),
          (float) (50.0 * Math.PI / 180), (float) (-50.0 * Math.PI / 180));

  /** Auto-framed SBS render with {@link #DEFAULT_FOV}. */
  public static int[] renderSbs(ObjGeometry geo, int eyeWidth, int eyeHeight) {
    checkGeometry(geo);
    checkSize(eyeWidth, eyeHeight);
    float radius = sceneRadius(geo);
    float dist = 2.5f * radius;
    float[] center = sceneCenter(geo);
    float[] headPos = new float[] { center[0], center[1], center[2] + dist };
    float separation = 0.025f * radius;
    return renderSbs(geo, eyeWidth, eyeHeight, headPos, separation, DEFAULT_FOV,
        dist * 0.01f, dist * 10.0f + radius * 10.0f);
  }

  /**
   * Explicit SBS render. Head position and stereo separation are in the
   * geometry's world units (meters on a real headset).
   *
   * @return ARGB pixels, {@code eyeWidth*2} wide &times; {@code eyeHeight} tall,
   *         left half = eye 0 (left), right half = eye 1 (right)
   */
  public static int[] renderSbs(ObjGeometry geo, int eyeWidth, int eyeHeight,
      float[] headPos, float ipd, XrStereoMath.FovAngles fov, float near, float far) {
    checkGeometry(geo);
    checkSize(eyeWidth, eyeHeight);
    if (headPos == null || headPos.length != 3) {
      throw new IllegalArgumentException("headPos must be 3 floats");
    }
    // fovProjection/near/far validate themselves (0 < near < far, finite).
    float[][] eyePos = new float[2][];
    float[][] views = new float[2][];
    float[][] projs = new float[2][];
    for (int eye = 0; eye < 2; eye++) {
      float[] off = XrStereoMath.eyeOffset(eye, ipd);
      eyePos[eye] = new float[] { headPos[0] + off[0], headPos[1] + off[1], headPos[2] + off[2] };
      views[eye] = XrStereoMath.viewMatrix(eyePos[eye]);
      projs[eye] = XrStereoMath.fovProjection(fov, near, far);
    }

    int w = eyeWidth * 2;
    int h = eyeHeight;
    int[] argb = new int[w * h];
    float[] depth = new float[w * h];
    java.util.Arrays.fill(depth, Float.POSITIVE_INFINITY);

    for (int vi = 0; vi < geo.vertices.size(); vi++) {
      float[] v = geo.vertices.get(vi);
      if (v == null || v.length < 3
          || !Float.isFinite(v[0]) || !Float.isFinite(v[1]) || !Float.isFinite(v[2])) {
        continue; // a poisoned vertex must not take the frame down
      }
      int color = vertexColor(vi < geo.colors.size() ? geo.colors.get(vi) : null);
      for (int eye = 0; eye < 2; eye++) {
        float[] clip = XrStereoMath.project(projs[eye], views[eye], new float[] { v[0], v[1], v[2] });
        float wClip = clip[3];
        if (!(wClip > 0)) {
          continue; // behind the eye or degenerate
        }
        float ndcX = clip[0] / wClip;
        float ndcY = clip[1] / wClip;
        float ndcZ = clip[2] / wClip;
        if (ndcX < -1 || ndcX > 1 || ndcY < -1 || ndcY > 1 || ndcZ < -1 || ndcZ > 1) {
          continue; // outside the frustum (per-eye FOV can clip asymmetrically)
        }
        // NDC (y up) -> pixels (y down); the eye's half of the SBS buffer.
        int px = eye * eyeWidth + Math.min(eyeWidth - 1, (int) ((ndcX * 0.5f + 0.5f) * eyeWidth));
        int py = Math.min(h - 1, (int) ((1.0f - (ndcY * 0.5f + 0.5f)) * h));
        int idx = py * w + px;
        if (ndcZ < depth[idx]) {
          depth[idx] = ndcZ;
          argb[idx] = color;
        }
      }
    }
    return argb;
  }

  /** ObjGeometry keeps colors in a parallel list; absent/corrupt entries fall back to white. */
  private static int vertexColor(float[] c) {
    float r = c != null && c.length > 0 ? c[0] : 1.0f;
    float g = c != null && c.length > 1 ? c[1] : 1.0f;
    float b = c != null && c.length > 2 ? c[2] : 1.0f;
    int ri = (int) (clamp01(r) * 255.0f + 0.5f);
    int gi = (int) (clamp01(g) * 255.0f + 0.5f);
    int bi = (int) (clamp01(b) * 255.0f + 0.5f);
    return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
  }

  private static float clamp01(float x) {
    return !Float.isFinite(x) ? 0.0f : Math.max(0.0f, Math.min(1.0f, x));
  }

  private static float[] sceneCenter(ObjGeometry geo) {
    float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
    float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
    for (float[] v : geo.vertices) {
      if (v == null || v.length < 3
          || !Float.isFinite(v[0]) || !Float.isFinite(v[1]) || !Float.isFinite(v[2])) {
        continue;
      }
      minX = Math.min(minX, v[0]); maxX = Math.max(maxX, v[0]);
      minY = Math.min(minY, v[1]); maxY = Math.max(maxY, v[1]);
      minZ = Math.min(minZ, v[2]); maxZ = Math.max(maxZ, v[2]);
    }
    return new float[] { (minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2 };
  }

  /** Half the largest bbox extent, floored at 1 so degenerate clouds still frame. */
  private static float sceneRadius(ObjGeometry geo) {
    float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
    float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
    for (float[] v : geo.vertices) {
      if (v == null || v.length < 3
          || !Float.isFinite(v[0]) || !Float.isFinite(v[1]) || !Float.isFinite(v[2])) {
        continue;
      }
      minX = Math.min(minX, v[0]); maxX = Math.max(maxX, v[0]);
      minY = Math.min(minY, v[1]); maxY = Math.max(maxY, v[1]);
      minZ = Math.min(minZ, v[2]); maxZ = Math.max(maxZ, v[2]);
    }
    float r = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ)) / 2.0f;
    return !Float.isFinite(r) || r <= 0 ? 1.0f : r;
  }

  private static void checkGeometry(ObjGeometry geo) {
    if (geo == null || geo.isEmpty() || geo.vertices.isEmpty()) {
      throw new IllegalArgumentException("geometry must contain vertices");
    }
  }

  private static void checkSize(int eyeWidth, int eyeHeight) {
    if (eyeWidth <= 0 || eyeHeight <= 0) {
      throw new IllegalArgumentException("eye size must be positive, got " + eyeWidth + "x" + eyeHeight);
    }
  }
}
