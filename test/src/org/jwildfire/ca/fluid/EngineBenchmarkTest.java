package org.jwildfire.ca.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Timing benchmarks for the heavy fluid engines at production sizes -
 * the LBM/SPH half of the IDEAS.md benchmark-harness entry (the Particle
 * Life half landed in v1.0.76 with ParticleLifeSpatialHashTest).
 *
 * Same harness style as the Particle Life benchmark: measurements are
 * PRINTED (captured in the test XML), assertions cover correctness only -
 * no wall-clock thresholds, so the suite stays green on slow CI boxes while
 * still surfacing the numbers for the IDEAS.md annotation.
 */
public class EngineBenchmarkTest {

  @Test
  public void benchmarkSph800Particles() {
    SphFluidEngine engine = new SphFluidEngine();
    engine.init(256, 256, 800, 0.5f);
    int steps = 60;
    long t0 = System.nanoTime();
    for (int i = 0; i < steps; i++) {
      engine.step();
    }
    long nanos = System.nanoTime() - t0;
    System.out.println("[bench] SPH 800 particles, 256x256, " + steps + " steps: total="
        + (nanos / 1_000_000) + "ms per-step=" + String.format("%.2f", nanos / 1e6 / steps) + "ms");

    assertEquals(800, engine.getParticles().size(), "particle count stable");
    for (int i = 0; i < engine.getParticles().size(); i += 97) {
      assertEquals(true, Float.isFinite(engine.getParticles().get(i).x), "x finite");
      assertEquals(true, Float.isFinite(engine.getParticles().get(i).y), "y finite");
    }
  }

  @Test
  public void benchmarkLbm2D128Grid() {
    LatticeBoltzmannEngine engine = new LatticeBoltzmannEngine();
    engine.init(128, 128);
    int steps = 200;
    long t0 = System.nanoTime();
    for (int i = 0; i < steps; i++) {
      engine.step();
    }
    long nanos = System.nanoTime() - t0;
    System.out.println("[bench] LBM2D 128x128, " + steps + " steps: total="
        + (nanos / 1_000_000) + "ms per-step=" + String.format("%.3f", nanos / 1e6 / steps) + "ms");

    float[] density = engine.getDensity();
    assertEquals(128 * 128, density.length);
    double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
    for (float d : density) {
      assertTrue(Float.isFinite(d), "density finite");
      min = Math.min(min, d);
      max = Math.max(max, d);
    }
    assertTrue(max - min > 1e-4, "flow developed: density varies around the obstacle");
  }

  @Test
  public void benchmarkLbm3D32Cubed() {
    LatticeBoltzmann3DEngine engine = new LatticeBoltzmann3DEngine();
    engine.init(32, 32, 32);
    engine.setTau(1.0f);
    engine.setForce(0.008f);
    int steps = 60;
    long t0 = System.nanoTime();
    for (int i = 0; i < steps; i++) {
      engine.step();
    }
    long nanos = System.nanoTime() - t0;
    System.out.println("[bench] LBM3D 32^3, " + steps + " steps: total="
        + (nanos / 1_000_000) + "ms per-step=" + String.format("%.2f", nanos / 1e6 / steps) + "ms");

    float[] density = engine.getDensity();
    assertEquals(32 * 32 * 32, density.length);
    for (float d : density) {
      assertTrue(Float.isFinite(d), "density finite");
    }
    assertEquals(32 * 32 * 32, engine.getObstacles().length, "obstacle mask sized");
  }
}
