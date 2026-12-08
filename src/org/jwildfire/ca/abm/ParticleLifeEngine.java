package org.jwildfire.ca.abm;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Particle Life (Tom Mohr style) — typed particles interacting through an
 * asymmetric attraction matrix. Each particle type pair (a,b) has its own
 * attraction strength in [-1,1]; the asymmetry (matrix[a][b] != matrix[b][a])
 * is what produces the self-organizing cells, chasers and rotors that make
 * particle life visually distinct from plain n-body clustering.
 *
 * Force model (normalized distance d = dist/radius):
 * - d < beta: always repulsive core (d/beta - 1), regardless of matrix sign,
 *   so particles never collapse to a point;
 * - beta <= d < 1: positive lobe (1 - (d-beta)/(1-beta)) scaled by matrix
 *   value, so negative matrix entries flip it to repulsion;
 * - d >= 1: zero (radius cut-off keeps the neighbor loop bounded).
 *
 * Verlet-style integration with velocity damping (friction) keeps the system
 * stable without an expensive integrator; O(n^2) neighbor search is fine at
 * the preview counts this engine is wired for (<= ~3000 particles).
 */
public class ParticleLifeEngine {

  public static class Particle {
    public float x, y;
    public float vx, vy;
    public int type;

    public Particle(float x, float y, int type) {
      this.x = x;
      this.y = y;
      this.type = type;
    }
  }

  private int width;
  private int height;
  private int numTypes = 4;
  private float radius = 12.0f;
  private float beta = 0.25f;
  private float friction = 0.15f;
  private float maxForce = 40.0f;
  private float maxSpeed = 8.0f;

  private List<Particle> particles = new ArrayList<>();
  private float[][] matrix;
  private final Random random = new Random();

  // Opt-in GPU acceleration for the pairwise force step (null = CPU path).
  // Volatile because the UI thread flips it while the preview timer steps.
  private volatile ParticleLifeGpu gpu;

  // Spatial hash (counting-sort grid) for the neighbor query. Cell size is
  // >= radius, so every particle within the radius is inside the wrapped
  // 3x3 cell block — the query is provably equivalent to the brute-force
  // scan, just O(n) instead of O(n^2).
  private int[] gridCellStart = new int[0];
  private int[] gridCellItems = new int[0];
  private int gridCols;
  private int gridRows;
  private double cellSize;

  public void init(int width, int height, int numParticles, int numTypes) {
    this.width = width;
    this.height = height;
    this.numTypes = Math.max(2, numTypes);
    this.particles = new ArrayList<>(numParticles);
    randomizeMatrix();
    for (int i = 0; i < numParticles; i++) {
      particles.add(new Particle(
          random.nextFloat() * width,
          random.nextFloat() * height,
          random.nextInt(this.numTypes)));
    }
  }

  /**
   * Re-rolls the attraction matrix AND particle types — the interesting
   * variety in particle life comes almost entirely from the matrix, so
   * "randomize" must touch it or the reset looks like a no-op.
   */
  public void randomize() {
    randomizeMatrix();
    for (Particle p : particles) {
      p.type = random.nextInt(numTypes);
    }
  }

  private void randomizeMatrix() {
    matrix = new float[numTypes][numTypes];
    for (int a = 0; a < numTypes; a++) {
      for (int b = 0; b < numTypes; b++) {
        // Full [-1,1] range: half the pairs attract, half repel.
        matrix[a][b] = random.nextFloat() * 2.0f - 1.0f;
      }
    }
  }

  public void step() {
    int n = particles.size();
    Particle[] arr = particles.toArray(new Particle[0]);
    // GPU path computes every particle's force in one kernel launch; the CPU
    // path (grid) is the always-correct fallback and the default.
    ParticleLifeGpu g = gpu;
    float[] gpuForces = null;
    if (g != null && n > 0) {
      try {
        gpuForces = gpuForces(g, arr);
      } catch (Throwable t) {
        // Opt-in acceleration must never take the sim down: any CL error
        // drops us back to the CPU path permanently; the step continues.
        disableGpu();
        gpuForces = null;
      }
    }
    if (gpuForces == null) {
      buildGrid(arr);
    }
    float[] force = new float[2];
    for (int i = 0; i < n; i++) {
      Particle p = arr[i];
      if (gpuForces != null) {
        force[0] = gpuForces[2 * i];
        force[1] = gpuForces[2 * i + 1];
      } else {
        forceWithGrid(i, arr, force);
      }
      p.vx = (p.vx + force[0]) * (1.0f - friction);
      p.vy = (p.vy + force[1]) * (1.0f - friction);
      // Velocity cap: without it a strong matrix lobe can accelerate particles
      // to multiple grids per step, turning the sim into teleportation soup.
      p.vx = Math.max(-maxSpeed, Math.min(maxSpeed, p.vx));
      p.vy = Math.max(-maxSpeed, Math.min(maxSpeed, p.vy));
    }
    for (int i = 0; i < n; i++) {
      Particle p = arr[i];
      p.x = wrap(p.x + p.vx, width);
      p.y = wrap(p.y + p.vy, height);
    }
  }

