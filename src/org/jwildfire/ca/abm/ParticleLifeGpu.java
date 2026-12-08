package org.jwildfire.ca.abm;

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
 * Opt-in OpenCL accelerator for the 2D particle-life pairwise force step.
 * The kernel implements the exact {@link ParticleLifeEngine} accumulate()
 * math (toroidal delta, radius cutoff, beta shape, matrix scaling), so its
 * output is interchangeable with the CPU baseline.
 *
 * Graceful degradation (same contract as the FFM native bridges): the probe
 * never throws - on a machine without an OpenCL platform or with any build /
 * device failure it reports unavailability with a diagnostic and callers
 * stay on the CPU path. OpenCL drivers can also hard-crash the JVM (native
 * access violation - e.g. nvopencl64.dll on some NVIDIA driver stacks),
 * which no catch clause can contain, so the probe runs in an isolated child
 * JVM and reports any crash, hang or error as unavailability.
 */
public final class ParticleLifeGpu implements AutoCloseable {

  private static final String KERNEL_SRC =
      "__kernel void particle_forces(\n"
          + "    __global const float* x, __global const float* y, __global const int* type,\n"
          + "    __global const float* matrix, int n, int numTypes,\n"
          + "    float width, float height, float radius, float beta, float maxForce,\n"
          + "    __global float* fx, __global float* fy) {\n"
          + "  int i = get_global_id(0);\n"
          + "  if (i >= n) return;\n"
          + "  float xi = x[i], yi = y[i];\n"
          + "  int ti = type[i];\n"
          + "  float sumx = 0.0f, sumy = 0.0f;\n"
          + "  float r2 = radius * radius;\n"
          + "  for (int j = 0; j < n; j++) {\n"
          + "    if (j == i) continue;\n"
          + "    float dx = x[j] - xi;\n"
          + "    float dy = y[j] - yi;\n"
          + "    if (dx > width * 0.5f) dx -= width;\n"
          + "    if (dx < -width * 0.5f) dx += width;\n"
          + "    if (dy > height * 0.5f) dy -= height;\n"
          + "    if (dy < -height * 0.5f) dy += height;\n"
          + "    float dist2 = dx * dx + dy * dy;\n"
          + "    if (dist2 >= r2 || dist2 == 0.0f) continue;\n"
          + "    float dist = sqrt(dist2);\n"
          + "    float d = dist / radius;\n"
          + "    float shape = d < beta ? d / beta - 1.0f : 1.0f - (d - beta) / (1.0f - beta);\n"
          + "    float strength = maxForce * matrix[ti * numTypes + type[j]] * shape;\n"
          + "    sumx += strength * dx / dist;\n"
          + "    sumy += strength * dy / dist;\n"
          + "  }\n"
          + "  fx[i] = sumx;\n"
          + "  fy[i] = sumy;\n"
          + "}\n";

  private long context;
  private long queue;
  private long program;
  private long kernel;

  private ParticleLifeGpu() {
  }

  // ------------------------------------------------------------ availability

  private static String availability;
  private static boolean probed;

  /**
   * Diagnostic message if OpenCL is unavailable, or null when the seam works.
   * Never throws; the result is cached after the first call.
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

  /**
   * Crash-isolated probe: runs the full open()+forces() smoke pass in a child
   * JVM ({@link ParticleLifeGpuProbe}). A broken OpenCL driver can hard-crash
   * the JVM with a native access violation that no catch clause can contain,
   * so any child crash, timeout or error is reported as unavailability and
   * callers stay on the CPU path.
   */
  private static String probeIsolated() {
    String javaExe = System.getProperty("java.home") + File.separator + "bin"
        + File.separator + "java";
    try {
      ProcessBuilder pb = new ProcessBuilder(javaExe,
          "-XX:ErrorFile=" + new File(System.getProperty("java.io.tmpdir"),
              "jw_opencl_probe_hs_err.log").getAbsolutePath(),
          "-cp", System.getProperty("java.class.path"),
          "org.jwildfire.ca.abm.ParticleLifeGpuProbe");
      pb.redirectErrorStream(true);
      Process proc = pb.start();
      if (!proc.waitFor(30, TimeUnit.SECONDS)) {
        proc.destroyForcibly();
        return "OpenCL unavailable: isolated probe timed out after 30s";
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
      return "OpenCL unavailable (isolated probe exit " + proc.exitValue() + "): "
          + (text.isEmpty() ? "no output - driver-level crash likely" : text);
    } catch (Throwable t) {
      return "OpenCL unavailable: " + t;
    }
  }

  /** Opens the seam. Throws with a diagnostic on any failure. */
  public static ParticleLifeGpu open() {
    ParticleLifeGpu gpu = new ParticleLifeGpu();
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
      gpu.kernel = CL10.clCreateKernel(gpu.program, "particle_forces", err);
      check(err, "clCreateKernel");
    }
    return gpu;
  }

