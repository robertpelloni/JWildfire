package org.jwildfire.ca.fluid;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import org.lwjgl.BufferUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;

/**
 * Opt-in OpenCL accelerator for {@link SphFluidEngine} — the SPH member of the
 * GPU-compute trio (Particle Life, LBM, SPH). Three kernels reproduce the CPU
 * {@code step()} force pipeline exactly, in the CPU's own order:
 * <ol>
 * <li>{@code sph_density} — poly6 density accumulation + per-phase linear EOS;</li>
 * <li>{@code sph_force} — spiky pressure gradient + viscosity Laplacian +
 *     unlike-phase cohesion, seeded with the gravity term;</li>
 * <li>{@code sph_integrate} — velocity/position update with the wall
 *     restitution handling.</li>
 * </ol>
 *
 * <p><b>Neighbor lists are built on the CPU each step</b> (the engine's own
 * spatial hash + linked-list walk) and uploaded as a CSR array
 * (neighborStart/neighborIdx). This is a deliberate parity-and-determinism
 * decision, not a shortcut: the CPU sums neighbor contributions in linked-list
 * order, and a GPU-side hash rebuild with atomics would produce a different
 * (and run-to-run nondeterministic) insertion order — silently breaking both
 * the exact-summation-order parity and the determinism contract. The hash
 * build is O(n) and cheap; the O(n * k) force math is where the GPU earns its
 * keep. A future hash-on-GPU port would need a radix-sort-stable rebuild to
 * keep the same contract.</p>
 *
 * <p>Crash contract (the {@code ParticleLifeGpu} pattern): a broken OpenCL
 * driver can hard-crash the JVM with a native access violation no catch
 * clause can contain, so {@link #availabilityMessage()} runs a full smoke
 * pass in a child JVM ({@link SphGpuProbe}) and reports unavailability
 * instead of throwing. The engine keeps its CPU path as the authoritative
 * fallback.</p>
 */
public final class SphGpu implements AutoCloseable {

