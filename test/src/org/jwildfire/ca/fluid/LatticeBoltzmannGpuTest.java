package org.jwildfire.ca.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * GPU/CPU parity contracts for {@link LatticeBoltzmannGpu}: the kernels must
 * reproduce {@link LatticeBoltzmannEngine}'s step() (streaming/bounce-back
 * with the CPU loop's last-writer-wins ordering and stale-slot propagation,
 * then collision with the inlet override) within float32 tolerance, and the
 * GPU must be deterministic run-to-run.
 *
 * <p>Assumption-guarded like {@code ParticleLifeGpuTest}: machines without
 * working OpenCL skip cleanly with the probe diagnostic - on this repo's
 * known broken NVIDIA driver stack the probe is exactly what turns a native
 * crash into an honest skip.</p>
 */
public class LatticeBoltzmannGpuTest {

  private static final int W = 8;
  private static final int H = 6;
  /** Float32 kernels may contract a*b+c into fma; tolerance catches real divergence only. */
  private static final float TOL = 1e-4f;

  private static final int[] EX = { 0, 1, 0, -1, 0, 1, -1, -1, 1 };
  private static final int[] EY = { 0, 0, 1, 0, -1, 1, 1, -1, -1 };
  private static final float[] WEIGHTS =
      { 4 / 9.0f, 1 / 9.0f, 1 / 9.0f, 1 / 9.0f, 1 / 9.0f, 1 / 36.0f, 1 / 36.0f, 1 / 36.0f, 1 / 36.0f };

  private static void gpuReady() {
    String msg = LatticeBoltzmannGpu.availabilityMessage();
    Assumptions.assumeTrue(msg == null, msg == null ? "" : msg);
  }

  /** The engine's init() state: f[i][x][y] = w[i] (equilibrium at rest). */
  private static float[][][] uniform() {
    float[][][] f = new float[9][W][H];
    for (int i = 0; i < 9; i++) {
      for (int x = 0; x < W; x++) {
        for (int y = 0; y < H; y++) {
          f[i][x][y] = WEIGHTS[i];
        }
      }
    }
    return f;
  }

  @Test
  public void cpuGpuParityMultiStepWithObstacle() {
    gpuReady();
    LatticeBoltzmannEngine cpu = new LatticeBoltzmannEngine();
    cpu.init(W, H);
    boolean[][] solid = new boolean[W][H];
    for (int y = 1; y <= 4; y++) {
      cpu.addObstacle(3, y); // boundary cells exercise bounce-back + last-writer-wins
      solid[3][y] = true;
    }
    try (LatticeBoltzmannGpu gpu = LatticeBoltzmannGpu.open(W, H)) {
      gpu.upload(uniform());
      gpu.setSolid(solid);
      for (int s = 0; s < 5; s++) {
        cpu.step();
        gpu.step(1.0f, 0.1f); // the engine's private defaults: omega=1.0, uInlet=0.1
      }
      float[][][] g = gpu.download();
      float[] cpuDensity = cpu.getDensity();
      float[] cpuVelocity = cpu.getVelocity();
      for (int x = 0; x < W; x++) {
        for (int y = 0; y < H; y++) {
          double rho = 0;
          double ux = 0;
          double uy = 0;
          for (int i = 0; i < 9; i++) {
            float fi = g[i][x][y];
            rho += fi;
            ux += fi * EX[i];
            uy += fi * EY[i];
          }
          ux /= rho;
          uy /= rho;
          int idx = y * W + x;
          assertEquals(cpuDensity[idx], rho, TOL, "rho at " + x + "," + y);
          assertEquals(cpuVelocity[2 * idx], ux, TOL, "ux at " + x + "," + y);
          assertEquals(cpuVelocity[2 * idx + 1], uy, TOL, "uy at " + x + "," + y);
        }
      }
    }
  }

  @Test
  public void gpuIsDeterministic() {
    gpuReady();
    float[][][] first = runFiveSteps();
    float[][][] second = runFiveSteps();
    for (int i = 0; i < 9; i++) {
      for (int x = 0; x < W; x++) {
        assertArrayEquals(first[i][x], second[i][x], 0.0f, "distribution " + i + " row " + x);
      }
    }
  }

  private static float[][][] runFiveSteps() {
    boolean[][] solid = new boolean[W][H];
    solid[5][2] = true;
    solid[5][3] = true;
    try (LatticeBoltzmannGpu gpu = LatticeBoltzmannGpu.open(W, H)) {
      gpu.upload(uniform());
      gpu.setSolid(solid);
      for (int s = 0; s < 5; s++) {
        gpu.step(1.0f, 0.1f);
      }
      return gpu.download();
    }
  }

  @Test
  public void availabilityNeverThrows() {
    String msg = LatticeBoltzmannGpu.availabilityMessage();
    assertEquals(msg, LatticeBoltzmannGpu.availabilityMessage(), "cached after the first call");
    if (msg != null) {
      assertNotNull(msg, "unavailability must carry a diagnostic");
      assertEquals(msg.startsWith("OpenCL unavailable"), true,
          "diagnostic shape: " + msg);
    }
    assertEquals(msg == null, LatticeBoltzmannGpu.isAvailable());
  }
}
