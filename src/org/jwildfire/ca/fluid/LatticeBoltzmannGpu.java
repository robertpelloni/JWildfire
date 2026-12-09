package org.jwildfire.ca.fluid;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import org.lwjgl.BufferUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.CL10;
import org.lwjgl.system.MemoryStack;

/**
 * Opt-in OpenCL accelerator for {@link LatticeBoltzmannEngine} (the GPU
 * compute entry's remaining slice: "LBM/SPH kernels"). The two kernels
 * mirror the CPU {@code step()} exactly:
 *
 * <ul>
 * <li>{@code lbm_stream} reproduces the streaming & bounce-back pass as a
 * gather, including the CPU loop's LAST-WRITER-WINS semantics when a bounce
 * and a stream target the same slot, and the stale-slot propagation (a slot
 * no writer touches keeps its previous value - the CPU buffer-swap artifact,
 * replicated bit-for-bit on purpose so parity is real);</li>
 * <li>{@code lbm_collide} reproduces the collision pass (rho/u accumulation
 * in direction order, inlet override at x==0, per-direction equilibrium) and
 * writes the swapped buffer, exactly like the CPU's copy-then-collide.</li>
 * </ul>
 *
 * <p>Crash contract (the {@code ParticleLifeGpu} pattern): a broken OpenCL
 * driver can hard-crash the JVM with a native access violation no catch
 * clause can contain, so {@link #availabilityMessage()} runs a full smoke
 * pass in a child JVM ({@link LatticeBoltzmannGpuProbe}) and reports
 * unavailability instead of throwing. The engine keeps its CPU path as the
 * authoritative fallback.</p>
 */
public final class LatticeBoltzmannGpu implements AutoCloseable {

  private static final String KERNEL_SRC =
      "__constant int ex[9] = {0, 1, 0, -1, 0, 1, -1, -1, 1};\n"
          + "__constant int ey[9] = {0, 0, 1, 0, -1, 1, 1, -1, -1};\n"
          + "__constant float w[9] = {4/9.0f, 1/9.0f, 1/9.0f, 1/9.0f, 1/9.0f,"
          + " 1/36.0f, 1/36.0f, 1/36.0f, 1/36.0f};\n"
          + "inline int opposite(int i) {\n"
          + "  switch (i) {\n"
          + "    case 1: return 3; case 3: return 1;\n"
          + "    case 2: return 4; case 4: return 2;\n"
          + "    case 5: return 7; case 7: return 5;\n"
          + "    case 6: return 8; case 8: return 6;\n"
          + "    default: return 0;\n"
          + "  }\n"
          + "}\n"
          // Gather form of the CPU's scatter loop. For slot (ip,x,y):
          // - the streamer (x-ex[ip], y-ey[ip], ip) writes iff its target
          //   (x,y) is fluid; - the bounce (x,y,opposite(ip)) writes iff the
          // target of (x,y,opposite(ip)) is solid;
          // - when both write, the CPU's nested x,y,i order decides: the
          //   later visit index (x*height+y)*9+dir wins;
          // - when neither writes, the old value survives (CPU artifact).
          + "__kernel void lbm_stream(__global const float* f, __global float* fNext,\n"
          + "    __global const uchar* solid, int width, int height) {\n"
          + "  int gid = get_global_id(0);\n"
          + "  int n = width * height;\n"
          + "  if (gid >= n) return;\n"
          + "  int x = gid / height;\n"
          + "  int y = gid - x * height;\n"
          + "  int hereSolid = solid[x * height + y];\n"
          + "  for (int ip = 0; ip < 9; ip++) {\n"
          + "    int sx = (x - ex[ip] + width) % width;\n"
          + "    int sy = (y - ey[ip] + height) % height;\n"
          + "    int streamIdx = (sx * height + sy) * 9 + ip;\n"
          + "    int streamOn = hereSolid ? 0 : 1;\n"
          + "    float streamVal = f[streamIdx];\n"
          + "    int j = opposite(ip);\n"
          + "    int nx = (x + ex[j] + width) % width;\n"
          + "    int ny = (y + ey[j] + height) % height;\n"
          + "    int bounceIdx = (x * height + y) * 9 + j;\n"
          + "    int bounceOn = solid[nx * height + ny] ? 1 : 0;\n"
          + "    float bounceVal = f[bounceIdx];\n"
          + "    float value;\n"
          + "    if (streamOn && bounceOn) {\n"
          + "      value = (bounceIdx > streamIdx) ? bounceVal : streamVal;\n"
          + "    } else if (streamOn) {\n"
          + "      value = streamVal;\n"
          + "    } else if (bounceOn) {\n"
          + "      value = bounceVal;\n"
          + "    } else {\n"
          + "      value = fNext[(ip * width + x) * height + y];\n"
          + "    }\n"
          + "    fNext[(ip * width + x) * height + y] = value;\n"
          + "  }\n"
          + "}\n"
          // Collision + buffer swap: reads fNext, writes f (the CPU copies
          // fNext->f then relaxes in place; solid cells copy through).
          + "__kernel void lbm_collide(__global const float* fNext, __global float* f,\n"
          + "    __global const uchar* solid, int width, int height,\n"
          + "    float omega, float uInlet) {\n"
          + "  int gid = get_global_id(0);\n"
          + "  int n = width * height;\n"
          + "  if (gid >= n) return;\n"
          + "  int x = gid / height;\n"
          + "  int y = gid - x * height;\n"
          + "  if (solid[x * height + y]) {\n"
          + "    for (int i = 0; i < 9; i++) {\n"
          + "      f[(i * width + x) * height + y] = fNext[(i * width + x) * height + y];\n"
          + "    }\n"
          + "    return;\n"
          + "  }\n"
          + "  float rho = 0;\n"
          + "  float ux = 0;\n"
          + "  float uy = 0;\n"
          + "  for (int i = 0; i < 9; i++) {\n"
          + "    float fi = fNext[(i * width + x) * height + y];\n"
          + "    rho += fi;\n"
          + "    ux += fi * ex[i];\n"
          + "    uy += fi * ey[i];\n"
          + "  }\n"
          + "  ux /= rho;\n"
          + "  uy /= rho;\n"
          + "  if (x == 0) {\n"
          + "    ux = uInlet;\n"
          + "    uy = 0;\n"
          + "    rho = 1.0f;\n"
          + "  }\n"
          + "  for (int i = 0; i < 9; i++) {\n"
          + "    float fi = fNext[(i * width + x) * height + y];\n"
          + "    float u_dot_e = ux * ex[i] + uy * ey[i];\n"
          + "    float u_sq = ux * ux + uy * uy;\n"
          + "    float feq = w[i] * rho * (1 + 3 * u_dot_e + 4.5f * u_dot_e * u_dot_e - 1.5f * u_sq);\n"
          + "    f[(i * width + x) * height + y] = fi + omega * (feq - fi);\n"
          + "  }\n"
          + "}\n";

