package org.jwildfire.visualizer.xr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Pure-math contracts for the OpenXR stereo layer. All headless: FOV-angle
 * projection (the asymmetric-frustum construction every conforming runtime
 * uses), IPD eye placement, and point projection. No runtime needed.
 */
public class XrStereoMathTest {

  private static final float TOL = 1e-5f;
  private static final XrStereoMath.FovAngles SYM45 =
      new XrStereoMath.FovAngles((float) (-Math.PI / 4), (float) (Math.PI / 4),
          (float) (Math.PI / 4), (float) (-Math.PI / 4));

  @Test
  public void fovValidationRejectsBadAngles() {
    // left >= right, down >= up, out-of-range, non-finite
    assertThrows(IllegalArgumentException.class,
        () -> new XrStereoMath.FovAngles(0.1f, 0.1f, 0.1f, -0.1f));
    assertThrows(IllegalArgumentException.class,
        () -> new XrStereoMath.FovAngles(-0.1f, 0.1f, -0.2f, -0.1f)); // down >= up
    assertThrows(IllegalArgumentException.class,
        () -> new XrStereoMath.FovAngles(-2.0f, 0.1f, 0.1f, -0.1f));
    assertThrows(IllegalArgumentException.class,
        () -> new XrStereoMath.FovAngles(Float.NaN, 0.1f, 0.1f, -0.1f));
  }

  @Test
  public void projectionValidationRejectsBadPlanes() {
    assertThrows(IllegalArgumentException.class, () -> XrStereoMath.fovProjection(SYM45, 0, 10));
    assertThrows(IllegalArgumentException.class, () -> XrStereoMath.fovProjection(SYM45, 5, 5));
    assertThrows(IllegalArgumentException.class, () -> XrStereoMath.fovProjection(SYM45, 10, 1));
  }

  @Test
  public void symmetricFovGivesSymmetricFrustum() {
    float[] m = XrStereoMath.fovProjection(SYM45, 0.1f, 100.0f);
    // tan(+-45) = +-1 -> r-l = 2 -> m00 = 1, principal shift 0
    assertEquals(1.0f, m[0], TOL);
    assertEquals(0.0f, m[2], TOL);
    assertEquals(1.0f, m[5], TOL);
    assertEquals(0.0f, m[6], TOL);
    assertEquals(-1.0f, m[14], TOL); // perspective term
  }

  @Test
  public void asymmetricFovShiftsTheFrustum() {
    // Wider to the right than to the left: the principal point must shift.
    XrStereoMath.FovAngles fov =
        new XrStereoMath.FovAngles((float) (-Math.PI / 6), (float) (Math.PI / 3),
            (float) (Math.PI / 4), (float) (-Math.PI / 4));
    float[] m = XrStereoMath.fovProjection(fov, 0.1f, 100.0f);
    assertTrue(m[2] > 0, "wider right side shifts the frustum right, got " + m[2]);
  }

  @Test
  public void depthMappingMatchesNearAndFar() {
    float[] m = XrStereoMath.fovProjection(SYM45, 0.5f, 50.0f);
    float[] view = XrStereoMath.viewMatrix(new float[] { 0, 0, 0 });
    // Point on the near plane down the -Z axis maps to ndc z = -1; far -> +1.
    float[] nearPt = XrStereoMath.project(m, view, new float[] { 0, 0, -0.5f });
    float[] farPt = XrStereoMath.project(m, view, new float[] { 0, 0, -50.0f });
    assertEquals(-1.0f, nearPt[2] / nearPt[3], TOL);
    assertEquals(1.0f, farPt[2] / farPt[3], TOL);
  }

  @Test
  public void centeredPointProjectsToCenter() {
    float[] m = XrStereoMath.fovProjection(SYM45, 0.1f, 100.0f);
    float[] view = XrStereoMath.viewMatrix(new float[] { 0, 0, 0 });
    float[] clip = XrStereoMath.project(m, view, new float[] { 0, 0, -5.0f });
    assertTrue(clip[3] > 0, "in front of the eye");
    assertEquals(0.0f, clip[0] / clip[3], TOL);
    assertEquals(0.0f, clip[1] / clip[3], TOL);
    // Behind the eye: w must come out <= 0 so rasterizers can cull it.
    float[] behind = XrStereoMath.project(m, view, new float[] { 0, 0, 5.0f });
    assertTrue(behind[3] <= 0, "behind the eye, got w=" + behind[3]);
  }

  @Test
  public void eyeOffsetsAreSymmetricAroundTheHead() {
    float[] left = XrStereoMath.eyeOffset(0, 0.064f);
    float[] right = XrStereoMath.eyeOffset(1, 0.064f);
    assertEquals(-0.032f, left[0], TOL);
    assertEquals(0.032f, right[0], TOL);
    assertEquals(0.0f, left[1], TOL);
    assertEquals(0.0f, right[2], TOL);
    assertThrows(IllegalArgumentException.class, () -> XrStereoMath.eyeOffset(2, 0.064f));
    assertThrows(IllegalArgumentException.class, () -> XrStereoMath.eyeOffset(0, -0.01f));
  }

  @Test
  public void viewMatrixTranslatesNegatively() {
    float[] m = XrStereoMath.viewMatrix(new float[] { 1.5f, -2.0f, 3.0f });
    assertEquals(-1.5f, m[3], TOL);
    assertEquals(2.0f, m[7], TOL);
    assertEquals(-3.0f, m[11], TOL);
    // A point at the eye position maps to the origin of view space.
    float[] clip = XrStereoMath.project(XrStereoMath.fovProjection(SYM45, 0.1f, 100.0f), m,
        new float[] { 1.5f, -2.0f, 3.0f });
    assertTrue(clip[3] <= 0, "the eye position itself is not in front of the eye");
    assertThrows(IllegalArgumentException.class, () -> XrStereoMath.viewMatrix(new float[] { 0, 0 }));
    assertThrows(IllegalArgumentException.class,
        () -> XrStereoMath.viewMatrix(new float[] { 0, Float.NaN, 0 }));
  }
}
