package org.jwildfire.ca.abm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

/**
 * Contract for the opt-in GPU path inside ParticleLifeEngine.step():
 * - GPU acceleration is OFF by default and enabling it never throws;
 * - a denied request leaves the engine bit-exact on the CPU path;
 * - when the seam IS available, one GPU step matches the CPU step within
 *   float32 summation-order tolerance (the kernel mirrors accumulate());
 * - both paths stay stable (finite, wrapped) over sustained stepping.
 *
 * Machine note: this suite is honest on both machine classes. On a box
 * without working OpenCL (e.g. an NVIDIA stack that hard-crashes inside
 * clSetKernelArg - see ParticleLifeGpu's class doc) the availability probe
 * is crash-isolated and the assumption-guarded parity tests skip; the
 * fallback contracts still run and pass.
 */
public class ParticleLifeGpuWiringTest {

  private static final int WORLD = 200;

  private static ParticleLifeEngine newEngine() {
    ParticleLifeEngine e = new ParticleLifeEngine();
    e.init(WORLD, WORLD, 300, 4);
    return e;
  }

  private static void assertFiniteAndWrapped(ParticleLifeEngine e) {
    for (ParticleLifeEngine.Particle p : e.getParticles()) {
      assertTrue(Float.isFinite(p.x) && Float.isFinite(p.y), "position must stay finite");
      assertTrue(Float.isFinite(p.vx) && Float.isFinite(p.vy), "velocity must stay finite");
      assertTrue(p.x >= 0 && p.x < WORLD, "x wrapped, got " + p.x);
      assertTrue(p.y >= 0 && p.y < WORLD, "y wrapped, got " + p.y);
    }
  }

  /** Max absolute per-particle deviation across position and velocity. */
  private static double maxDeviation(ParticleLifeEngine a, ParticleLifeEngine b) {
    double max = 0;
    for (int i = 0; i < a.getParticles().size(); i++) {
      ParticleLifeEngine.Particle pa = a.getParticles().get(i);
      ParticleLifeEngine.Particle pb = b.getParticles().get(i);
      max = Math.max(max, Math.abs(pa.x - pb.x));
      max = Math.max(max, Math.abs(pa.y - pb.y));
      max = Math.max(max, Math.abs(pa.vx - pb.vx));
      max = Math.max(max, Math.abs(pa.vy - pb.vy));
    }
    return max;
  }

  @Test
  public void defaultPathIsCpuOnly() {
    ParticleLifeEngine e = newEngine();
    assertFalse(e.isGpuAccelerationActive());
    e.step();
    assertFiniteAndWrapped(e);
  }

  @Test
  public void enableNeverThrowsAndReportsHonestState() {
    ParticleLifeEngine e = newEngine();
    e.setGpuAcceleration(true); // must not throw on any machine
    // Reported state must agree with the crash-isolated probe: a granted
    // seam only exists where the probe proved OpenCL works end to end.
    if (ParticleLifeGpu.isAvailable()) {
      assertTrue(e.isGpuAccelerationActive());
    } else {
      assertFalse(e.isGpuAccelerationActive());
    }
    e.setGpuAcceleration(true); // idempotent while active
    for (int i = 0; i < 25; i++) {
      e.step();
    }
    assertFiniteAndWrapped(e);
    e.setGpuAcceleration(false);
    assertFalse(e.isGpuAccelerationActive());
    e.setGpuAcceleration(false); // idempotent while inactive
  }

  @Test
  public void cpuFallbackMatchesControlExactly() {
    assumeFalse(ParticleLifeGpu.isAvailable(),
        "GPU seam healthy here - exact equality only characterizes the fallback path");
    ParticleLifeEngine control = newEngine();
    ParticleLifeEngine candidate = newEngine();
    candidate.copyStateFrom(control);
    candidate.setGpuAcceleration(true); // denied -> CPU fallback
    assertFalse(candidate.isGpuAccelerationActive());
    for (int i = 0; i < 50; i++) {
      control.step();
      candidate.step();
    }
    assertEquals(0.0, maxDeviation(control, candidate),
        "a denied GPU request must leave the CPU path bit-exact");
  }

  @Test
  public void disableLeavesNoResidue() {
    assumeFalse(ParticleLifeGpu.isAvailable(),
        "GPU seam healthy here - exact equality only characterizes the fallback path");
    ParticleLifeEngine control = newEngine();
    ParticleLifeEngine candidate = newEngine();
    candidate.copyStateFrom(control);
    candidate.setGpuAcceleration(true);
    candidate.setGpuAcceleration(false);
    assertFalse(candidate.isGpuAccelerationActive());
    for (int i = 0; i < 50; i++) {
      control.step();
      candidate.step();
    }
    assertEquals(0.0, maxDeviation(control, candidate),
        "toggling GPU on/off must leave the CPU path bit-exact");
  }

  @Test
  public void gpuMatchesCpuWithinFloatTolerance() {
    assumeTrue(ParticleLifeGpu.isAvailable(),
        "no working OpenCL on this machine - GPU parity runs on healthy stacks");
    ParticleLifeEngine control = newEngine();
    ParticleLifeEngine candidate = newEngine();
    candidate.copyStateFrom(control);
    candidate.setGpuAcceleration(true);
    assertTrue(candidate.isGpuAccelerationActive());
    control.step();
    candidate.step();
    // The kernel mirrors accumulate() exactly; only float summation order
    // differs, so one step must land within float32 noise, not drift.
    double dev = maxDeviation(control, candidate);
    assertTrue(dev < 1e-2, "GPU/CPU one-step divergence too large: " + dev);
    for (int i = 0; i < 25; i++) {
      candidate.step();
    }
    assertFiniteAndWrapped(candidate);
  }
}
