package org.jwildfire.ca.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

/**
 * Contract for the opt-in GPU path inside LatticeBoltzmannEngine.step():
 * - GPU acceleration is OFF by default and enabling it never throws;
 * - a denied request leaves the engine bit-exact on the CPU path;
 * - when the seam IS available, GPU steps match CPU steps within float32
 *   summation-order tolerance (the kernels mirror the CPU loops);
 * - both paths stay stable (finite densities/velocities) over sustained
 *   stepping, and toggling leaves no residue.
 *
 * Machine note: this suite is honest on both machine classes. On a box
 * without working OpenCL (e.g. an NVIDIA stack that hard-crashes inside
 * clSetKernelArg - see LatticeBoltzmannGpu's class doc) the availability
 * probe is crash-isolated and the assumption-guarded parity tests skip; the
 * fallback contracts still run and pass.
 */
public class LatticeBoltzmannGpuWiringTest {

  private static final int W = 16;
  private static final int H = 12;
  private static final float TOL = 1e-3f;

  /** Fresh engine with a deterministic obstacle layout (exercises bounce-back). */
  private static LatticeBoltzmannEngine newEngine() {
    LatticeBoltzmannEngine e = new LatticeBoltzmannEngine();
    e.init(W, H);
    e.addObstacle(8, 6);
    e.addObstacle(8, 5);
    e.addObstacle(4, 3);
    return e;
  }

  private static void assertFinite(LatticeBoltzmannEngine e) {
    for (float d : e.getDensity()) {
      assertTrue(Float.isFinite(d), "density must stay finite");
    }
    for (float v : e.getVelocity()) {
      assertTrue(Float.isFinite(v), "velocity must stay finite");
    }
  }

  private static void assertStatesEqual(LatticeBoltzmannEngine a, LatticeBoltzmannEngine b,
      float tol, String what) {
    float[] da = a.getDensity();
    float[] db = b.getDensity();
    for (int i = 0; i < da.length; i++) {
      assertEquals(da[i], db[i], tol, what + ": density[" + i + "]");
    }
    float[] va = a.getVelocity();
    float[] vb = b.getVelocity();
    for (int i = 0; i < va.length; i++) {
      assertEquals(va[i], vb[i], tol, what + ": velocity[" + i + "]");
    }
  }

  @Test
  public void defaultPathIsCpuOnly() {
    LatticeBoltzmannEngine e = newEngine();
    assertFalse(e.isGpuAccelerationActive());
    e.step();
    assertFinite(e);
  }

  @Test
  public void enableNeverThrowsAndReportsHonestState() {
    LatticeBoltzmannEngine e = newEngine();
    e.setGpuAcceleration(true); // must not throw on any machine
    // Reported state must agree with the crash-isolated probe: a granted
    // seam only exists where the probe proved OpenCL works end to end.
    if (LatticeBoltzmannGpu.isAvailable()) {
      assertTrue(e.isGpuAccelerationActive());
    } else {
      assertFalse(e.isGpuAccelerationActive());
    }
    e.setGpuAcceleration(true); // idempotent while active
    for (int i = 0; i < 25; i++) {
      e.step();
    }
    assertFinite(e);
    e.setGpuAcceleration(false);
    assertFalse(e.isGpuAccelerationActive());
    e.setGpuAcceleration(false); // idempotent while inactive
    assertFinite(e);
  }

  @Test
  public void cpuFallbackMatchesControlExactly() {
    assumeFalse(LatticeBoltzmannGpu.isAvailable(),
        "GPU seam healthy here - exact equality only characterizes the fallback path");
    LatticeBoltzmannEngine control = newEngine();
    LatticeBoltzmannEngine candidate = newEngine();
    candidate.setGpuAcceleration(true); // denied -> CPU fallback
    assertFalse(candidate.isGpuAccelerationActive());
    for (int i = 0; i < 50; i++) {
      control.step();
      candidate.step();
    }
    assertStatesEqual(control, candidate, 0.0f,
        "a denied GPU request must leave the CPU path bit-exact");
  }

  @Test
  public void disableLeavesNoResidue() {
    assumeFalse(LatticeBoltzmannGpu.isAvailable(),
        "GPU seam healthy here - exact equality only characterizes the fallback path");
    LatticeBoltzmannEngine control = newEngine();
    LatticeBoltzmannEngine candidate = newEngine();
    candidate.setGpuAcceleration(true);
    candidate.setGpuAcceleration(false);
    assertFalse(candidate.isGpuAccelerationActive());
    for (int i = 0; i < 50; i++) {
      control.step();
      candidate.step();
    }
    assertStatesEqual(control, candidate, 0.0f,
        "toggling GPU on/off must leave the CPU path bit-exact");
  }

  @Test
  public void gpuStepsMatchCpuSteps() {
    assumeTrue(LatticeBoltzmannGpu.isAvailable(),
        "no working OpenCL on this machine - kernel parity is covered by LatticeBoltzmannGpuTest's skip contract");
    LatticeBoltzmannEngine cpu = newEngine();
    LatticeBoltzmannEngine gpu = newEngine();
    gpu.setGpuAcceleration(true);
    assertTrue(gpu.isGpuAccelerationActive());
    // Sustained parity: the GPU kernels mirror streaming, bounce-back and the
    // collision step (including the buffer-swap artifact semantics), so the
    // two paths track each other within float32 summation-order tolerance.
    for (int i = 0; i < 10; i++) {
      cpu.step();
      gpu.step();
    }
    assertStatesEqual(cpu, gpu, TOL, "GPU step " + 10);
  }
}
