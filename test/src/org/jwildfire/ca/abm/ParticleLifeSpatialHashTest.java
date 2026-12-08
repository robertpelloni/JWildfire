package org.jwildfire.ca.abm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Correctness + performance evidence for the Particle Life spatial hash:
 * the grid-accelerated neighbor query must produce the same forces as the
 * original O(n^2) scan (up to float summation order), and the benchmark
 * prints the measured speedup at production-ish counts.
 */
public class ParticleLifeSpatialHashTest {

  @Test
  public void testGridMatchesBruteForce() {
    ParticleLifeEngine engine = new ParticleLifeEngine();
    engine.init(800, 600, 400, 4);
    List<ParticleLifeEngine.Particle> particles = engine.getParticles();
    ParticleLifeEngine.Particle[] arr = particles.toArray(new ParticleLifeEngine.Particle[0]);
    engine.buildGrid(arr);

    float[] gridForce = new float[2];
    for (int i = 0; i < arr.length; i++) {
      engine.forceWithGrid(i, arr, gridForce);
      float[] brute = engine.forceBruteForce(i, arr);
      assertEquals(brute[0], gridForce[0], 1e-3, "fx for particle " + i);
      assertEquals(brute[1], gridForce[1], 1e-3, "fy for particle " + i);
    }
  }

  @Test
  public void testToroidalNeighborsFoundAcrossEdges() {
    ParticleLifeEngine engine = new ParticleLifeEngine();
    engine.init(200, 200, 4, 2);
    List<ParticleLifeEngine.Particle> particles = engine.getParticles();
    // Park particles just inside opposite edges: each pair is neighbors
    // ONLY across the wrap, so a non-wrapping grid would find nothing.
    ParticleLifeEngine.Particle[] set = {
        particles.get(0), particles.get(1), particles.get(2), particles.get(3) };
    set[0].x = 2; set[0].y = 100;
    set[1].x = 197; set[1].y = 100;   // 5px away across the x-wrap
    set[2].x = 100; set[2].y = 2;
    set[3].x = 100; set[3].y = 197;   // 5px away across the y-wrap
    set[0].type = set[1].type = set[2].type = set[3].type = 0;

    engine.buildGrid(set);
    float[] gridForce = new float[2];
    for (int i = 0; i < set.length; i++) {
      engine.forceWithGrid(i, set, gridForce);
      float[] brute = engine.forceBruteForce(i, set);
      assertEquals(brute[0], gridForce[0], 1e-3, "fx wrap particle " + i);
      assertEquals(brute[1], gridForce[1], 1e-3, "fy wrap particle " + i);
    }
    // Sanity: the wrap neighbors really do interact (brute found forces).
    float[] f = engine.forceBruteForce(0, set);
    assertTrue(Math.abs(f[0]) + Math.abs(f[1]) > 0, "wrap neighbor must exert force");
  }

  @Test
  public void testStepRunsAndStaysFinite() {
    ParticleLifeEngine engine = new ParticleLifeEngine();
    engine.init(800, 600, 300, 4);
    for (int s = 0; s < 50; s++) {
      engine.step();
    }
    for (ParticleLifeEngine.Particle p : engine.getParticles()) {
      assertTrue(Float.isFinite(p.x) && Float.isFinite(p.y), "positions stay finite");
      assertTrue(p.x >= 0 && p.x <= 800 && p.y >= 0 && p.y <= 600, "positions stay wrapped");
    }
  }

  /**
   * Benchmark: brute force vs spatial hash at the preview counts the engine
   * is wired for. Prints measured timings; asserts only that the grid path
   * is not slower (no wall-clock thresholds — those flake on loaded CI).
   */
  @Test
  public void testBenchmark() {
    ParticleLifeEngine engine = new ParticleLifeEngine();
    engine.init(800, 600, 3000, 4);
    ParticleLifeEngine.Particle[] arr =
        engine.getParticles().toArray(new ParticleLifeEngine.Particle[0]);
    engine.buildGrid(arr);

    float[] gridForce = new float[2];
    long t0 = System.nanoTime();
    for (int rep = 0; rep < 3; rep++) {
      for (int i = 0; i < arr.length; i++) {
        engine.forceWithGrid(i, arr, gridForce);
      }
    }
    long gridNanos = System.nanoTime() - t0;

    t0 = System.nanoTime();
    for (int rep = 0; rep < 3; rep++) {
      for (int i = 0; i < arr.length; i++) {
        engine.forceBruteForce(i, arr);
      }
    }
    long bruteNanos = System.nanoTime() - t0;

    System.out.println("[ParticleLife spatial hash] 3000 particles x3 sweeps: grid="
        + (gridNanos / 1_000_000) + "ms brute=" + (bruteNanos / 1_000_000) + "ms speedup="
        + String.format("%.1f", bruteNanos / (double) Math.max(1, gridNanos)) + "x");
    assertTrue(gridNanos <= bruteNanos * 1.5,
        "grid path must not be slower than brute force (grid=" + gridNanos + " brute=" + bruteNanos + ")");
  }

  @Test
  public void testGridMatchesBruteAfterMotion() {
    // The grid is rebuilt every step; re-verify equivalence after the
    // particles have moved (covers dynamic rebuilds, not just the initial
    // placement).
    ParticleLifeEngine engine = new ParticleLifeEngine();
    engine.init(400, 300, 120, 3);
    for (int s = 0; s < 20; s++) {
      engine.step();
    }
    ParticleLifeEngine.Particle[] arr =
        engine.getParticles().toArray(new ParticleLifeEngine.Particle[0]);
    engine.buildGrid(arr);
    float[] gridForce = new float[2];
    for (int i = 0; i < arr.length; i++) {
      engine.forceWithGrid(i, arr, gridForce);
      float[] brute = engine.forceBruteForce(i, arr);
      assertEquals(brute[0], gridForce[0], 1e-3, "fx after motion, particle " + i);
      assertEquals(brute[1], gridForce[1], 1e-3, "fy after motion, particle " + i);
    }
  }
}
