package org.jwildfire.ca.fluid;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.jwildfire.ca.fluid.SphFluidEngine.FluidParticle;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * GPU/CPU parity contracts for {@link SphGpu}: the kernels must reproduce
 * {@link SphFluidEngine}'s step() force pipeline (poly6 density + per-phase
 * EOS, spiky pressure + viscosity + cohesion, integration with wall
 * restitution) within float32 tolerance, and the GPU must be deterministic
 * run-to-run. Neighbor lists are the engine's own CSR (same order both
 * sides), so divergence beyond FMA contraction indicates a real semantic bug.
 *
 * <p>Assumption-guarded like {@code LatticeBoltzmannGpuTest}: machines without
 * working OpenCL skip cleanly with the probe diagnostic — on this repo's
 * known broken NVIDIA driver stack the crash-isolated probe is exactly what
 * turns a native crash into an honest skip.</p>
 */
public class SphGpuTest {

  private static final int N = 48;
  private static final int WIDTH = 256;
  private static final int HEIGHT = 256;
  /** Only FMA contraction + pow precision separate the paths; tolerance catches real bugs. */
  private static final float TOL = 1e-3f;

  private static void gpuReady() {
    String msg = SphGpu.availabilityMessage();
    Assumptions.assumeTrue(msg == null, msg == null ? "" : msg);
  }

  /**
   * Deterministic particle state (init() randomizes; the parity test seeds the
   * live list directly so both engines start identical).
   */
  private static void seedState(SphFluidEngine engine) {
    engine.init(WIDTH, HEIGHT, 0); // sizes the world; list is replaced below
    engine.getParticles().clear();
    for (int i = 0; i < N; i++) {
      int col = i % 8;
      int row = i / 8;
      FluidParticle p = new FluidParticle(
          60.0f + col * 17.0f,
          60.0f + row * 15.0f,
          i % 2); // alternating phases exercise the per-phase EOS + cohesion
      p.vx = (i % 5) - 2.0f;
      p.vy = (i % 7) - 3.0f;
      engine.getParticles().add(p);
    }
  }

  @Test
  public void cpuGpuParityMultiStep() {
    gpuReady();
    SphFluidEngine cpu = new SphFluidEngine();
    SphFluidEngine gpuEngine = new SphFluidEngine();
    seedState(cpu);
    seedState(gpuEngine);
    gpuEngine.setGpuAcceleration(true);
    assertEquals(true, gpuEngine.isGpuAccelerationActive(),
        "probe granted the seam - parity must actually run");

    for (int s = 0; s < 5; s++) {
      cpu.step();
      gpuEngine.step();
    }
    for (int i = 0; i < N; i++) {
      FluidParticle a = cpu.getParticles().get(i);
      FluidParticle b = gpuEngine.getParticles().get(i);
      String at = "particle " + i;
      assertEquals(a.x, b.x, TOL, at + " x");
      assertEquals(a.y, b.y, TOL, at + " y");
      assertEquals(a.vx, b.vx, TOL, at + " vx");
      assertEquals(a.vy, b.vy, TOL, at + " vy");
      assertEquals(a.density, b.density, TOL, at + " density");
      assertEquals(a.pressure, b.pressure, TOL, at + " pressure");
    }
  }

  @Test
  public void gpuIsDeterministic() {
    gpuReady();
    float[] first = runFiveSteps();
    float[] second = runFiveSteps();
    assertArrayEquals(first, second, 0.0f, "particle state must be bit-stable run to run");
  }

  private static float[] runFiveSteps() {
    SphFluidEngine engine = new SphFluidEngine();
    seedState(engine);
    engine.setGpuAcceleration(true);
    for (int s = 0; s < 5; s++) {
      engine.step();
    }
    float[] out = new float[N * 4];
    for (int i = 0; i < N; i++) {
      FluidParticle p = engine.getParticles().get(i);
      out[4 * i] = p.x;
      out[4 * i + 1] = p.y;
      out[4 * i + 2] = p.vx;
      out[4 * i + 3] = p.vy;
    }
    return out;
  }

  @Test
  public void availabilityNeverThrows() {
    String msg = SphGpu.availabilityMessage();
    assertEquals(msg, SphGpu.availabilityMessage(), "cached after the first call");
    if (msg != null) {
      assertNotNull(msg, "unavailability must carry a diagnostic");
      assertEquals(true, msg.startsWith("OpenCL unavailable"),
          "diagnostic shape: " + msg);
    }
    assertEquals(msg == null, SphGpu.isAvailable());
  }

  /**
   * GPU-vs-CPU wall-clock benchmark. PRINTS ONLY — no wall-clock assertions,
   * so CI stays deterministic (the established convention). Runs only when
   * the seam is open.
   */
  @Test
  public void benchmarkGpuVsCpuPrintsOnly() {
    gpuReady();
    int n = 1024;
    int steps = 20;

    SphFluidEngine cpu = new SphFluidEngine();
    cpu.init(WIDTH, HEIGHT, n, 0.5f);
    long t0 = System.nanoTime();
    for (int s = 0; s < steps; s++) {
      cpu.step();
    }
    long cpuNanos = System.nanoTime() - t0;

    SphFluidEngine gpuEngine = new SphFluidEngine();
    gpuEngine.init(WIDTH, HEIGHT, 0);
    gpuEngine.getParticles().clear();
    for (FluidParticle p : cpu.getParticles()) {
      FluidParticle q = new FluidParticle(p.x, p.y, p.phase);
      q.vx = p.vx;
      q.vy = p.vy;
      gpuEngine.getParticles().add(q);
    }
    gpuEngine.setGpuAcceleration(true);
    long gpuNanos;
    long g0 = System.nanoTime();
    for (int s = 0; s < steps; s++) {
      gpuEngine.step();
    }
    gpuNanos = System.nanoTime() - g0;
    System.out.printf("SPH benchmark %d particles, %d steps: CPU %.1f ms, GPU %.1f ms (%.1fx)%n",
        n, steps, cpuNanos / 1e6, gpuNanos / 1e6,
        gpuNanos > 0 ? (double) cpuNanos / gpuNanos : 0.0);
  }
}