  private static final String KERNEL_SRC =
      // Density + per-phase linear EOS. The neighbor walk order matches the
      // CPU's neighbors() exactly (CSR is built in that order), so the sum is
      // the same sequence of float adds - only FMA contraction can separate
      // the results.
      "__kernel void sph_density(__global const float* px, __global const float* py,\n"
          + "    __global const int* phase, __global const float* density, __global float* pressure,\n"
          + "    __global const int* nbStart, __global const int* nbIdx,\n"
          + "    float h, float st0, float st1, float rd0, float rd1) {\n"
          + "  int i = get_global_id(0);\n"
          + "  float h2 = h * h;\n"
          + "  float xi = px[i];\n"
          + "  float yi = py[i];\n"
          + "  float rho = 0.0f;\n"
          + "  for (int k = nbStart[i]; k < nbStart[i + 1]; k++) {\n"
          + "    int j = nbIdx[k];\n"
          + "    float dx = px[j] - xi;\n"
          + "    float dy = py[j] - yi;\n"
          + "    float r2 = dx * dx + dy * dy;\n"
          + "    if (r2 < h2) {\n"
          + "      float diff = h2 - r2;\n"
          + "      rho += diff * diff * diff; // poly6, self included (CPU parity)\n"
          + "    }\n"
          + "  }\n"
          + "  float dens = rho * 315.0f / (64.0f * (float) M_PI * pow(h, 9.0f));\n"
          + "  density[i] = dens;\n"
          + "  int ph = phase[i];\n"
          + "  float st = ph == 0 ? st0 : st1;\n"
          + "  float rd = ph == 0 ? rd0 : rd1;\n"
          + "  pressure[i] = st * (dens - rd);\n"
          + "}\n"
          // Pressure + viscosity + cohesion. Mirrors the CPU accumulation
          // order pair by pair; self (j == i) and r2 == 0 are skipped exactly
          // as the CPU does.
          + "__kernel void sph_force(__global const float* px, __global const float* py,\n"
          + "    __global const float* vx, __global const float* vy,\n"
          + "    __global const float* density, __global const float* pressure,\n"
          + "    __global const int* phase, __global float* fx, __global float* fy,\n"
          + "    __global const int* nbStart, __global const int* nbIdx,\n"
          + "    float h, float mixing, float gravity, float v0, float v1) {\n"
          + "  int i = get_global_id(0);\n"
          + "  float h2 = h * h;\n"
          + "  float xi = px[i];\n"
          + "  float yi = py[i];\n"
          + "  float vxi = vx[i];\n"
          + "  float vyi = vy[i];\n"
          + "  float densi = density[i];\n"
          + "  float presi = pressure[i];\n"
          + "  int phi = phase[i];\n"
          + "  float acc_x = 0.0f;\n"
          + "  float acc_y = gravity * densi;\n"
          + "  float pi6 = (float) M_PI;\n"
          + "  for (int k = nbStart[i]; k < nbStart[i + 1]; k++) {\n"
          + "    int j = nbIdx[k];\n"
          + "    if (j == i) continue;\n"
          + "    float dx = px[j] - xi;\n"
          + "    float dy = py[j] - yi;\n"
          + "    float r2 = dx * dx + dy * dy;\n"
          + "    if (r2 >= h2 || r2 == 0.0f) continue;\n"
          + "    float r = sqrt(r2);\n"
          + "    float grad = -45.0f / (pi6 * pow(h, 6.0f)) * (h - r) * (h - r);\n"
          + "    float pterm = (presi + pressure[j]) / (2.0f * fmax(0.01f, density[j]));\n"
          + "    acc_x += pterm * grad * dx / r;\n"
          + "    acc_y += pterm * grad * dy / r;\n"
          + "    float mu = 0.5f * ((phi == 0 ? v0 : v1) + (phase[j] == 0 ? v0 : v1));\n"
          + "    float lap = 45.0f / (pi6 * pow(h, 6.0f)) * (h - r);\n"
          + "    acc_x += mu * (vx[j] - vxi) / fmax(0.01f, density[j]) * lap;\n"
          + "    acc_y += mu * (vy[j] - vyi) / fmax(0.01f, density[j]) * lap;\n"
          + "    if (phi != phase[j] && mixing > 0.0f) {\n"
          + "      float coh = mixing * (h - r);\n"
          + "      acc_x += coh * dx / r;\n"
          + "      acc_y += coh * dy / r;\n"
          + "    }\n"
          + "  }\n"
          + "  fx[i] = acc_x;\n"
          + "  fy[i] = acc_y;\n"
          + "}\n"
          // Integration + walls (restitution 0.4), exactly the CPU sequence.
          + "__kernel void sph_integrate(__global float* px, __global float* py,\n"
          + "    __global float* vx, __global float* vy,\n"
          + "    __global const float* fx, __global const float* fy,\n"
          + "    __global const float* density, float dt, int width, int height) {\n"
          + "  int i = get_global_id(0);\n"
          + "  float vxi = vx[i] + fx[i] * dt / fmax(0.01f, density[i]);\n"
          + "  float vyi = vy[i] + fy[i] * dt / fmax(0.01f, density[i]);\n"
          + "  float xi = px[i] + vxi * dt;\n"
          + "  float yi = py[i] + vyi * dt;\n"
          + "  if (xi < 0.0f) { xi = 0.0f; vxi = -vxi * 0.4f; }\n"
          + "  if (xi >= (float) width) { xi = (float) width - 0.01f; vxi = -vxi * 0.4f; }\n"
          + "  if (yi < 0.0f) { yi = 0.0f; vyi = -vyi * 0.4f; }\n"
          + "  if (yi >= (float) height) { yi = (float) height - 0.01f; vyi = -vyi * 0.4f; }\n"
          + "  px[i] = xi; py[i] = yi; vx[i] = vxi; vy[i] = vyi;\n"
          + "}\n";

