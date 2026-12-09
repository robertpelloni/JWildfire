package org.jwildfire.ca.fluid;

/**
 * Crash-isolated OpenCL probe entry for {@link LatticeBoltzmannGpu} (the
 * {@code ParticleLifeGpuProbe} pattern): runs a tiny full step on the GPU in
 * a CHILD JVM and prints {@code OPENCL_OK} on success. A broken OpenCL driver
 * can hard-crash the JVM with a native access violation no catch clause can
 * contain, so the parent only ever reads this process's exit status and
 * output. Any failure exits non-zero with the diagnostic on stdout; the
 * parent reports unavailability and callers stay on the CPU path.
 */
public final class LatticeBoltzmannGpuProbe {

  public static void main(String[] args) {
    try (LatticeBoltzmannGpu gpu = LatticeBoltzmannGpu.open(4, 4)) {
      float[][][] f = new float[9][4][4];
      for (int i = 0; i < 9; i++) {
        for (int x = 0; x < 4; x++) {
          for (int y = 0; y < 4; y++) {
            f[i][x][y] = 4.0f / 9.0f;
          }
        }
      }
      gpu.upload(f);
      gpu.step(1.0f, 0.1f);
      gpu.download();
      System.out.println("OPENCL_OK");
    } catch (Throwable t) {
      System.out.println("probe failed: " + t);
      System.exit(1);
    }
  }

  private LatticeBoltzmannGpuProbe() {
  }
}
