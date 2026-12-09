package org.jwildfire.ca.fluid;

/**
 * Crash-isolated OpenCL probe entry for {@link SphGpu} (the
 * {@code ParticleLifeGpuProbe} pattern): runs a tiny full step on the GPU in
 * a CHILD JVM and prints {@code OPENCL_OK} on success. A broken OpenCL driver
 * can hard-crash the JVM with a native access violation no catch clause can
 * contain, so the parent only ever reads this process's exit status and
 * output. Any failure exits non-zero with the diagnostic on stdout; the
 * parent reports unavailability and callers stay on the CPU path.
 *
 * <p>The smoke covers all three kernels with a two-particle CSR (self + one
 * neighbor), so a driver that survives the probe is known to accept the exact
 * argument shapes the engine will use.</p>
 */
public final class SphGpuProbe {

  public static void main(String[] args) {
    int n = 2;
    try (SphGpu gpu = SphGpu.open(n, 4)) {
      gpu.setBounds(256, 256);
      float[] px = { 100.0f, 106.0f };
      float[] py = { 100.0f, 100.0f };
      float[] vx = new float[n];
      float[] vy = new float[n];
      int[] phase = { 0, 1 };
      // CSR: each particle sees both (self + neighbor) - the CPU neighbors()
      // shape for a two-particle cell.
      int[] nbStart = { 0, 2, 4 };
      int[] nbIdx = { 0, 1, 0, 1 };
      gpu.upload(px, py, vx, vy, phase, nbStart, nbIdx);
      gpu.step(12.0f, 0.15f, 40.0f, 0.4f, 0.5f, 0.6f, 1.0f, 1.25f, 0.12f, 0.2f);
      float[] density = new float[n];
      float[] pressure = new float[n];
      gpu.download(px, py, vx, vy, density, pressure);
      System.out.println("OPENCL_OK");
    } catch (Throwable t) {
      System.out.println("probe failed: " + t);
      System.exit(1);
    }
  }

  private SphGpuProbe() {
  }
}