  private final int maxParticles;
  private long context;
  private long queue;
  private long program;
  private long densityKernel;
  private long forceKernel;
  private long integrateKernel;
  private long bPx, bPy, bVx, bVy, bFx, bFy, bDensity, bPressure, bPhase;
  private long bNbStart, bNbIdx;

  private SphGpu(int maxParticles, int maxNeighbors) {
    this.maxParticles = maxParticles;
    this.openedMaxNeighbors = maxNeighbors;
  }

  // ------------------------------------------------------------ availability

  private static String availability;
  private static boolean probed;

  /**
   * Diagnostic message if OpenCL is unavailable, or null when the seam works.
   * Never throws; cached after the first call. Runs the full open()+step()
   * smoke in a child JVM (SphGpuProbe) because a broken driver can crash the
   * JVM at the native level.
   */
  public static synchronized String availabilityMessage() {
    if (!probed) {
      probed = true;
      availability = probeIsolated();
    }
    return availability;
  }

  public static boolean isAvailable() {
    return availabilityMessage() == null;
  }

  private static String probeIsolated() {
    String javaExe = System.getProperty("java.home") + File.separator + "bin"
        + File.separator + "java";
    try {
      ProcessBuilder pb = new ProcessBuilder(javaExe,
          "-XX:ErrorFile=" + new File(System.getProperty("java.io.tmpdir"),
              "jw_sph_probe_hs_err.log").getAbsolutePath(),
          "-cp", System.getProperty("java.class.path"),
          "org.jwildfire.ca.fluid.SphGpuProbe");
      pb.redirectErrorStream(true);
      Process proc = pb.start();
      if (!proc.waitFor(30, TimeUnit.SECONDS)) {
        proc.destroyForcibly();
        return "OpenCL unavailable: isolated SPH probe timed out after 30s";
      }
      StringBuilder out = new StringBuilder();
      try (BufferedReader r = new BufferedReader(
          new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = r.readLine()) != null) {
          out.append(line).append('\n');
        }
      }
      String text = out.toString().trim();
      if (proc.exitValue() == 0 && text.contains("OPENCL_OK")) {
        return null;
      }
      return "OpenCL unavailable (isolated SPH probe exit " + proc.exitValue() + "): "
          + (text.isEmpty() ? "no output - driver-level crash likely" : text);
    } catch (Throwable t) {
      return "OpenCL unavailable: " + t;
    }
  }

  // ----------------------------------------------------------------- lifecycle

  /**
   * Opens the seam for up to maxParticles particles and maxNeighbors total
   * neighbor entries. Throws with a diagnostic on any failure.
   */
  public static SphGpu open(int maxParticles, int maxNeighbors) {
    if (maxParticles <= 0 || maxNeighbors <= 0) {
      throw new IllegalArgumentException("bad size " + maxParticles + " / " + maxNeighbors);
    }
    SphGpu gpu = new SphGpu(maxParticles, maxNeighbors);
    try (MemoryStack stack = MemoryStack.stackPush()) {
      IntBuffer err = stack.ints(0);
      PointerBuffer platforms = stack.mallocPointer(1);
      CL10.clGetPlatformIDs(platforms, (IntBuffer) null);
      if (platforms.get(0) == 0) {
        throw new IllegalStateException("no OpenCL platform");
      }
      PointerBuffer devices = stack.mallocPointer(1);
      int rc = CL10.clGetDeviceIDs(platforms.get(0), CL10.CL_DEVICE_TYPE_GPU, devices, (IntBuffer) null);
      if (rc != CL10.CL_SUCCESS || devices.get(0) == 0) {
        rc = CL10.clGetDeviceIDs(platforms.get(0), CL10.CL_DEVICE_TYPE_ALL, devices, (IntBuffer) null);
        if (rc != CL10.CL_SUCCESS || devices.get(0) == 0) {
          throw new IllegalStateException("no OpenCL device (rc=" + rc + ")");
        }
      }
      gpu.context = CL10.clCreateContext((PointerBuffer) null, devices, null, 0L, err);
      check(err, "clCreateContext");
      gpu.queue = CL10.clCreateCommandQueue(gpu.context, devices.get(0), 0, err);
      check(err, "clCreateCommandQueue");
      gpu.program = CL10.clCreateProgramWithSource(gpu.context, KERNEL_SRC, err);
      check(err, "clCreateProgramWithSource");
      int buildRc = CL10.clBuildProgram(gpu.program, devices, "", null, 0L);
      if (buildRc != CL10.CL_SUCCESS) {
        throw new IllegalStateException("clBuildProgram failed rc=" + buildRc);
      }
      gpu.densityKernel = CL10.clCreateKernel(gpu.program, "sph_density", err);
      check(err, "clCreateKernel sph_density");
      gpu.forceKernel = CL10.clCreateKernel(gpu.program, "sph_force", err);
      check(err, "clCreateKernel sph_force");
      gpu.integrateKernel = CL10.clCreateKernel(gpu.program, "sph_integrate", err);
      check(err, "clCreateKernel sph_integrate");

      int n = maxParticles;
      gpu.bPx = floatBuf(gpu.context, n, err);
      gpu.bPy = floatBuf(gpu.context, n, err);
      gpu.bVx = floatBuf(gpu.context, n, err);
      gpu.bVy = floatBuf(gpu.context, n, err);
      gpu.bFx = floatBuf(gpu.context, n, err);
      gpu.bFy = floatBuf(gpu.context, n, err);
      gpu.bDensity = floatBuf(gpu.context, n, err);
      gpu.bPressure = floatBuf(gpu.context, n, err);
      gpu.bPhase = intBuf(gpu.context, n, err);
      gpu.bNbStart = intBuf(gpu.context, n + 1, err);
      gpu.bNbIdx = intBuf(gpu.context, maxNeighbors, err);
    }
    return gpu;
  }

  private static long floatBuf(long context, int len, IntBuffer err) {
    FloatBuffer zeros = BufferUtils.createFloatBuffer(len); // JVM-zeroed
    long b = CL10.clCreateBuffer(context,
        CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, zeros, err);
    check(err, "clCreateBuffer");
    return b;
  }

  private static long intBuf(long context, int len, IntBuffer err) {
    IntBuffer zeros = BufferUtils.createIntBuffer(len);
    long b = CL10.clCreateBuffer(context,
        CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, zeros, err);
    check(err, "clCreateBuffer");
    return b;
  }

  private static void check(IntBuffer err, String what) {
    if (err.get(0) != CL10.CL_SUCCESS) {
      throw new IllegalStateException(what + " failed rc=" + err.get(0));
    }
  }

  // --------------------------------------------------------------------- state

  /**
   * Uploads the full particle state plus the CSR neighbor lists built by the
   * engine's own spatial hash (order = the CPU's iteration order; see class
   * javadoc for why the lists are not built on the GPU).
   */
  public void upload(float[] px, float[] py, float[] vx, float[] vy,
      int[] phase, int[] neighborStart, int[] neighborIdx) {
    requireLen(px, maxParticles, "px");
    requireLen(py, maxParticles, "py");
    requireLen(vx, maxParticles, "vx");
    requireLen(vy, maxParticles, "vy");
    requireLen(phase, maxParticles, "phase");
    if (neighborStart == null || neighborStart.length != maxParticles + 1) {
      throw new IllegalArgumentException("expected neighborStart[" + (maxParticles + 1) + "]");
    }
    if (neighborIdx == null || neighborStart[maxParticles] > maxNeighbors()) {
      throw new IllegalArgumentException("neighbor list overflows the opened capacity");
    }
    writeFloats(bPx, px);
    writeFloats(bPy, py);
    writeFloats(bVx, vx);
    writeFloats(bVy, vy);
    writeInts(bPhase, phase);
    writeInts(bNbStart, neighborStart);
    writeInts(bNbIdx, neighborIdx);
  }

  private int openedMaxNeighbors; // set at open(); the upload capacity check reads it

  private int maxNeighbors() {
    return openedMaxNeighbors;
  }

  /** One full step: density -> force -> integrate, semantics match the CPU step(). */
  public void step(float h, float mixing, float gravity, float dt,
      float st0, float st1, float rd0, float rd1, float v0, float v1) {
    int n = maxParticles;
    try (MemoryStack stack = MemoryStack.stackPush()) {
      CL10.clSetKernelArg(densityKernel, 0, bPx);
      CL10.clSetKernelArg(densityKernel, 1, bPy);
      CL10.clSetKernelArg(densityKernel, 2, bPhase);
      CL10.clSetKernelArg(densityKernel, 3, bDensity);
      CL10.clSetKernelArg(densityKernel, 4, bPressure);
      CL10.clSetKernelArg(densityKernel, 5, bNbStart);
      CL10.clSetKernelArg(densityKernel, 6, bNbIdx);
      CL10.clSetKernelArg(densityKernel, 7, stack.floats(h));
      CL10.clSetKernelArg(densityKernel, 8, stack.floats(st0));
      CL10.clSetKernelArg(densityKernel, 9, stack.floats(st1));
      CL10.clSetKernelArg(densityKernel, 10, stack.floats(rd0));
      CL10.clSetKernelArg(densityKernel, 11, stack.floats(rd1));
      enqueue(densityKernel, n, "density");

      CL10.clSetKernelArg(forceKernel, 0, bPx);
      CL10.clSetKernelArg(forceKernel, 1, bPy);
      CL10.clSetKernelArg(forceKernel, 2, bVx);
      CL10.clSetKernelArg(forceKernel, 3, bVy);
      CL10.clSetKernelArg(forceKernel, 4, bDensity);
      CL10.clSetKernelArg(forceKernel, 5, bPressure);
      CL10.clSetKernelArg(forceKernel, 6, bPhase);
      CL10.clSetKernelArg(forceKernel, 7, bFx);
      CL10.clSetKernelArg(forceKernel, 8, bFy);
      CL10.clSetKernelArg(forceKernel, 9, bNbStart);
      CL10.clSetKernelArg(forceKernel, 10, bNbIdx);
      CL10.clSetKernelArg(forceKernel, 11, stack.floats(h));
      CL10.clSetKernelArg(forceKernel, 12, stack.floats(mixing));
      CL10.clSetKernelArg(forceKernel, 13, stack.floats(gravity));
      CL10.clSetKernelArg(forceKernel, 14, stack.floats(v0));
      CL10.clSetKernelArg(forceKernel, 15, stack.floats(v1));
      enqueue(forceKernel, n, "force");

      CL10.clSetKernelArg(integrateKernel, 0, bPx);
      CL10.clSetKernelArg(integrateKernel, 1, bPy);
      CL10.clSetKernelArg(integrateKernel, 2, bVx);
      CL10.clSetKernelArg(integrateKernel, 3, bVy);
      CL10.clSetKernelArg(integrateKernel, 4, bFx);
      CL10.clSetKernelArg(integrateKernel, 5, bFy);
      CL10.clSetKernelArg(integrateKernel, 6, bDensity);
      CL10.clSetKernelArg(integrateKernel, 7, stack.floats(dt));
      CL10.clSetKernelArg(integrateKernel, 8, stack.ints(widthArg));
      CL10.clSetKernelArg(integrateKernel, 9, stack.ints(heightArg));
      enqueue(integrateKernel, n, "integrate");

      CL10.clFinish(queue);
    }
  }

  /** Wall box for the integrate kernel (the engine's width/height in pixels). */
  private int widthArg;
  private int heightArg;

  public void setBounds(int width, int height) {
    this.widthArg = width;
    this.heightArg = height;
  }

  private void enqueue(long kernel, int n, String what) {
    try (MemoryStack stack = MemoryStack.stackPush()) {
      int rc = CL10.clEnqueueNDRangeKernel(queue, kernel, 1, null,
          stack.pointers(n), null, null, null);
      if (rc != CL10.CL_SUCCESS) {
        throw new IllegalStateException("clEnqueueNDRangeKernel " + what + " failed rc=" + rc);
      }
    }
  }

  /** Downloads the integrated particle state into the caller's arrays. */
  public void download(float[] px, float[] py, float[] vx, float[] vy,
      float[] density, float[] pressure) {
    requireLen(px, maxParticles, "px");
    requireLen(py, maxParticles, "py");
    requireLen(vx, maxParticles, "vx");
    requireLen(vy, maxParticles, "vy");
    requireLen(density, maxParticles, "density");
    requireLen(pressure, maxParticles, "pressure");
    readFloats(bPx, px);
    readFloats(bPy, py);
    readFloats(bVx, vx);
    readFloats(bVy, vy);
    readFloats(bDensity, density);
    readFloats(bPressure, pressure);
  }

  private void writeFloats(long buffer, float[] data) {
    FloatBuffer buf = BufferUtils.createFloatBuffer(data.length).put(data).flip();
    int rc = CL10.clEnqueueWriteBuffer(queue, buffer, true, 0, buf, null, null);
    if (rc != CL10.CL_SUCCESS) {
      throw new IllegalStateException("clEnqueueWriteBuffer failed rc=" + rc);
    }
  }

  private void writeInts(long buffer, int[] data) {
    IntBuffer buf = BufferUtils.createIntBuffer(data.length).put(data).flip();
    int rc = CL10.clEnqueueWriteBuffer(queue, buffer, true, 0, buf, null, null);
    if (rc != CL10.CL_SUCCESS) {
      throw new IllegalStateException("clEnqueueWriteBuffer failed rc=" + rc);
    }
  }

  private void readFloats(long buffer, float[] out) {
    FloatBuffer buf = BufferUtils.createFloatBuffer(out.length);
    int rc = CL10.clEnqueueReadBuffer(queue, buffer, true, 0, buf, null, null);
    if (rc != CL10.CL_SUCCESS) {
      throw new IllegalStateException("clEnqueueReadBuffer failed rc=" + rc);
    }
    buf.get(out);
  }

  private static void requireLen(float[] a, int len, String what) {
    if (a == null || a.length != len) {
      throw new IllegalArgumentException("expected " + what + "[" + len + "]");
    }
  }

  private static void requireLen(int[] a, int len, String what) {
    if (a == null || a.length != len) {
      throw new IllegalArgumentException("expected " + what + "[" + len + "]");
    }
  }

  @Override
  public void close() {
    releaseKernel(densityKernel);
    densityKernel = 0;
    releaseKernel(forceKernel);
    forceKernel = 0;
    releaseKernel(integrateKernel);
    integrateKernel = 0;
    releaseBuffer(bPx);
    bPx = 0;
    releaseBuffer(bPy);
    bPy = 0;
    releaseBuffer(bVx);
    bVx = 0;
    releaseBuffer(bVy);
    bVy = 0;
    releaseBuffer(bFx);
    bFx = 0;
    releaseBuffer(bFy);
    bFy = 0;
    releaseBuffer(bDensity);
    bDensity = 0;
    releaseBuffer(bPressure);
    bPressure = 0;
    releaseBuffer(bPhase);
    bPhase = 0;
    releaseBuffer(bNbStart);
    bNbStart = 0;
    releaseBuffer(bNbIdx);
    bNbIdx = 0;
    if (program != 0) {
      CL10.clReleaseProgram(program);
      program = 0;
    }
    if (queue != 0) {
      CL10.clReleaseCommandQueue(queue);
      queue = 0;
    }
    if (context != 0) {
      CL10.clReleaseContext(context);
      context = 0;
    }
  }

  private static void releaseKernel(long k) {
    if (k != 0) {
      CL10.clReleaseKernel(k);
    }
  }

  private static void releaseBuffer(long b) {
    if (b != 0) {
      CL10.clReleaseMemObject(b);
    }
  }
}
