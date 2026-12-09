package org.jwildfire.ca.fluid;

/**
 * Crash-isolated OpenCL probe entry for {@link LatticeBoltzmann3DGpu} (the
 * {@code ParticleLifeGpuProbe} pattern): runs a tiny full step on the GPU in
 * a CHILD JVM and prints {@code OPENCL_OK} on success. A broken OpenCL driver
 * can hard-crash the JVM with a native access violation no catch clause can
 * contain, so the parent only ever reads this process's exit status and
 * output. Any failure exits non-zero with the diagnostic on stdout; the
 * parent reports unavailability and callers stay on the CPU path.
 *
 * <p>The smoke covers all three kernels including their solid-cell branches
 * (one obstacle cell), so a driver that survives the probe is known to accept
 * the exact argument shapes the engine will use.</p>
 */
public final class LatticeBoltzmann3DGpuProbe {

  public static void main(String[] args) {
    int w = 4, h = 4, d = 4;
    int n = w * h * d;
    try (LatticeBoltzmann3DGpu gpu = LatticeBoltzmann3DGpu.open(w, h, d)) {
      // Engine's init() state: uniform rest (f[d * n + cell] = weight[d],
      // rho = 1, u = 0) - flat in the engine's own layout.
      float[] f = new float[19 * n];
      float[] rho = new float[n];
      float[] ux = new float[n];
      float[] uy = new float[n];
      float[] uz = new float[n];
      for (int cell = 0; cell < n; cell++) {
        rho[cell] = 1.0f;
        for (int dir = 0; dir < 19; dir++) {
          f[dir * n + cell] = weight(dir);
        }
      }
      boolean[] solid = new boolean[n];
      solid[1 * h * w + 1 * w + 1] = true; // one interior obstacle cell
      gpu.setSolid(solid);
      gpu.upload(f, rho, ux, uy, uz);
      gpu.step(1.0f, 0.008f);
      gpu.downloadF();
      gpu.downloadMacros(rho, ux, uy, uz);
      System.out.println("OPENCL_OK");
    } catch (Throwable t) {
      System.out.println("probe failed: " + t);
      System.exit(1);
    }
  }

  /** D3Q19 weights - kept in sync with LatticeBoltzmann3DEngine's WEIGHT[]. */
  private static float weight(int d) {
    if (d == 0) {
      return 1f / 3f;
    }
    return d <= 6 ? 1f / 18f : 1f / 36f;
  }

  private LatticeBoltzmann3DGpuProbe() {
  }
}
