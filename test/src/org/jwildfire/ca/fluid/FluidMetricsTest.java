package org.jwildfire.ca.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.jwildfire.ca.fluid.SphFluidEngine.FluidParticle;

/**
 * Contract for fluid metrics: synthetic uniform flow gives known numbers,
 * quiescent fields give zeros, and garbage input never produces NaN.
 */
public class FluidMetricsTest {

  @Test
  public void testUniformFlowGivesKnownMetrics() {
    int w = 16, h = 8;
    float[] velocity = new float[2 * w * h];
    for (int i = 0; i < w * h; i++) {
      velocity[2 * i] = 2.0f;   // ux = 2 everywhere
      velocity[2 * i + 1] = 0;  // uy = 0
    }
    FluidMetrics m = FluidMetrics.fromVelocityField(velocity, w, h);
    assertEquals(2.0, m.meanSpeed, 1e-9);
    assertEquals(2.0, m.maxSpeed, 1e-9);
    assertEquals(2.0, m.throughput, 1e-9, "mid-column mean ux");
    for (double p : m.profile) {
      assertEquals(2.0, p, 1e-9, "profile tracks the uniform field");
    }
  }

  @Test
  public void testQuiescentFieldIsZero() {
    FluidMetrics m = FluidMetrics.fromVelocityField(new float[2 * 10 * 10], 10, 10);
    assertEquals(0.0, m.meanSpeed, 1e-9);
    assertEquals(0.0, m.maxSpeed, 1e-9);
    assertEquals(0.0, m.throughput, 1e-9);
    for (double p : m.profile) {
      assertEquals(0.0, p, 1e-9);
    }
  }

  @Test
  public void testGarbageAndEmptyInputStaysFinite() {
    float[] garbage = { Float.NaN, Float.POSITIVE_INFINITY, 1, 2, Float.NaN, 3 };
    FluidMetrics m = FluidMetrics.fromVelocityField(garbage, 3, 1);
    assertTrue(Double.isFinite(m.meanSpeed) && Double.isFinite(m.maxSpeed)
        && Double.isFinite(m.throughput), "NaN velocities are skipped, not propagated");

    FluidMetrics empty = FluidMetrics.fromVelocityField(null, 0, 0);
    assertEquals(0.0, empty.meanSpeed, 1e-9);
    assertEquals(0.0, FluidMetrics.fromParticles(new ArrayList<>(), 64).meanSpeed, 1e-9);
    assertEquals(0.0, FluidMetrics.fromParticles(null, 64).meanSpeed, 1e-9);
  }

  @Test
  public void testParticleMetrics() {
    List<FluidParticle> particles = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      FluidParticle p = new FluidParticle(0, 0);
      p.vx = 1.5f;
      p.vy = -0.5f;
      p.x = i * 8;
      p.y = 0;
      particles.add(p);
    }
    FluidMetrics m = FluidMetrics.fromParticles(particles, 64);
    assertEquals(Math.hypot(1.5, 0.5), m.meanSpeed, 1e-6);
    assertEquals(1.5, m.throughput, 1e-6, "mean vx is the drift");
    assertEquals(Math.hypot(1.5, 0.5), m.maxSpeed, 1e-6);
    assertTrue(m.profile[0] > 0 && m.profile[7] > 0, "particles spread across bins");
  }
}
