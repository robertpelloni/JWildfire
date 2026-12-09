package org.jwildfire.ca.fluid;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Smoothed Particle Hydrodynamics (SPH) — particle-based fluid with density,
 * pressure and viscosity forces (Muller et al. 2003 "Particle-Based Fluid
 * Simulation for Interactive Applications").
 *
 * Force pipeline per step:
 * 1. density  rho_i = sum_j m * poly6 * (h^2 - r^2)^3
 * 2. pressure p_i   = k * (rho_i - rho0)   (Tait-free linear EOS is plenty
 *    for a preview; stiff equations of state need tiny timesteps)
 * 3. pressure force = -sum_j m * (p_i + p_j) / (2 rho_j) * spiky_grad
 * 4. viscosity force = mu * sum_j m * (v_j - v_i) / rho_j * visc_laplacian
 *
 * Neighbor search uses a uniform spatial hash rebuilt each step: O(n) hashing
 * plus O(n * k) pair visits beats the O(n^2) all-pairs loop by an order of
 * magnitude at the particle counts the Engine Lab targets (<= ~2000).
 *
 * Bounded box (walls with restitution) rather than torus: real SPH demos show
 * pooling/sloshing, which needs actual boundaries to be recognizable.
 *
 * **Multiphase (v1.0.59):** particles carry a phase tag (0/1) and each phase
 * has its own rest density, stiffness and viscosity — two miscible fluids of
 * different weight that still share one pressure field. Unlike phases get an
 * extra cohesion term scaled by `mixing` (0 = independent fluids passing
 * through each other, 1 = strongly blended). Mass stays m = 1 for both
 * phases; the weight difference lives in the per-phase rest density, which
 * is what actually drives buoyant separation (oil-water style layering).
 *
 * **GPU acceleration (v1.0.100):** opt-in OpenCL offload of the force pipeline
 * via {@link SphGpu} (the ParticleLifeGpu contract: crash-isolated probe,
 * never throws, CPU path authoritative). The spatial hash + CSR neighbor
 * lists are still built on the CPU each step — deliberately, so the GPU sums
 * neighbors in the exact order the CPU does (see {@link SphGpu}'s javadoc).
 */
public class SphFluidEngine {

  public static class FluidParticle {
    public float x, y;
    public float vx, vy;
    public float fx, fy;
    public float density;
    public float pressure;
    public int phase;

    public FluidParticle(float x, float y) {
      this(x, y, 0);
    }

    public FluidParticle(float x, float y, int phase) {
      this.x = x;
      this.y = y;
      this.phase = phase;
    }
  }

  private int width;
  private int height;
  private final Random random = new Random();
  private List<FluidParticle> particles = new ArrayList<>();

  // Tunables (kept close to the paper's interactive-demo values).
  // Per-phase arrays indexed by particle phase (0/1).
  private float h = 12.0f;            // smoothing radius, pixels
  private final float[] restDensity = new float[] { 1.0f, 1.25f };  // rho0 (phase 1 heavier)
  private final float[] stiffness = new float[] { 0.5f, 0.6f };     // gas constant k
  private final float[] viscosity = new float[] { 0.12f, 0.2f };    // mu
  private float mixing = 0.15f;       // unlike-phase cohesion (0..1)
  private float gravity = 40.0f;      // px/s^2 equivalent per step

  // Spatial hash: cell index by integer grid of size h
  private int gw, gh;
  private int[] cellHead;
  private int[] nextIdx;

  // Opt-in GPU acceleration (the ParticleLifeEngine contract): the seam is
  // only open when the crash-isolated probe proved OpenCL works, any failure
  // falls back to the CPU path, and nothing here ever throws.
  private SphGpu gpu;
  private boolean gpuWanted;

  public void init(int width, int height, int numParticles) {
    // Even phase split by default: the two-phase look is the point now.
    init(width, height, numParticles, 0.5f);
  }

  /** phase1Fraction: fraction of particles tagged phase 1 (0 = single-phase). */
  public void init(int width, int height, int numParticles, float phase1Fraction) {
    // A re-init resizes the world: drop any open GPU seam (gpuWanted survives).
    disableGpu();
    this.width = width;
    this.height = height;
    this.particles = new ArrayList<>(numParticles);
    // Two-thirds height start: lets gravity produce visible falling/sloshing
    for (int i = 0; i < numParticles; i++) {
      particles.add(new FluidParticle(
          0.1f * width + random.nextFloat() * 0.8f * width,
          0.1f * height + random.nextFloat() * 0.5f * height,
          random.nextFloat() < phase1Fraction ? 1 : 0));
    }
    buildHash();
  }

  /** Re-roll velocities only — positions keep the current fluid body shape. */
  public void randomize() {
    for (FluidParticle p : particles) {
      p.vx = random.nextFloat() * 20.0f - 10.0f;
      p.vy = random.nextFloat() * 20.0f - 10.0f;
    }
  }

  private void buildHash() {
    gw = Math.max(1, (int) Math.ceil(width / h));
    gh = Math.max(1, (int) Math.ceil(height / h));
    cellHead = new int[gw * gh];
    java.util.Arrays.fill(cellHead, -1);
    nextIdx = new int[particles.size()];
    for (int i = 0; i < particles.size(); i++) {
      FluidParticle p = particles.get(i);
      int cx = clamp((int) (p.x / h), 0, gw - 1);
      int cy = clamp((int) (p.y / h), 0, gh - 1);
      int cell = cy * gw + cx;
      nextIdx[i] = cellHead[cell];
      cellHead[cell] = i;
    }
  }

  public void step() {
    // Opt-in GPU path: the three kernels mirror the loops below exactly
    // (neighbors summed in this class's own CSR order). Returns false on any
    // problem and the CPU path runs unchanged.
    if (tryGpuStep()) {
      return;
    }

    buildHash();
    int n = particles.size();

    // --- density & pressure ---
    float h2 = h * h;
    for (int i = 0; i < n; i++) {
      FluidParticle pi = particles.get(i);
      float rho = 0;
      for (int j : neighbors(pi)) {
        FluidParticle pj = particles.get(j);
        float dx = pj.x - pi.x;
        float dy = pj.y - pi.y;
        float r2 = dx * dx + dy * dy;
        if (r2 < h2) {
          // poly6 kernel, mass folded into constants (m = 1)
          float diff = h2 - r2;
          rho += diff * diff * diff;
        }
      }
      pi.density = rho * 315.0f / (64.0f * (float) Math.PI * (float) Math.pow(h, 9));
      // Per-phase EOS: same linear form, own rho0/k so the phases separate by
      // weight while still sharing one pressure field.
      pi.pressure = stiffness[pi.phase] * (pi.density - restDensity[pi.phase]);
    }

    // --- forces ---
    for (int i = 0; i < n; i++) {
      FluidParticle pi = particles.get(i);
      float px = 0, py = gravity * pi.density;
      for (int j : neighbors(pi)) {
        if (j == i) {
          continue;
        }
        FluidParticle pj = particles.get(j);
        float dx = pj.x - pi.x;
        float dy = pj.y - pi.y;
        float r2 = dx * dx + dy * dy;
        if (r2 >= h2 || r2 == 0) {
          continue;
        }
        float r = (float) Math.sqrt(r2);
        // Spiky gradient magnitude: -45/(pi h^6) * (h-r)^2
        float grad = -45.0f / ((float) Math.PI * (float) Math.pow(h, 6)) * (h - r) * (h - r);
        float pterm = (pi.pressure + pj.pressure) / (2.0f * Math.max(0.01f, pj.density));
        px += pterm * grad * dx / r;
        py += pterm * grad * dy / r;
        // Viscosity Laplacian: 45/(pi h^6) * (h-r); per-pair mu = mean of the
        // two phases' viscosities (symmetric, so momentum stays conservative)
        float mu = 0.5f * (viscosity[pi.phase] + viscosity[pj.phase]);
        float lap = 45.0f / ((float) Math.PI * (float) Math.pow(h, 6)) * (h - r);
        px += mu * (pj.vx - pi.vx) / Math.max(0.01f, pj.density) * lap;
        py += mu * (pj.vy - pi.vy) / Math.max(0.01f, pj.density) * lap;
        // Unlike-phase cohesion (miscible mixing): pulls the two fluids into
        // each other so they interpenetrate and blend instead of passing by.
        if (pi.phase != pj.phase && mixing > 0) {
          float coh = mixing * (h - r);
          px += coh * dx / r;
          py += coh * dy / r;
        }
      }
      pi.fx = px;
      pi.fy = py;
    }

    // --- integrate + walls ---
    float dt = 0.4f;
    for (int i = 0; i < n; i++) {
      FluidParticle p = particles.get(i);
      p.vx += p.fx * dt / Math.max(0.01f, p.density);
      p.vy += p.fy * dt / Math.max(0.01f, p.density);
      p.x += p.vx * dt;
      p.y += p.vy * dt;
      // Walls with restitution 0.4 — enough bounce to read as fluid, not glue
      if (p.x < 0) { p.x = 0; p.vx = -p.vx * 0.4f; }
      if (p.x >= width) { p.x = width - 0.01f; p.vx = -p.vx * 0.4f; }
      if (p.y < 0) { p.y = 0; p.vy = -p.vy * 0.4f; }
      if (p.y >= height) { p.y = height - 0.01f; p.vy = -p.vy * 0.4f; }
    }
  }

  // ------------------------------------------------------- GPU acceleration

  /**
   * Opt-in GPU acceleration for the density/force/integrate pipeline. Never
   * throws: availability is probed in a crash-isolated child JVM (a broken
   * OpenCL driver can hard-crash a JVM in ways no catch clause can contain),
   * and any open/run failure simply leaves the engine on its CPU path.
   * Callers should check {@link #isGpuAccelerationActive()} for the real
   * state rather than assuming the request was granted.
   */
  public synchronized void setGpuAcceleration(boolean enable) {
    if (enable) {
      gpuWanted = true;
      if (!particles.isEmpty() && gpu == null) {
        tryOpenGpu();
      }
    } else {
      gpuWanted = false;
      disableGpu();
    }
  }

  /** True when the GPU seam is open (or a granted request awaiting init). */
  public boolean isGpuAccelerationActive() {
    return gpu != null || (gpuWanted && SphGpu.isAvailable());
  }

  private synchronized void tryOpenGpu() {
    if (gpu != null || !gpuWanted || particles.isEmpty()) {
      return;
    }
    if (SphGpu.isAvailable()) {
      try {
        int n = particles.size();
        // Headroom on the neighbor capacity: lists fluctuate step to step and
        // a reopen-on-grow keeps steady state from thrashing.
        gpu = SphGpu.open(n, n * 64);
      } catch (Throwable t) {
        gpu = null;
        gpuWanted = false;
      }
    } else {
      gpuWanted = false;
    }
  }

  private synchronized void disableGpu() {
    SphGpu g = gpu;
    gpu = null;
    if (g != null) {
      try {
        g.close();
      } catch (Throwable ignored) {
        // Best-effort release: the seam reference is already dropped.
      }
    }
  }

  /**
   * One GPU step: CPU builds the hash + CSR neighbor lists (the parity /
   * determinism contract), then density -> force -> integrate run on the GPU
   * and the state round-trips back into the live particles. Returns false
   * whenever the GPU path cannot run, releasing the seam and letting the
   * caller fall through to the CPU loops.
   */
  private synchronized boolean tryGpuStep() {
    if (!gpuWanted) {
      return false;
    }
    int n = particles.size();
    if (n == 0) {
      return false;
    }
    if (gpu == null) {
      tryOpenGpu();
      if (gpu == null) {
        return false;
      }
    }
    try {
      buildHash();
      int[] nbStart = new int[n + 1];
      int[] nbIdx = buildNeighborCsr(nbStart);
      float[] px = new float[n], py = new float[n];
      float[] vx = new float[n], vy = new float[n];
      int[] phase = new int[n];
      for (int i = 0; i < n; i++) {
        FluidParticle p = particles.get(i);
        px[i] = p.x;
        py[i] = p.y;
        vx[i] = p.vx;
        vy[i] = p.vy;
        phase[i] = p.phase;
      }
      gpu.setBounds(width, height);
      gpu.upload(px, py, vx, vy, phase, nbStart, nbIdx);
      gpu.step(h, mixing, gravity, 0.4f,
          stiffness[0], stiffness[1], restDensity[0], restDensity[1],
          viscosity[0], viscosity[1]);
      float[] density = new float[n];
      float[] pressure = new float[n];
      gpu.download(px, py, vx, vy, density, pressure);
      for (int i = 0; i < n; i++) {
        FluidParticle p = particles.get(i);
        p.x = px[i];
        p.y = py[i];
        p.vx = vx[i];
        p.vy = vy[i];
        p.density = density[i];
        p.pressure = pressure[i];
      }
      return true;
    } catch (Throwable t) {
      disableGpu();
      gpuWanted = false;
      return false;
    }
  }

  /**
   * CSR flattening of {@link #neighbors} in the SAME iteration order (3x3
   * cells dy/dx, linked-list order within each cell) so GPU sums match CPU
   * sums term for term. Self is included (the density pass counts it).
   */
  private int[] buildNeighborCsr(int[] nbStart) {
    int n = particles.size();
    List<Integer> all = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      nbStart[i] = all.size();
      FluidParticle pi = particles.get(i);
      int cx = clamp((int) (pi.x / h), 0, gw - 1);
      int cy = clamp((int) (pi.y / h), 0, gh - 1);
      for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
          int nx = cx + dx, ny = cy + dy;
          if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) {
            continue;
          }
          for (int k = cellHead[ny * gw + nx]; k != -1; k = nextIdx[k]) {
            all.add(k);
          }
        }
      }
    }
    nbStart[n] = all.size();
    int[] out = new int[all.size()];
    for (int k = 0; k < out.length; k++) {
      out[k] = all.get(k);
    }
    return out;
  }

  /** Particle indices in pi's own + 8 neighbor hash cells. */
  private Iterable<Integer> neighbors(FluidParticle pi) {
    List<Integer> out = new ArrayList<>();
    int cx = clamp((int) (pi.x / h), 0, gw - 1);
    int cy = clamp((int) (pi.y / h), 0, gh - 1);
    for (int dy = -1; dy <= 1; dy++) {
      for (int dx = -1; dx <= 1; dx++) {
        int nx = cx + dx, ny = cy + dy;
        if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) {
          continue;
        }
        for (int i = cellHead[ny * gw + nx]; i != -1; i = nextIdx[i]) {
          out.add(i);
        }
      }
    }
    return out;
  }

  private static int clamp(int v, int lo, int hi) {
    return v < lo ? lo : Math.min(hi, v);
  }

  public List<FluidParticle> getParticles() {
    return particles;
  }

  /** Live-tunable: smoothing radius (8-24 px typical). */
  public void setRadius(float h) {
    this.h = Math.max(4.0f, h);
  }

  /** Live-tunable: viscosity applied to BOTH phases (0 = inviscid splash, 0.5 = honey). */
  public void setViscosity(float viscosity) {
    float v = Math.max(0.0f, viscosity);
    this.viscosity[0] = v;
    this.viscosity[1] = v * 1.6f; // phase 1 stays syrupier than phase 0
  }

  /** Live-tunable: unlike-phase cohesion (0 = fluids pass through, 1 = heavy blending). */
  public void setMixing(float mixing) {
    this.mixing = Math.min(1.0f, Math.max(0.0f, mixing));
  }

  /** Live-tunable: downward gravity (0 = free-floating cloud, 120 = heavy pour). */
  public void setGravity(float gravity) {
    this.gravity = gravity;
  }

  public String getName() {
    return "SPH Fluid (particle-based)";
  }
}
