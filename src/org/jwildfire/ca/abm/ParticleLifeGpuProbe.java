package org.jwildfire.ca.abm;

/**
 * Crash-isolated smoke probe for {@link ParticleLifeGpu}, run in a child JVM
 * by ParticleLifeGpu.probeIsolated(). Exercises the full open()+forces()
 * path: prints OPENCL_OK on success, OPENCL_FAIL:<reason> on any catchable
 * failure, and dies hard (as designed) on a native driver crash - the parent
 * JVM survives and reports unavailability, keeping the CPU path authoritative.
 */
public final class ParticleLifeGpuProbe {

  private ParticleLifeGpuProbe() {
  }

  public static void main(String[] args) {
    try (ParticleLifeGpu gpu = ParticleLifeGpu.open()) {
      float[] out = gpu.forces(
          new float[] { 1, 2 }, new float[] { 1, 2 }, new int[] { 0, 1 }, 2,
          new float[] { 0.5f, -0.2f, -0.2f, 0.5f },
          64, 64, 12, 0.25f, 40);
      if (out.length == 2) {
        System.out.println("OPENCL_OK");
      } else {
        System.out.println("OPENCL_FAIL: unexpected result size " + out.length);
      }
    } catch (Throwable t) {
      System.out.println("OPENCL_FAIL: " + t);
    }
  }
}
