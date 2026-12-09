package org.jwildfire.ca.fluid;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * GPU/CPU parity contracts for {@link LatticeBoltzmann3DGpu}: the kernels must
 * reproduce {@link LatticeBoltzmann3DEngine}'s step() (collision with the body
 * force, streaming with fullway bounce-back, macroscopic recompute — the CPU
 * zero-fills its next buffer and each slot has exactly one writer, so parity
 * is exact up to float32 FMA contraction) within float32 tolerance, and the
 * GPU must be deterministic run-to-run.
 *
 * <p>Assumption-guarded like {@code LatticeBoltzmannGpuTest}: machines without
 * working OpenCL skip cleanly with the probe diagnostic — on this repo's
 * known broken NVIDIA driver stack the crash-isolated probe is exactly what
 * turns a native crash into an honest skip.</p>
 */
public class LatticeBoltzmann3DGpuTest {

  private static final int W = 8;
  private static final int H = 6;
  private static final int D = 5;
  private static final int N = W * H * D;
  /** Float32 kernels may contract a*b+c into fma; tolerance catches real divergence only. */
  private static final float TOL = 1e-4f;
  /** The engine's private defaults the GPU step() is called with. */
  private static final float OMEGA = 1.0f; // tau = 1.0
  private static final float FORCE_X = 0.008f;

  private static final int[] DX = { 0, 1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0 };
  private static final int[] DY = { 0, 0, 0, 1, -1, 0, 0, 1, -1, -1, 1, 0, 0, 0, 0, 1, -1, 1, -1 };
  private static final int[] DZ = { 0, 0, 0, 0, 0, 1, -1, 0, 0, 0, 0, 1, -1, -1, 1, 1, -1, -1, 1 };
  private static final float[] WEIGHT = {
      1f / 3f,
      1f / 18f, 1f / 18f, 1f / 18f, 1f / 18f, 1f / 18f, 1f / 18f,
      1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f,
      1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f };

  private static void gpuReady() {
    String msg = LatticeBoltzmann3DGpu.availabilityMessage();
    Assumptions.assumeTrue(msg == null, msg == null ? "" : msg);
  }

  /** The engine's init() state: f[d * n + cell] = weight[d] (equilibrium at rest). */
  private static float[] uniformF() {
    float[] f = new float[19 * N];
    for (int cell = 0; cell < N; cell++) {
      for (int d = 0; d < 19; d++) {
        f[d * N + cell] = WEIGHT[d];
      }
    }
    return f;
  }

  private static float[] unitRho() {
    float[] rho = new float[N];
    java.util.Arrays.fill(rho, 1.0f);
    return rho;
  }

  @Test
  public void cpuGpuParityMultiStepWithObstacle() {
    gpuReady();
    LatticeBoltzmann3DEngine cpu = new LatticeBoltzmann3DEngine();
    cpu.init(W, H, D);
    boolean[] solid = new boolean[N];
    // A z-axis wall segment plus an interior cell: boundary bounce-back and
    // enclosed-corner paths both get exercised.
    for (int y = 1; y <= 4; y++) {
      cpu.addObstacle(3, y, 2);
      solid[(2 * H + y) * W + 3] = true;
    }
    cpu.addObstacle(6, 3, 1);
    solid[(1 * H + 3) * W + 6] = true;
    try (LatticeBoltzmann3DGpu gpu = LatticeBoltzmann3DGpu.open(W, H, D)) {
      gpu.setSolid(solid);
      gpu.upload(uniformF(), unitRho(), new float[N], new float[N], new float[N]);
      for (int s = 0; s < 5; s++) {
        cpu.step();
        gpu.step(OMEGA, FORCE_X);
      }
      float[] f = gpu.downloadF();
      float[] gRho = new float[N];
      float[] gUx = new float[N];
      float[] gUy = new float[N];
      float[] gUz = new float[N];
      gpu.downloadMacros(gRho, gUx, gUy, gUz);
      float[] cpuDensity = cpu.getDensity();
      float[] cpuVelocity = cpu.getVelocity();
      for (int cell = 0; cell < N; cell++) {
        // Recompute the GPU macros from its populations the way the test
        // harness did for 2D: this cross-checks the macro kernel too.
        double r = 0, px = 0, py = 0, pz = 0;
        for (int d = 0; d < 19; d++) {
          float pop = f[d * N + cell];
          r += pop;
          px += pop * DX[d];
          py += pop * DY[d];
          pz += pop * DZ[d];
        }
        double inv = r > 1e-6 ? 1.0 / r : 0.0;
        int x = cell % W;
        int y = (cell / W) % H;
        int z = cell / (W * H);
        String at = x + "," + y + "," + z;
        assertEquals(cpuDensity[cell], r, TOL, "rho at " + at);
        assertEquals(gRho[cell], r, TOL, "macro kernel rho at " + at);
        assertEquals(cpuVelocity[3 * cell], px * inv, TOL, "ux at " + at);
        assertEquals(cpuVelocity[3 * cell + 1], py * inv, TOL, "uy at " + at);
        assertEquals(cpuVelocity[3 * cell + 2], pz * inv, TOL, "uz at " + at);
        assertEquals(gUx[cell], px * inv, TOL, "macro kernel ux at " + at);
      }
    }
  }

