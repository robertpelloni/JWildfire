package org.jwildfire.ca.abm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Contract for the Particle Life OpenCL seam: the kernel must reproduce the
 * CPU accumulate() math exactly (parity vs a test-side reference), and the
 * probe must degrade gracefully on machines without OpenCL.
 */
public class ParticleLifeGpuTest {

  /** Test-side reference: the exact accumulate() math from ParticleLifeEngine. */
  private static float[] referenceForces(float[] x, float[] y, int[] type, int numTypes,
      float[] matrix, float width, float height, float radius, float beta, float maxForce) {
    int n = x.length;
    float[] out = new float[2 * n];
    for (int i = 0; i < n; i++) {
      float fx = 0, fy = 0;
      for (int j = 0; j < n; j++) {
        if (i == j) {
          continue;
        }
        float dx = x[j] - x[i];
        float dy = y[j] - y[i];
        if (dx > width / 2f) dx -= width;
        if (dx < -width / 2f) dx += width;
        if (dy > height / 2f) dy -= height;
        if (dy < -height / 2f) dy += height;
        float dist2 = dx * dx + dy * dy;
        if (dist2 >= radius * radius || dist2 == 0) {
          continue;
        }
        float dist = (float) Math.sqrt(dist2);
        float d = dist / radius;
        float shape = d < beta ? d / beta - 1.0f : 1.0f - (d - beta) / (1.0f - beta);
        float strength = maxForce * matrix[type[i] * numTypes + type[j]] * shape;
        fx += strength * dx / dist;
        fy += strength * dy / dist;
      }
      out[2 * i] = fx;
      out[2 * i + 1] = fy;
    }
    return out;
  }

  private static void fill(int n, int numTypes, float[] x, float[] y, int[] type, float[] matrix) {
    Random r = new Random(42);
    for (int i = 0; i < n; i++) {
      x[i] = r.nextFloat() * 300;
      y[i] = r.nextFloat() * 300;
      type[i] = r.nextInt(numTypes);
    }
    for (int i = 0; i < numTypes * numTypes; i++) {
      matrix[i] = r.nextFloat() * 2.0f - 1.0f;
    }
  }

  @Test
  public void testProbeNeverThrows() {
    String message = ParticleLifeGpu.availabilityMessage();
    if (message != null) {
      assertTrue(message.length() > 0, "an unavailable probe still explains itself");
    }
    // Consistent: repeated probes do not flip.
    assertEquals(message, ParticleLifeGpu.availabilityMessage());
    assertEquals(message == null, ParticleLifeGpu.isAvailable());
    System.out.println("[opencl] probe: " + (message == null ? "available" : message));
  }

  @Test
  public void testKernelMatchesReferenceMath() {
    assumeTrue(ParticleLifeGpu.isAvailable(), "no OpenCL platform on this machine");
    int n = 256;
    int numTypes = 4;
    float[] x = new float[n];
    float[] y = new float[n];
    int[] type = new int[n];
    float[] matrix = new float[numTypes * numTypes];
    fill(n, numTypes, x, y, type, matrix);

    float[] expected = referenceForces(x, y, type, numTypes, matrix, 300, 300, 40, 0.25f, 40);
    try (ParticleLifeGpu gpu = ParticleLifeGpu.open()) {
      float[] actual = gpu.forces(x, y, type, numTypes, matrix, 300, 300, 40, 0.25f, 40);
      assertEquals(2 * n, actual.length);
      for (int i = 0; i < 2 * n; i++) {
        assertEquals(expected[i], actual[i], 1e-2 * (1 + Math.abs(expected[i])),
            "component " + i);
      }
    }
  }

  @Test
  public void testToroidalWrapParity() {
    assumeTrue(ParticleLifeGpu.isAvailable(), "no OpenCL platform on this machine");
    // Two particles near opposite x edges: the kernel must wrap like the CPU.
    float[] x = { 2, 297 };
    float[] y = { 150, 150 };
    int[] type = { 0, 0 };
    float[] matrix = { 1.0f };
    float[] expected = referenceForces(x, y, type, 1, matrix, 300, 300, 40, 0.25f, 40);
    try (ParticleLifeGpu gpu = ParticleLifeGpu.open()) {
      float[] actual = gpu.forces(x, y, type, 1, matrix, 300, 300, 40, 0.25f, 40);
      assertArrayEquals(expected, actual, 1e-3f, "wrap-around forces match");
    }
    assertTrue(Math.abs(expected[0]) > 0, "wrap neighbors interact");
  }

  @Test
  public void testSameInputsAreDeterministic() {
    assumeTrue(ParticleLifeGpu.isAvailable(), "no OpenCL platform on this machine");
    int n = 64;
    int numTypes = 3;
    float[] x = new float[n];
    float[] y = new float[n];
    int[] type = new int[n];
    float[] matrix = new float[numTypes * numTypes];
    fill(n, numTypes, x, y, type, matrix);
    try (ParticleLifeGpu gpu = ParticleLifeGpu.open()) {
      float[] a = gpu.forces(x, y, type, numTypes, matrix, 200, 200, 30, 0.25f, 40);
      float[] b = gpu.forces(x, y, type, numTypes, matrix, 200, 200, 30, 0.25f, 40);
      assertArrayEquals(a, b, 0.0f, "same inputs -> identical outputs");
    }
    assertNotNull(x);
  }
}
