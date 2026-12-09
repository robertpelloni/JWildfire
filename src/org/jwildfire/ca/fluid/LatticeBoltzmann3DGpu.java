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
 * Opt-in OpenCL accelerator for {@link LatticeBoltzmann3DEngine} — the 3D
 * (D3Q19) sibling of {@link LatticeBoltzmannGpu}. Three kernels reproduce the
 * CPU {@code step()} exactly, in the CPU's own order:
 *
 * <ol>
 * <li>{@code lbm_collide3d} — BGK collision + body force, in place on f,
 *     reading the macroscopic (rho, u) arrays the CPU computed at the end of
 *     the previous step, skipping solid cells;</li>
 * <li>{@code lbm_stream3d} — streaming with fullway bounce-back into the
 *     zero-filled next buffer. The CPU's scatter writes exactly one slot per
 *     (source, direction): a fluid slot's gather writer is either the stream
 *     from s = cell - e[d] (when s is in bounds and fluid) or the bounce at
 *     this cell for direction opp[d] (whose target IS that same s) — the two
 *     branches are complementary, so plain assignment is exact and no
 *     last-writer arbitration is needed (unlike the 2D kernel, which had to
 *     replicate the D2Q9 loop's ordering artifacts). Obstacle slots stay
 *     zero, matching the CPU's Arrays.fill + source-skip;</li>
 * <li>{@code lbm_macro3d} — macroscopic recompute in direction order
 *     (summation order identical to the CPU loop, so only FMA contraction
 *     can separate the results), solid cells overridden to rho=1, u=0.</li>
 * </ol>
 *
 * <p>Crash contract (the {@code ParticleLifeGpu} pattern): a broken OpenCL
 * driver can hard-crash the JVM with a native access violation no catch
 * clause can contain, so {@link #availabilityMessage()} runs a full smoke
 * pass in a child JVM ({@link LatticeBoltzmann3DGpuProbe}) and reports
 * unavailability instead of throwing. The engine keeps its CPU path as the
 * authoritative fallback.</p>
 */
public final class LatticeBoltzmann3DGpu implements AutoCloseable {

  private static final String KERNEL_SRC =
      // D3Q19 velocity set - must match LatticeBoltzmann3DEngine byte for byte.
      "__constant int ex[19] = {0, 1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0};\n"
          + "__constant int ey[19] = {0, 0, 0, 1, -1, 0, 0, 1, -1, -1, 1, 0, 0, 0, 0, 1, -1, 1, -1};\n"
          + "__constant int ez[19] = {0, 0, 0, 0, 0, 1, -1, 0, 0, 0, 0, 1, -1, -1, 1, 1, -1, -1, 1};\n"
          + "__constant int opp[19] = {0, 2, 1, 4, 3, 6, 5, 8, 7, 10, 9, 12, 11, 14, 13, 16, 15, 18, 17};\n"
          + "__constant float w[19] = {1/3.0f,\n"
          + " 1/18.0f, 1/18.0f, 1/18.0f, 1/18.0f, 1/18.0f, 1/18.0f,\n"
          + " 1/36.0f, 1/36.0f, 1/36.0f, 1/36.0f, 1/36.0f, 1/36.0f,\n"
          + " 1/36.0f, 1/36.0f, 1/36.0f, 1/36.0f, 1/36.0f, 1/36.0f};\n"
          // Cell layout matches the CPU index(): (z * height + y) * width + x,
          // populations interleaved as f[dir * n + cell].
          + "inline int cellAt(int x, int y, int z, int width, int height) {\n"
          + "  return (z * height + y) * width + x;\n"
          + "}\n"
          // Collision in place on f (the CPU relaxes f[idx] with two sequential
          // adds; kept as two adds so any FMA contraction matches within
          // tolerance rather than reordering the arithmetic).
          + "__kernel void lbm_collide3d(__global float* f,\n"
          + "    __global const float* rho, __global const float* ux,\n"
          + "    __global const float* uy, __global const float* uz,\n"
          + "    __global const uchar* solid, int width, int height, int depth,\n"
          + "    float omega, float forceX) {\n"
          + "  int gid = get_global_id(0);\n"
          + "  int n = width * height * depth;\n"
          + "  if (gid >= n) return;\n"
          + "  if (solid[gid]) return; // CPU skips solid cells entirely\n"
          + "  float r = rho[gid];\n"
          + "  float vx = ux[gid];\n"
          + "  float vy = uy[gid];\n"
          + "  float vz = uz[gid];\n"
          + "  float u2 = vx * vx + vy * vy + vz * vz;\n"
          + "  for (int d = 0; d < 19; d++) {\n"
          + "    float cu = ex[d] * vx + ey[d] * vy + ez[d] * vz;\n"
          + "    float feq = w[d] * r * (1.0f + 3.0f * cu + 4.5f * cu * cu - 1.5f * u2);\n"
          + "    int idx = d * n + gid;\n"
          + "    float v = f[idx];\n"
          + "    v += omega * (feq - v);\n"
          + "    v += w[d] * 3.0f * forceX * ex[d];\n"
          + "    f[idx] = v;\n"
          + "  }\n"
          + "}\n"
          // Streaming + bounce-back as a gather over the zero-filled next
          // buffer. Complementary-branch exactness (no += races): see javadoc.
          + "__kernel void lbm_stream3d(__global const float* f, __global float* fNext,\n"
          + "    __global const uchar* solid, int width, int height, int depth) {\n"
          + "  int gid = get_global_id(0);\n"
          + "  int n = width * height * depth;\n"
          + "  if (gid >= n) return;\n"
          + "  int x = gid % width;\n"
          + "  int yz = gid / width;\n"
          + "  int y = yz % height;\n"
          + "  int z = yz / height;\n"
          + "  if (solid[gid]) {\n"
          + "    for (int d = 0; d < 19; d++) fNext[d * n + gid] = 0.0f;\n"
          + "    return;\n"
          + "  }\n"
          + "  for (int d = 0; d < 19; d++) {\n"
          + "    int sx = x - ex[d];\n"
          + "    int sy = y - ey[d];\n"
          + "    int sz = z - ez[d];\n"
          + "    int streamOk = (sx >= 0 && sx < width && sy >= 0 && sy < height\n"
          + "        && sz >= 0 && sz < depth && !solid[cellAt(sx, sy, sz, width, height)]);\n"
          + "    // s = cell - e[d] is BOTH the stream source and the bounce\n"
          + "    // target, so exactly one branch writes each slot: stream when s\n"
          + "    // is a valid fluid source, bounce otherwise (target OOB or solid).\n"
          + "    fNext[d * n + gid] = streamOk\n"
          + "        ? f[d * n + cellAt(sx, sy, sz, width, height)]\n"
          + "        : f[opp[d] * n + gid];\n"
          + "  }\n"
          + "}\n"
          // Macroscopic quantities in direction order (the CPU's summation
          // order), solid cells overridden to rho=1 / u=0.
          + "__kernel void lbm_macro3d(__global const float* f,\n"
          + "    __global float* rho, __global float* ux,\n"
          + "    __global float* uy, __global float* uz,\n"
          + "    __global const uchar* solid, int width, int height, int depth) {\n"
          + "  int gid = get_global_id(0);\n"
          + "  int n = width * height * depth;\n"
          + "  if (gid >= n) return;\n"
          + "  if (solid[gid]) {\n"
          + "    rho[gid] = 1.0f; ux[gid] = 0.0f; uy[gid] = 0.0f; uz[gid] = 0.0f;\n"
          + "    return;\n"
          + "  }\n"
          + "  float r = 0.0f;\n"
          + "  float px = 0.0f;\n"
          + "  float py = 0.0f;\n"
          + "  float pz = 0.0f;\n"
          + "  for (int d = 0; d < 19; d++) {\n"
          + "    float pop = f[d * n + gid];\n"
          + "    r += pop;\n"
          + "    px += pop * ex[d];\n"
          + "    py += pop * ey[d];\n"
          + "    pz += pop * ez[d];\n"
          + "  }\n"
          + "  rho[gid] = r;\n"
          + "  float inv = r > 1e-6f ? 1.0f / r : 0.0f;\n"
          + "  ux[gid] = px * inv;\n"
          + "  uy[gid] = py * inv;\n"
          + "  uz[gid] = pz * inv;\n"
          + "}\n";

  private final int width;
  private final int height;
  private final int depth;
  private long context;
  private long queue;
  private long program;
  private long collideKernel;
  private long streamKernel;
  private long macroKernel;
  private long bF;
  private long bNext;
  private long bSolid;
  private long bRho;
  private long bUx;
  private long bUy;
  private long bUz;

  private LatticeBoltzmann3DGpu(int width, int height, int depth) {
    this.width = width;
    this.height = height;
    this.depth = depth;
  }

  // ------------------------------------------------------------ availability

  private static String availability;
  private static boolean probed;

  /**
   * Diagnostic message if OpenCL is unavailable, or null when the seam works.
   * Never throws; the result is cached after the first call. Runs the full
   * open()+step() smoke in a child JVM (LatticeBoltzmann3DGpuProbe) because a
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
              "jw_lbm3d_probe_hs_err.log").getAbsolutePath(),
          "-cp", System.getProperty("java.class.path"),
          "org.jwildfire.ca.fluid.LatticeBoltzmann3DGpuProbe");
      pb.redirectErrorStream(true);
      Process proc = pb.start();
      if (!proc.waitFor(30, TimeUnit.SECONDS)) {
        proc.destroyForcibly();
        return "OpenCL unavailable: isolated LBM3D probe timed out after 30s";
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
      return "OpenCL unavailable (isolated LBM3D probe exit " + proc.exitValue() + "): "
          + (text.isEmpty() ? "no output - driver-level crash likely" : text);
    } catch (Throwable t) {
      return "OpenCL unavailable: " + t;
    }
  }

  // ----------------------------------------------------------------- lifecycle

  /** Opens the seam. Throws with a diagnostic on any failure. */
  public static LatticeBoltzmann3DGpu open(int width, int height, int depth) {
    if (width <= 0 || height <= 0 || depth <= 0) {
      throw new IllegalArgumentException("bad size " + width + "x" + height + "x" + depth);
    }
    LatticeBoltzmann3DGpu gpu = new LatticeBoltzmann3DGpu(width, height, depth);
    int n = width * height * depth;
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
      gpu.collideKernel = CL10.clCreateKernel(gpu.program, "lbm_collide3d", err);
      check(err, "clCreateKernel lbm_collide3d");
      gpu.streamKernel = CL10.clCreateKernel(gpu.program, "lbm_stream3d", err);
      check(err, "clCreateKernel lbm_stream3d");
      gpu.macroKernel = CL10.clCreateKernel(gpu.program, "lbm_macro3d", err);
      check(err, "clCreateKernel lbm_macro3d");

      FloatBuffer zeros = BufferUtils.createFloatBuffer(19 * n); // JVM-zeroed
      FloatBuffer cellZeros = BufferUtils.createFloatBuffer(n);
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
      gpu.bRho = CL10.clCreateBuffer(gpu.context,
          CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, cellZeros, err);
      check(err, "clCreateBuffer rho");
      gpu.bUx = CL10.clCreateBuffer(gpu.context,
          CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, cellZeros, err);
      check(err, "clCreateBuffer ux");
      gpu.bUy = CL10.clCreateBuffer(gpu.context,
          CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, cellZeros, err);
      check(err, "clCreateBuffer uy");
      gpu.bUz = CL10.clCreateBuffer(gpu.context,
          CL10.CL_MEM_READ_WRITE | CL10.CL_MEM_COPY_HOST_PTR, cellZeros, err);
      check(err, "clCreateBuffer uz");
    }
    return gpu;
  }

  private static void check(IntBuffer err, String what) {
    if (err.get(0) != CL10.CL_SUCCESS) {
      throw new IllegalStateException(what + " failed rc=" + err.get(0));
    }
  }

  // --------------------------------------------------------------------- state

  /**
   * Uploads the full CPU state: populations flat as f[dir * n + cell] (the
   * engine's own layout) plus the macroscopic arrays the collision reads.
   */
  public void upload(float[] f, float[] rho, float[] ux, float[] uy, float[] uz) {
    int n = width * height * depth;
    requireLen(f, 19 * n, "f");
    requireLen(rho, n, "rho");
    requireLen(ux, n, "ux");
    requireLen(uy, n, "uy");
    requireLen(uz, n, "uz");
    writeFloats(bF, f);
    writeFloats(bRho, rho);
    writeFloats(bUx, ux);
    writeFloats(bUy, uy);
    writeFloats(bUz, uz);
  }

  /** Uploads the obstacle mask, flat in the engine's index() order (true = solid). */
  public void setSolid(boolean[] obstacle) {
    int n = width * height * depth;
    requireLen(obstacle, n, "obstacle");
    ByteBuffer buf = BufferUtils.createByteBuffer(n);
    for (int i = 0; i < n; i++) {
      buf.put((byte) (obstacle[i] ? 1 : 0));
    }
    buf.flip();
    int rc = CL10.clEnqueueWriteBuffer(queue, bSolid, true, 0, buf, null, null);
    if (rc != CL10.CL_SUCCESS) {
      throw new IllegalStateException("clEnqueueWriteBuffer solid failed rc=" + rc);
    }
  }

  /** One full step (collide -> stream -> macros), semantics match the CPU step() exactly. */
  public void step(float omega, float forceX) {
    int n = width * height * depth;
    try (MemoryStack stack = MemoryStack.stackPush()) {
      // 1. collision in place on f (reads the macros from the previous step)
      CL10.clSetKernelArg(collideKernel, 0, bF);
      CL10.clSetKernelArg(collideKernel, 1, bRho);
      CL10.clSetKernelArg(collideKernel, 2, bUx);
      CL10.clSetKernelArg(collideKernel, 3, bUy);
      CL10.clSetKernelArg(collideKernel, 4, bUz);
      CL10.clSetKernelArg(collideKernel, 5, bSolid);
      CL10.clSetKernelArg(collideKernel, 6, stack.ints(width));
      CL10.clSetKernelArg(collideKernel, 7, stack.ints(height));
      CL10.clSetKernelArg(collideKernel, 8, stack.ints(depth));
      CL10.clSetKernelArg(collideKernel, 9, stack.floats(omega));
      CL10.clSetKernelArg(collideKernel, 10, stack.floats(forceX));
      enqueue(collideKernel, n, "collide");

      // 2. streaming with bounce-back: f -> fNext (zero-filled semantics)
      CL10.clSetKernelArg(streamKernel, 0, bF);
      CL10.clSetKernelArg(streamKernel, 1, bNext);
      CL10.clSetKernelArg(streamKernel, 2, bSolid);
      CL10.clSetKernelArg(streamKernel, 3, stack.ints(width));
      CL10.clSetKernelArg(streamKernel, 4, stack.ints(height));
      CL10.clSetKernelArg(streamKernel, 5, stack.ints(depth));
      enqueue(streamKernel, n, "stream");

      // 3. buffer swap (the CPU swaps f <-> fNext here), then macros from f
      long tmp = bF;
      bF = bNext;
      bNext = tmp;
      CL10.clSetKernelArg(macroKernel, 0, bF);
      CL10.clSetKernelArg(macroKernel, 1, bRho);
      CL10.clSetKernelArg(macroKernel, 2, bUx);
      CL10.clSetKernelArg(macroKernel, 3, bUy);
      CL10.clSetKernelArg(macroKernel, 4, bUz);
      CL10.clSetKernelArg(macroKernel, 5, bSolid);
      CL10.clSetKernelArg(macroKernel, 6, stack.ints(width));
      CL10.clSetKernelArg(macroKernel, 7, stack.ints(height));
      CL10.clSetKernelArg(macroKernel, 8, stack.ints(depth));
      enqueue(macroKernel, n, "macro");

      CL10.clFinish(queue);
    }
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

  /** Downloads the populations, flat as f[dir * n + cell]. */
  public float[] downloadF() {
    return readFloats(bF, 19 * width * height * depth);
  }

  /** Downloads the macroscopic state into the caller's arrays (engine layout). */
  public void downloadMacros(float[] rho, float[] ux, float[] uy, float[] uz) {
    int n = width * height * depth;
    requireLen(rho, n, "rho");
    requireLen(ux, n, "ux");
    requireLen(uy, n, "uy");
    requireLen(uz, n, "uz");
    readFloats(bRho, rho);
    readFloats(bUx, ux);
    readFloats(bUy, uy);
    readFloats(bUz, uz);
  }

  private void writeFloats(long buffer, float[] data) {
    FloatBuffer buf = BufferUtils.createFloatBuffer(data.length).put(data).flip();
    int rc = CL10.clEnqueueWriteBuffer(queue, buffer, true, 0, buf, null, null);
    if (rc != CL10.CL_SUCCESS) {
      throw new IllegalStateException("clEnqueueWriteBuffer failed rc=" + rc);
    }
  }

  private float[] readFloats(long buffer, int len) {
    float[] out = new float[len];
    readFloats(buffer, out);
    return out;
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

  private static void requireLen(boolean[] a, int len, String what) {
    if (a == null || a.length != len) {
      throw new IllegalArgumentException("expected " + what + "[" + len + "]");
    }
  }

  @Override
  public void close() {
    releaseKernel(collideKernel);
    collideKernel = 0;
    releaseKernel(streamKernel);
    streamKernel = 0;
    releaseKernel(macroKernel);
    macroKernel = 0;
    releaseBuffer(bF);
    bF = 0;
    releaseBuffer(bNext);
    bNext = 0;
    releaseBuffer(bSolid);
    bSolid = 0;
    releaseBuffer(bRho);
    bRho = 0;
    releaseBuffer(bUx);
    bUx = 0;
    releaseBuffer(bUy);
    bUy = 0;
    releaseBuffer(bUz);
    bUz = 0;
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