  private final int width;
  private final int height;
  private long context;
  private long queue;
  private long program;
  private long streamKernel;
  private long collideKernel;
  private long bF;
  private long bNext;
  private long bSolid;

  private LatticeBoltzmannGpu(int width, int height) {
    this.width = width;
    this.height = height;
  }

  // ------------------------------------------------------------ availability

  private static String availability;
  private static boolean probed;

  /**
   * Diagnostic message if OpenCL is unavailable, or null when the seam works.
   * Never throws; the result is cached after the first call. Runs the full
   * open()+step() smoke in a child JVM (LatticeBoltzmannGpuProbe) because a
   * broken driver can crash the JVM at the native level.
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
              "jw_lbm_probe_hs_err.log").getAbsolutePath(),
          "-cp", System.getProperty("java.class.path"),
          "org.jwildfire.ca.fluid.LatticeBoltzmannGpuProbe");
      pb.redirectErrorStream(true);
      Process proc = pb.start();
      if (!proc.waitFor(30, TimeUnit.SECONDS)) {
        proc.destroyForcibly();
        return "OpenCL unavailable: isolated LBM probe timed out after 30s";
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
      return "OpenCL unavailable (isolated LBM probe exit " + proc.exitValue() + "): "
          + (text.isEmpty() ? "no output - driver-level crash likely" : text);
    } catch (Throwable t) {
      return "OpenCL unavailable: " + t;
    }
  }

  // ----------------------------------------------------------------- lifecycle

  /** Opens the seam. Throws with a diagnostic on any failure. */
  public static LatticeBoltzmannGpu open(int width, int height) {
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("bad size " + width + "x" + height);
    }
    LatticeBoltzmannGpu gpu = new LatticeBoltzmannGpu(width, height);
    int n = width * height;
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
      gpu.streamKernel = CL10.clCreateKernel(gpu.program, "lbm_stream", err);
      check(err, "clCreateKernel lbm_stream");
      gpu.collideKernel = CL10.clCreateKernel(gpu.program, "lbm_collide", err);
      check(err, "clCreateKernel lbm_collide");

