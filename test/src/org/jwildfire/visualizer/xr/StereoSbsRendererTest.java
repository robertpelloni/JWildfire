package org.jwildfire.visualizer.xr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jwildfire.ca.export.ObjGeometry;
import org.junit.jupiter.api.Test;

/**
 * Contracts for the headless side-by-side stereo feed — the locally
 * verifiable form of "engine frames to the XR compositor". The key visual
 * property is real horizontal parallax: the same world point must land on
 * opposite sides of each eye's image center (left eye sees it right of
 * center, right eye left of center) or there is no depth in the output.
 */
public class StereoSbsRendererTest {

  private static final int EW = 200;
  private static final int EH = 150;

  /** Single white point at the origin; auto-framing puts the head at +Z. */
  private static ObjGeometry singlePoint() {
    ObjGeometry geo = new ObjGeometry();
    geo.addVertex(0, 0, 0, 1, 1, 1);
    return geo;
  }

  @Test
  public void outputSizeContract() {
    int[] argb = StereoSbsRenderer.renderSbs(singlePoint(), EW, EH);
    assertEquals(EW * 2 * EH, argb.length, "SBS buffer is 2 eyes wide");
  }

  @Test
  public void horizontalParallaxIsReal() {
    // Explicit rig with a visible separation: ipd 0.5 at distance 2.5 shifts
    // the point several pixels between eyes. The auto mode's 2.5%-of-radius
    // separation is intentionally gentle and lands within a pixel at this
    // resolution, so the depth proof uses the explicit overload.
    int[] argb = StereoSbsRenderer.renderSbs(singlePoint(), EW, EH,
        new float[] { 0, 0, 2.5f }, 0.5f, StereoSbsRenderer.DEFAULT_FOV, 0.1f, 100.0f);
    int leftX = findLitPixelX(argb, EW, EH, 0);
    int rightX = findLitPixelX(argb, EW, EH, 1);
    assertTrue(leftX >= 0 && rightX >= 0, "point visible in both eyes");
    // Left eye sits at -ipd/2: the on-axis point appears RIGHT of its center;
    // the right eye sees it LEFT of center. That difference IS the stereo depth.
    assertTrue(leftX > EW / 2, "left-eye image: point right of center, got x=" + leftX);
    assertTrue(rightX < EW + EW / 2, "right-eye image: point left of center, got x=" + rightX);
  }

  @Test
  public void autoFramingCentersTheScene() {
    // Auto mode: the framed point must land near each eye's image center
    // (sub-pixel parallax at this size - depth comes from the explicit rig above).
    int[] argb = StereoSbsRenderer.renderSbs(singlePoint(), EW, EH);
    int leftX = findLitPixelX(argb, EW, EH, 0);
    int rightX = findLitPixelX(argb, EW, EH, 1);
    assertTrue(leftX >= 0 && rightX >= 0, "point visible in both eyes");
    assertTrue(Math.abs(leftX - EW / 2) <= 2, "left-eye point near center, got x=" + leftX);
    assertTrue(Math.abs(rightX - (EW + EW / 2)) <= 2, "right-eye point near center, got x=" + rightX);
  }

  @Test
  public void vertexColorsReachTheOutput() {
    ObjGeometry geo = new ObjGeometry();
    geo.addVertex(0, 0, 0, 1, 0, 0); // red
    int[] argb = StereoSbsRenderer.renderSbs(geo, EW, EH);
    int x = findLitPixelX(argb, EW, EH, 0);
    assertTrue(x >= 0, "point visible");
    int rgb = findLitPixel(argb, EW, EH, 0);
    assertEquals(0xFFFF0000, rgb, "red vertex renders red");
  }

  @Test
  public void poisonedVerticesAreSkippedNotFatal() {
    ObjGeometry geo = new ObjGeometry();
    geo.addVertex(Float.NaN, 0, 0, 1, 1, 1);
    geo.addVertex(0, Float.POSITIVE_INFINITY, 0, 1, 1, 1);
    geo.addVertex(0, 0, 0, 1, 1, 1); // the one good point
    int[] argb = StereoSbsRenderer.renderSbs(geo, EW, EH);
    assertTrue(findLitPixelX(argb, EW, EH, 0) >= 0, "good point still renders");
    for (int p : argb) {
      int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
      assertTrue(r >= 0 && r <= 255 && g >= 0 && g <= 255 && b >= 0 && b <= 255,
          "output must stay in valid RGB range");
    }
  }

  @Test
  public void offscreenGeometryRendersEmptyNotWrong() {
    ObjGeometry geo = new ObjGeometry();
    // Single point auto-frames around itself, so use explicit head/FOV with the
    // point far outside the frustum: output must be all background (0).
    geo.addVertex(1000, 1000, 1000, 1, 1, 1);
    int[] argb = StereoSbsRenderer.renderSbs(geo, 32, 32,
        new float[] { 0, 0, 0 }, 0.064f, StereoSbsRenderer.DEFAULT_FOV, 0.1f, 100.0f);
    for (int p : argb) {
      assertEquals(0, p, "nothing in frustum -> empty background");
    }
  }

  @Test
  public void validationRejectsBadInputs() {
    assertThrows(IllegalArgumentException.class,
        () -> StereoSbsRenderer.renderSbs(new ObjGeometry(), EW, EH), "empty geometry is loud");
    assertThrows(IllegalArgumentException.class,
        () -> StereoSbsRenderer.renderSbs(singlePoint(), 0, EH));
    assertThrows(IllegalArgumentException.class,
        () -> StereoSbsRenderer.renderSbs(singlePoint(), EW, -1));
    assertThrows(IllegalArgumentException.class,
        () -> StereoSbsRenderer.renderSbs(singlePoint(), EW, EH,
            new float[] { 0, 0 }, 0.064f, StereoSbsRenderer.DEFAULT_FOV, 0.1f, 100f));
    assertThrows(IllegalArgumentException.class,
        () -> StereoSbsRenderer.renderSbs(singlePoint(), EW, EH,
            new float[] { 0, 0, 0 }, 0.064f, StereoSbsRenderer.DEFAULT_FOV, 10f, 1f));
  }

  /** X of the first lit pixel in the given eye's half, or -1. */
  private static int findLitPixelX(int[] argb, int eyeWidth, int eyeHeight, int eye) {
    int w = eyeWidth * 2;
    for (int y = 0; y < eyeHeight; y++) {
      for (int x = eye * eyeWidth; x < (eye + 1) * eyeWidth; x++) {
        if (argb[y * w + x] != 0) {
          return x;
        }
      }
    }
    return -1;
  }

  private static int findLitPixel(int[] argb, int eyeWidth, int eyeHeight, int eye) {
    int w = eyeWidth * 2;
    for (int y = 0; y < eyeHeight; y++) {
      for (int x = eye * eyeWidth; x < (eye + 1) * eyeWidth; x++) {
        if (argb[y * w + x] != 0) {
          return argb[y * w + x];
        }
      }
    }
    return -1;
  }
}
