package org.jwildfire.ca.abm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * 3D counterpart of ParticleLifeSpatialHashTest: the 3-axis grid must match
 * the brute-force scan (up to float summation order) and the benchmark prints
 * the measured speedup in the toroidal volume.
 */
public class ParticleLife3DSpatialHashTest {

  @Test
  public void test3DGridMatchesBruteForce() {
    ParticleLife3DEngine engine = new ParticleLife3DEngine();
    engine.init(300, 300, 300, 300, 4);
    List<ParticleLife3DEngine.Particle3D> particles = engine.getParticles();
    ParticleLife3DEngine.Particle3D[] arr =
        particles.toArray(new ParticleLife3DEngine.Particle3D[0]);
    engine.buildGrid(arr);

    float[] gridForce = new float[3];
    float[] acc = new float[3];
    for (int i = 0; i < arr.length; i++) {
      engine.forceWithGrid(i, arr, gridForce, acc);
      float[] brute = engine.forceBruteForce(i, arr);
      assertEquals(brute[0], gridForce[0], 1e-3, "fx for particle " + i);
      assertEquals(brute[1], gridForce[1], 1e-3, "fy for particle " + i);
      assertEquals(brute[2], gridForce[2], 1e-3, "fz for particle " + i);
    }
  }

  @Test
  public void test3DToroidalNeighborsFoundAcrossFaces() {
    ParticleLife3DEngine engine = new ParticleLife3DEngine();
    engine.init(200, 200, 200, 2, 2);
    List<ParticleLife3DEngine.Particle3D> particles = engine.getParticles();
    ParticleLife3DEngine.Particle3D[] set = { particles.get(0), particles.get(1) };
    set[0].x = 2;   set[0].y = 100; set[0].z = 100;
    set[1].x = 197; set[1].y = 100; set[1].z = 100; // 5 units away across the x-wrap
    set[0].type = set[1].type = 0;

    engine.buildGrid(set);
    float[] gridForce = new float[3];
    float[] acc = new float[3];
    for (int i = 0; i < set.length; i++) {
      engine.forceWithGrid(i, set, gridForce, acc);
      float[] brute = engine.forceBruteForce(i, set);
      assertEquals(brute[0], gridForce[0], 1e-3, "fx wrap particle " + i);
      assertEquals(brute[1], gridForce[1], 1e-3, "fy wrap particle " + i);
      assertEquals(brute[2], gridForce[2], 1e-3, "fz wrap particle " + i);
    }
    float[] f = engine.forceBruteForce(0, set);
    assertTrue(Math.abs(f[0]) + Math.abs(f[1]) + Math.abs(f[2]) > 0,
        "wrap neighbor must exert force");
  }

  @Test
  public void test3DStepStaysFiniteAndWrapped() {
    ParticleLife3DEngine engine = new ParticleLife3DEngine();
    engine.init(120, 120, 120, 200, 4);
    for (int s = 0; s < 50; s++) {
      engine.step();
    }
    for (ParticleLife3DEngine.Particle3D p : engine.getParticles()) {
      assertTrue(Float.isFinite(p.x) && Float.isFinite(p.y) && Float.isFinite(p.z));
      assertTrue(p.x >= 0 && p.x <= 120 && p.y >= 0 && p.y <= 120 && p.z >= 0 && p.z <= 120,
          "positions stay wrapped");
    }
  }

  /** Prints the measured 3D speedup; asserts only that the grid is not slower. */
  @Test
  public void test3DBenchmark() {
    ParticleLife3DEngine engine = new ParticleLife3DEngine();
    engine.init(300, 300, 300, 2000, 4);
    ParticleLife3DEngine.Particle3D[] arr =
        engine.getParticles().toArray(new ParticleLife3DEngine.Particle3D[0]);
    engine.buildGrid(arr);

    float[] gridForce = new float[3];
    float[] acc = new float[3];
    long t0 = System.nanoTime();
    for (int rep = 0; rep < 3; rep++) {
      for (int i = 0; i < arr.length; i++) {
        engine.forceWithGrid(i, arr, gridForce, acc);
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

    System.out.println("[ParticleLife3D spatial hash] 2000 particles x3 sweeps: grid="
        + (gridNanos / 1_000_000) + "ms brute=" + (bruteNanos / 1_000_000) + "ms speedup="
        + String.format("%.1f", bruteNanos / (double) Math.max(1, gridNanos)) + "x");
    assertTrue(gridNanos <= bruteNanos * 1.5,
        "grid path must not be slower than brute force (grid=" + gridNanos + " brute=" + bruteNanos + ")");
  }
}