      FloatBuffer zeros = BufferUtils.createFloatBuffer(9 * n); // JVM-zeroed
      ByteBuffer solidZeros = BufferUtils.createByteBuffer(n);
      gpu.bF = CL10.clCreateBuffer(gpu.context,
          CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, zeros, err);
      check(err, "clCreateBuffer f");
      gpu.bNext = CL10.clCreateBuffer(gpu.context,
          CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, zeros, err);
      check(err, "clCreateBuffer fNext");
      gpu.bSolid = CL10.clCreateBuffer(gpu.context,
          CL10.CL_MEM_READ_ONLY | CL10.CL_MEM_COPY_HOST_PTR, solidZeros, err);
      check(err, "clCreateBuffer solid");
    }
    return gpu;
  }

  private static void check(IntBuffer err, String what) {
    if (err.get(0) != CL10.CL_SUCCESS) {
      throw new IllegalStateException(what + " failed rc=" + err.get(0));
    }
  }

  // --------------------------------------------------------------------- state

  /** Uploads the distribution function [9][width][height] (fNext stays zeroed). */
  public void upload(float[][][] f) {
    float[] flat = flatten(f);
    try (MemoryStack stack = MemoryStack.stackPush()) {
      FloatBuffer buf = BufferUtils.createFloatBuffer(flat.length).put(flat).flip();
      int rc = CL10.clEnqueueWriteBuffer(queue, bF, true, 0, buf, null, null);
      if (rc != CL10.CL_SUCCESS) {
        throw new IllegalStateException("clEnqueueWriteBuffer f failed rc=" + rc);
      }
    }
  }

  /** Downloads the distribution function [9][width][height]. */
  public float[][][] download() {
    float[] flat = new float[9 * width * height];
    try (MemoryStack stack = MemoryStack.stackPush()) {
      FloatBuffer buf = BufferUtils.createFloatBuffer(flat.length);
      int rc = CL10.clEnqueueReadBuffer(queue, bF, true, 0, buf, null, null);
      if (rc != CL10.CL_SUCCESS) {
        throw new IllegalStateException("clEnqueueReadBuffer f failed rc=" + rc);
      }
      buf.get(flat);
    }
    float[][][] out = new float[9][width][height];
    for (int i = 0; i < 9; i++) {
      for (int x = 0; x < width; x++) {
        for (int y = 0; y < height; y++) {
          out[i][x][y] = flat[(i * width + x) * height + y];
        }
      }
    }
    return out;
  }

  /** Uploads the obstacle mask [width][height] (true = solid). */
  public void setSolid(boolean[][] solid) {
    ByteBuffer buf = BufferUtils.createByteBuffer(width * height);
    for (int x = 0; x < width; x++) {
      for (int y = 0; y < height; y++) {
        buf.put((byte) (solid[x][y] ? 1 : 0));
      }
    }
    buf.flip();
    int rc = CL10.clEnqueueWriteBuffer(queue, bSolid, true, 0, buf, null, null);
    if (rc != CL10.CL_SUCCESS) {
      throw new IllegalStateException("clEnqueueWriteBuffer solid failed rc=" + rc);
    }
  }

  /** One full step (stream + collide), semantics match the CPU step() exactly. */
  public void step(float omega, float uInlet) {
    int n = width * height;
    try (MemoryStack stack = MemoryStack.stackPush()) {
      CL10.clSetKernelArg(streamKernel, 0, bF);
      CL10.clSetKernelArg(streamKernel, 1, bNext);
      CL10.clSetKernelArg(streamKernel, 2, bSolid);
      CL10.clSetKernelArg(streamKernel, 3, stack.ints(width));
      CL10.clSetKernelArg(streamKernel, 4, stack.ints(height));
      int rc = CL10.clEnqueueNDRangeKernel(queue, streamKernel, 1, null,
          stack.pointers(n), null, null, null);
      if (rc != CL10.CL_SUCCESS) {
        throw new IllegalStateException("clEnqueueNDRangeKernel stream failed rc=" + rc);
      }
      CL10.clSetKernelArg(collideKernel, 0, bNext);
      CL10.clSetKernelArg(collideKernel, 1, bF);
      CL10.clSetKernelArg(collideKernel, 2, bSolid);
      CL10.clSetKernelArg(collideKernel, 3, stack.ints(width));
      CL10.clSetKernelArg(collideKernel, 4, stack.ints(height));
      CL10.clSetKernelArg(collideKernel, 5, stack.floats(omega));
      CL10.clSetKernelArg(collideKernel, 6, stack.floats(uInlet));
      rc = CL10.clEnqueueNDRangeKernel(queue, collideKernel, 1, null,
          stack.pointers(n), null, null, null);
      if (rc != CL10.CL_SUCCESS) {
        throw new IllegalStateException("clEnqueueNDRangeKernel collide failed rc=" + rc);
      }
      CL10.clFinish(queue);
    }
  }

  private float[] flatten(float[][][] f) {
    if (f == null || f.length != 9) {
      throw new IllegalArgumentException("expected [9][" + width + "][" + height + "]");
    }
    float[] flat = new float[9 * width * height];
    for (int i = 0; i < 9; i++) {
      if (f[i] == null || f[i].length != width) {
        throw new IllegalArgumentException("expected [9][" + width + "][" + height + "]");
      }
      for (int x = 0; x < width; x++) {
        if (f[i][x] == null || f[i][x].length != height) {
          throw new IllegalArgumentException("expected [9][" + width + "][" + height + "]");
        }
        for (int y = 0; y < height; y++) {
          flat[(i * width + x) * height + y] = f[i][x][y];
        }
      }
    }
    return flat;
  }

  @Override
  public void close() {
    if (streamKernel != 0) {
      CL10.clReleaseKernel(streamKernel);
      streamKernel = 0;
    }
    if (collideKernel != 0) {
      CL10.clReleaseKernel(collideKernel);
      collideKernel = 0;
    }
    if (bF != 0) {
      CL10.clReleaseMemObject(bF);
      bF = 0;
    }
    if (bNext != 0) {
      CL10.clReleaseMemObject(bNext);
      bNext = 0;
    }
    if (bSolid != 0) {
      CL10.clReleaseMemObject(bSolid);
      bSolid = 0;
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