  private static void check(IntBuffer err, String what) {
    if (err.get(0) != CL10.CL_SUCCESS) {
      throw new IllegalStateException(what + " failed rc=" + err.get(0));
    }
  }

  // -------------------------------------------------------------- force pass

  /**
   * GPU force pass: returns [fx0, fy0, fx1, fy1, ...] for n particles.
   * Semantics match {@link ParticleLifeEngine}'s accumulate() exactly.
   */
  public float[] forces(float[] x, float[] y, int[] type, int numTypes, float[] matrix,
      float width, float height, float radius, float beta, float maxForce) {
    int n = x.length;
    float[] out = new float[2 * n];
    if (n == 0) {
      return out;
    }
    try (MemoryStack stack = MemoryStack.stackPush()) {
      IntBuffer err = stack.ints(0);
      FloatBuffer xBuf = BufferUtils.createFloatBuffer(n).put(x).flip();
      FloatBuffer yBuf = BufferUtils.createFloatBuffer(n).put(y).flip();
      IntBuffer tBuf = BufferUtils.createIntBuffer(n).put(type).flip();
      FloatBuffer mBuf = BufferUtils.createFloatBuffer(numTypes * numTypes).put(matrix).flip();
      FloatBuffer fxBuf = BufferUtils.createFloatBuffer(n);
      FloatBuffer fyBuf = BufferUtils.createFloatBuffer(n);

      long bx = CL10.clCreateBuffer(context, CL10.CL_MEM_READ_ONLY | CL10.CL_MEM_COPY_HOST_PTR, xBuf, err);
      check(err, "clCreateBuffer x");
      long by = CL10.clCreateBuffer(context, CL10.CL_MEM_READ_ONLY | CL10.CL_MEM_COPY_HOST_PTR, yBuf, err);
      check(err, "clCreateBuffer y");
      long bt = CL10.clCreateBuffer(context, CL10.CL_MEM_READ_ONLY | CL10.CL_MEM_COPY_HOST_PTR, tBuf, err);
      check(err, "clCreateBuffer type");
      long bm = CL10.clCreateBuffer(context, CL10.CL_MEM_READ_ONLY | CL10.CL_MEM_COPY_HOST_PTR, mBuf, err);
      check(err, "clCreateBuffer matrix");
      long bfx = CL10.clCreateBuffer(context, CL10.CL_MEM_WRITE_ONLY, (long) n * 4, err);
      check(err, "clCreateBuffer fx");
      long bfy = CL10.clCreateBuffer(context, CL10.CL_MEM_WRITE_ONLY, (long) n * 4, err);
      check(err, "clCreateBuffer fy");
      try {
        CL10.clSetKernelArg(kernel, 0, bx);
        CL10.clSetKernelArg(kernel, 1, by);
        CL10.clSetKernelArg(kernel, 2, bt);
        CL10.clSetKernelArg(kernel, 3, bm);
        CL10.clSetKernelArg(kernel, 4, stack.ints(n));
        CL10.clSetKernelArg(kernel, 5, stack.ints(numTypes));
        CL10.clSetKernelArg(kernel, 6, stack.floats(width));
        CL10.clSetKernelArg(kernel, 7, stack.floats(height));
        CL10.clSetKernelArg(kernel, 8, stack.floats(radius));
        CL10.clSetKernelArg(kernel, 9, stack.floats(beta));
        CL10.clSetKernelArg(kernel, 10, stack.floats(maxForce));
        CL10.clSetKernelArg(kernel, 11, bfx);
        CL10.clSetKernelArg(kernel, 12, bfy);
        int rc = CL10.clEnqueueNDRangeKernel(queue, kernel, 1, null, stack.pointers(n), null, null, null);
        if (rc != CL10.CL_SUCCESS) {
          throw new IllegalStateException("clEnqueueNDRangeKernel failed rc=" + rc);
        }
        CL10.clEnqueueReadBuffer(queue, bfx, true, 0, fxBuf, null, null);
        CL10.clEnqueueReadBuffer(queue, bfy, true, 0, fyBuf, null, null);
        CL10.clFinish(queue);
        fxBuf.get(out, 0, n);
        fyBuf.get(out, n, n);
      } finally {
        CL10.clReleaseMemObject(bx);
        CL10.clReleaseMemObject(by);
        CL10.clReleaseMemObject(bt);
        CL10.clReleaseMemObject(bm);
        CL10.clReleaseMemObject(bfx);
        CL10.clReleaseMemObject(bfy);
      }
    }
    // Interleave: out[2i] = fx, out[2i+1] = fy (read buffers held halves).
    float[] interleaved = new float[2 * n];
    for (int i = 0; i < n; i++) {
      interleaved[2 * i] = out[i];
      interleaved[2 * i + 1] = out[n + i];
    }
    return interleaved;
  }

  @Override
  public void close() {
    if (kernel != 0) {
      CL10.clReleaseKernel(kernel);
      kernel = 0;
    }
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
}