  void buildGrid(Particle[] arr) {
    gridCols = Math.max(1, (int) (width / radius));
    gridRows = Math.max(1, (int) (height / radius));
    cellSize = (double) width / gridCols;
    double cellSizeY = (double) height / gridRows;
    int cells = gridCols * gridRows;
    if (gridCellStart.length < cells + 1) {
      gridCellStart = new int[cells + 1];
    }
    if (gridCellItems.length < arr.length) {
      gridCellItems = new int[arr.length];
    }
    java.util.Arrays.fill(gridCellStart, 0, cells + 1, 0);
    for (int i = 0; i < arr.length; i++) {
      gridCellStart[cellIndex(arr[i], cellSizeY) + 1]++;
    }
    for (int c = 0; c < cells; c++) {
      gridCellStart[c + 1] += gridCellStart[c];
    }
    int[] cursor = new int[cells];
    for (int i = 0; i < arr.length; i++) {
      int c = cellIndex(arr[i], cellSizeY);
      gridCellItems[gridCellStart[c] + cursor[c]++] = i;
    }
  }

  private int cellIndex(Particle p, double cellSizeY) {
    int cx = Math.floorMod((int) Math.floor(p.x / cellSize), gridCols);
    int cy = Math.floorMod((int) Math.floor(p.y / cellSizeY), gridRows);
    return cy * gridCols + cx;
  }

  /** Grid-accelerated force on arr[i]; equivalent to {@link #forceBruteForce}. */
  void forceWithGrid(int i, Particle[] arr, float[] forceOut) {
    Particle p = arr[i];
    float fx = 0, fy = 0;
    float[] acc = new float[2];
    double cellSizeY = (double) height / gridRows;
    int cx = Math.floorMod((int) Math.floor(p.x / cellSize), gridCols);
    int cy = Math.floorMod((int) Math.floor(p.y / cellSizeY), gridRows);
    for (int oy = -1; oy <= 1; oy++) {
      int gy = Math.floorMod(cy + oy, gridRows);
      for (int ox = -1; ox <= 1; ox++) {
        int gx = Math.floorMod(cx + ox, gridCols);
        int cell = gy * gridCols + gx;
        for (int k = gridCellStart[cell]; k < gridCellStart[cell + 1]; k++) {
          int j = gridCellItems[k];
          if (j == i) {
            continue;
          }
          accumulate(p, arr[j], acc);
          fx += acc[0];
          fy += acc[1];
        }
      }
    }
    forceOut[0] = fx;
    forceOut[1] = fy;
  }

  /**
   * Reference implementation: the original O(n^2) scan. Kept as the
   * correctness + performance baseline for the spatial hash (the
   * equivalence test compares both, the benchmark times both); step() uses
   * the grid path.
   */
  float[] forceBruteForce(int i, Particle[] arr) {
    Particle p = arr[i];
    float fx = 0, fy = 0;
    float[] acc = new float[2];
    for (int j = 0; j < arr.length; j++) {
      if (i == j) {
        continue;
      }
      accumulate(p, arr[j], acc);
      fx += acc[0];
      fy += acc[1];
    }
    return new float[] { fx, fy };
  }

  /** The per-pair force math — shared verbatim by both paths so only the
   *  summation ORDER differs between brute force and the grid. */
  private void accumulate(Particle p, Particle q, float[] out) {
    // Toroidal delta: shortest wrap-around distance, not raw subtraction.
    float dx = q.x - p.x;
    float dy = q.y - p.y;
    if (dx > width / 2f) dx -= width;
    if (dx < -width / 2f) dx += width;
    if (dy > height / 2f) dy -= height;
    if (dy < -height / 2f) dy += height;
    float dist2 = dx * dx + dy * dy;
    if (dist2 >= radius * radius || dist2 == 0) {
      out[0] = 0;
      out[1] = 0;
      return;
    }
    float dist = (float) Math.sqrt(dist2);
    float d = dist / radius;
    float shape = d < beta
        ? d / beta - 1.0f                       // repulsive core
        : 1.0f - (d - beta) / (1.0f - beta);    // matrix-scaled lobe
    float strength = maxForce * matrix[p.type][q.type] * shape;
    out[0] = strength * dx / dist;
    out[1] = strength * dy / dist;
  }