  @Test
  public void gpuIsDeterministic() {
    gpuReady();
    float[] first = runFiveSteps();
    float[] second = runFiveSteps();
    assertArrayEquals(first, second, 0.0f, "populations must be bit-stable run to run");
  }

  private static float[] runFiveSteps() {
    boolean[] solid = new boolean[N];
    solid[(2 * H + 2) * W + 5] = true;
    solid[(2 * H + 3) * W + 5] = true;
    try (LatticeBoltzmann3DGpu gpu = LatticeBoltzmann3DGpu.open(W, H, D)) {
      gpu.setSolid(solid);
      gpu.upload(uniformF(), unitRho(), new float[N], new float[N], new float[N]);
      for (int s = 0; s < 5; s++) {
        gpu.step(OMEGA, FORCE_X);
      }
      return gpu.downloadF();
    }
  }

  @Test
  public void availabilityNeverThrows() {
    String msg = LatticeBoltzmann3DGpu.availabilityMessage();
    assertEquals(msg, LatticeBoltzmann3DGpu.availabilityMessage(), "cached after the first call");
    if (msg != null) {
      assertNotNull(msg, "unavailability must carry a diagnostic");
      assertEquals(true, msg.startsWith("OpenCL unavailable"),
          "diagnostic shape: " + msg);
    }
    assertEquals(msg == null, LatticeBoltzmann3DGpu.isAvailable());
  }

  /**
   * GPU-vs-CPU wall-clock benchmark. PRINTS ONLY — no wall-clock assertions,
   * so CI stays deterministic (the established convention from the 2D
   * benchmark). Runs only when the seam is open.
   */
  @Test
  public void benchmarkGpuVsCpuPrintsOnly() {
    gpuReady();
    int w = 32, h = 32, d = 32;
    int n = w * h * d;
    int steps = 20;

    LatticeBoltzmann3DEngine cpu = new LatticeBoltzmann3DEngine();
    cpu.init(w, h, d);
    cpu.addSphereObstacle(w / 2, h / 2, d / 2, 5);
    long t0 = System.nanoTime();
    for (int s = 0; s < steps; s++) {
      cpu.step();
    }
    long cpuNanos = System.nanoTime() - t0;

    boolean[] solid = new boolean[n];
    for (int cell = 0; cell < n; cell++) {
      solid[cell] = cpu.getObstacles()[cell];
    }
    float[] f = new float[19 * n];
    float[] rho = new float[n];
    java.util.Arrays.fill(rho, 1.0f);
    for (int cell = 0; cell < n; cell++) {
      for (int dir = 0; dir < 19; dir++) {
        f[dir * n + cell] = WEIGHT[dir];
      }
    }
    long gpuNanos;
    try (LatticeBoltzmann3DGpu gpu = LatticeBoltzmann3DGpu.open(w, h, d)) {
      gpu.setSolid(solid);
      gpu.upload(f, rho, new float[n], new float[n], new float[n]);
      long g0 = System.nanoTime();
      for (int s = 0; s < steps; s++) {
        gpu.step(OMEGA, FORCE_X);
      }
      gpu.downloadF(); // include the final readback like the engine seam does
      gpuNanos = System.nanoTime() - g0;
    }
    System.out.printf("LBM3D benchmark %dx%dx%d, %d steps: CPU %.1f ms, GPU %.1f ms (%.1fx)%n",
        w, h, d, steps, cpuNanos / 1e6, gpuNanos / 1e6,
        gpuNanos > 0 ? (double) cpuNanos / gpuNanos : 0.0);
  }
}
