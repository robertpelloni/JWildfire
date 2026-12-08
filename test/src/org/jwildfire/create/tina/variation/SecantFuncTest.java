package org.jwildfire.create.tina.variation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.jwildfire.create.tina.base.XYZPoint;
import org.junit.jupiter.api.Test;

/**
 * Deterministic contract test for the faithful Apophysis "secant" port
 * (APOPHYSIS_MAPPING.md disposition: ingest the original formula;
 * Secant2Func is its documented "fixed" variant and does not subsume it).
 */
public class SecantFuncTest {

  private static XYZPoint point(double x, double y) {
    XYZPoint p = new XYZPoint();
    p.x = x;
    p.y = y;
    return p;
  }

  @Test
  public void testMatchesApophysisSecantMath() {
    SecantFunc f = new SecantFunc();

    // x=1, y=0, amount=0.5: d = 0.5*1; x' += 0.5; y' += 1/cos(0.5)
    XYZPoint var = point(0, 0);
    f.transform(null, null, point(1, 0), var, 0.5);
    assertEquals(0.5, var.x, 1e-12);
    assertEquals(1.0 / Math.cos(0.5), var.y, 1e-12);

    // x=0, y=2, amount=1: d = 2.0; x' unchanged; y' += 1/cos(2) (negative!)
    var = point(0, 0);
    f.transform(null, null, point(0, 2), var, 1.0);
    assertEquals(0.0, var.x, 1e-12);
    assertEquals(1.0 / Math.cos(2.0), var.y, 1e-12);
  }

  @Test
  public void testOriginIsGuardedByEpsilon() {
    SecantFunc f = new SecantFunc();
    XYZPoint var = point(0, 0);
    f.transform(null, null, point(0, 0), var, 1.0);
    assertEquals(0.0, var.x, 1e-12);
    assertEquals(1.0, var.y, 1e-9, "1/cos(1e-300) ~ 1, no division blow-up at the origin");
  }

  @Test
  public void testAccumulatesIntoVartp() {
    SecantFunc f = new SecantFunc();
    XYZPoint var = point(3, 4);
    f.transform(null, null, point(1, 0), var, 0.5);
    assertEquals(3.5, var.x, 1e-12, "+= semantics preserved");
    assertEquals(4.0 + 1.0 / Math.cos(0.5), var.y, 1e-12);
  }

  @Test
  public void testIdentity() {
    SecantFunc f = new SecantFunc();
    assertEquals("secant", f.getName());
  }
}