    /**
     * True modulo wrap: a single +/- size correction is NOT enough because
     * accumulated velocity can carry a particle more than one grid past an
     * edge (caught by testParticleLifeContract when the force loop produced
     * large velocities). Modulo handles any magnitude.
     */
    private static float wrap(float v, int size) {
        v = v % size;
        return v < 0 ? v + size : v;
    }

  public List<Particle> getParticles() {
    return particles;
  }

  // ------------------------------------------------------- GPU acceleration

  /**
   * Opt-in GPU acceleration for the pairwise force step (2D). Never throws:
   * availability is probed in a crash-isolated child JVM (a broken OpenCL
   * driver can hard-crash a JVM in ways no catch clause can contain), and any
   * open failure simply leaves the engine on its CPU path. Callers should
   * check {@link #isGpuAccelerationActive()} for the real state rather than
   * assuming the request was granted.
   */
  public synchronized void setGpuAcceleration(boolean enable) {
    if (enable) {
      if (gpu == null && ParticleLifeGpu.isAvailable()) {
        try {
          gpu = ParticleLifeGpu.open();
        } catch (Throwable t) {
          gpu = null;
        }
      }
    } else {
      disableGpu();
    }
  }

  /** True only when the GPU seam is actually open; false means CPU path. */
  public boolean isGpuAccelerationActive() {
    return gpu != null;
  }

  private synchronized void disableGpu() {
    ParticleLifeGpu g = gpu;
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
   * One kernel launch producing [fx0, fy0, fx1, fy1, ...] for all particles.
   * The kernel mirrors {@link #accumulate} exactly (toroidal delta, radius
   * cutoff, beta shape, matrix scaling), so only float summation order
   * differs from the CPU grid path.
   */
  private float[] gpuForces(ParticleLifeGpu g, Particle[] arr) {
    int n = arr.length;
    float[] xs = new float[n];
    float[] ys = new float[n];
    int[] types = new int[n];
    for (int i = 0; i < n; i++) {
      xs[i] = arr[i].x;
      ys[i] = arr[i].y;
      types[i] = arr[i].type;
    }
    // Row-major flatten matching the kernel's matrix[ti * numTypes + type[j]].
    float[] m = new float[numTypes * numTypes];
    for (int a = 0; a < numTypes; a++) {
      System.arraycopy(matrix[a], 0, m, a * numTypes, numTypes);
    }
    return g.forces(xs, ys, types, numTypes, m, width, height, radius, beta, maxForce);
  }

  /**
   * Deep-copies tunables, attraction matrix and particle state from another
   * engine of the same shape. Used by the GPU/CPU step-equivalence contract
   * tests to start two engines from bit-identical state (init() alone cannot:
   * it seeds from an unseeded Random).
   */
  public void copyStateFrom(ParticleLifeEngine other) {
    this.width = other.width;
    this.height = other.height;
    this.numTypes = other.numTypes;
    this.radius = other.radius;
    this.beta = other.beta;
    this.friction = other.friction;
    this.maxForce = other.maxForce;
    this.maxSpeed = other.maxSpeed;
    this.matrix = new float[numTypes][numTypes];
    for (int a = 0; a < numTypes; a++) {
      System.arraycopy(other.matrix[a], 0, this.matrix[a], 0, numTypes);
    }
    this.particles = new ArrayList<>(other.particles.size());
    for (Particle src : other.particles) {
      Particle p = new Particle(src.x, src.y, src.type);
      p.vx = src.vx;
      p.vy = src.vy;
      this.particles.add(p);
    }
  }

  public int getNumTypes() {
    return numTypes;
  }

  /** Live-tunable: interaction radius in pixels (8-40 typical). */
  public void setRadius(float radius) {
    this.radius = Math.max(2.0f, radius);
  }

  /** Live-tunable: repulsive-core width as fraction of radius (0.05-0.5). */
  public void setBeta(float beta) {
    this.beta = Math.min(0.9f, Math.max(0.05f, beta));
  }

  /** Live-tunable: velocity damping per step (0 = frictionless, 0.5 = syrupy). */
  public void setFriction(float friction) {
    this.friction = Math.min(0.9f, Math.max(0.0f, friction));
  }

  public String getName() {
    return "Particle Life";
  }
}
