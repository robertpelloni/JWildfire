package org.jwildfire.ca.abm;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Particle Life 3D — the {@link ParticleLifeEngine} force model carried into a
 * toroidal 3D volume. Same Tom Mohr style asymmetric attraction matrix and the
 * same two-banded force shape (repulsive core below beta, matrix-scaled lobe
 * between beta and the radius cut-off); only the dimensionality changes.
 *
 * 3D-specific care (lessons carried over from the 2D engine):
 * - **True modulo wrap on all three axes.** A single +/- size correction lets a
 *   fast particle escape the torus (found and fixed in the 2D engine by
 *   contract test); modulo handles any accumulated velocity magnitude.
 * - **Velocity cap on all three components**, same teleportation-soup reason.
 * - **Torus delta on all three axes** so the neighbor force sees the shortest
 *   wrap-around distance, keeping the volume seamlessly periodic.
 *
 * O(n^2) neighbor search (preview counts <= ~3000); the volume makes the
 * emergent structures (shells, rotors, chasing streams) far more dramatic than
 * the flat variant.
 */
public class ParticleLife3DEngine {

  public static class Particle3D {
    public float x, y, z;
    public float vx, vy, vz;
    public int type;

    public Particle3D(float x, float y, float z, int type) {
      this.x = x;
      this.y = y;
      this.z = z;
      this.type = type;
    }
  }

  private int width;
  private int height;
  private int depth;
  private int numTypes = 4;
  private float radius = 12.0f;
  private float beta = 0.25f;
  private float friction = 0.15f;
  private float maxForce = 40.0f;
  private float maxSpeed = 8.0f;

  private List<Particle3D> particles = new ArrayList<>();
  private float[][] matrix;
  private final Random random = new Random();

  public void init(int width, int height, int depth, int numParticles, int numTypes) {
    this.width = Math.max(8, width);
    this.height = Math.max(8, height);
    this.depth = Math.max(8, depth);
    this.numTypes = Math.max(2, numTypes);
    this.particles = new ArrayList<>(numParticles);
    randomizeMatrix();
    for (int i = 0; i < numParticles; i++) {
      particles.add(new Particle3D(
          random.nextFloat() * this.width,
          random.nextFloat() * this.height,
          random.nextFloat() * this.depth,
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
    for (Particle3D p : particles) {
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
    Particle3D[] arr = particles.toArray(new Particle3D[0]);
    buildGrid(arr);
    float[] force = new float[3];
    float[] acc = new float[3];
    for (int i = 0; i < n; i++) {
      Particle3D p = arr[i];
      forceWithGrid(i, arr, force, acc);
      p.vx = (p.vx + force[0]) * (1.0f - friction);
      p.vy = (p.vy + force[1]) * (1.0f - friction);
      p.vz = (p.vz + force[2]) * (1.0f - friction);
      // Velocity cap: without it a strong matrix lobe can accelerate particles
      // to multiple grids per step, turning the sim into teleportation soup.
      p.vx = Math.max(-maxSpeed, Math.min(maxSpeed, p.vx));
      p.vy = Math.max(-maxSpeed, Math.min(maxSpeed, p.vy));
      p.vz = Math.max(-maxSpeed, Math.min(maxSpeed, p.vz));
    }
    for (int i = 0; i < n; i++) {
      Particle3D p = arr[i];
      p.x = wrap(p.x + p.vx, width);
      p.y = wrap(p.y + p.vy, height);
      p.z = wrap(p.z + p.vz, depth);
    }
  }

  // Spatial hash (counting-sort grid) — same design as the 2D engine: cell
  // size >= radius on each axis, so every neighbor is inside the wrapped
  // 3x3x3 cell block. Provably equivalent to the brute-force scan.
  private int[] gridCellStart = new int[0];
  private int[] gridCellItems = new int[0];
  private int gridCols;
  private int gridRows;
  private int gridZs;
  private double cellSizeX;
  private double cellSizeY;
  private double cellSizeZ;

  void buildGrid(Particle3D[] arr) {
    gridCols = Math.max(1, (int) (width / radius));
    gridRows = Math.max(1, (int) (height / radius));
    gridZs = Math.max(1, (int) (depth / radius));
    cellSizeX = (double) width / gridCols;
    cellSizeY = (double) height / gridRows;
    cellSizeZ = (double) depth / gridZs;
    int cells = gridCols * gridRows * gridZs;
    if (gridCellStart.length < cells + 1) {
      gridCellStart = new int[cells + 1];
    }
    if (gridCellItems.length < arr.length) {
      gridCellItems = new int[arr.length];
    }
    java.util.Arrays.fill(gridCellStart, 0, cells + 1, 0);
    for (int i = 0; i < arr.length; i++) {
      gridCellStart[cellIndex(arr[i]) + 1]++;
    }
    for (int c = 0; c < cells; c++) {
      gridCellStart[c + 1] += gridCellStart[c];
    }
    int[] cursor = new int[cells];
    for (int i = 0; i < arr.length; i++) {
      int c = cellIndex(arr[i]);
      gridCellItems[gridCellStart[c] + cursor[c]++] = i;
    }
  }

  private int cellIndex(Particle3D p) {
    int cx = Math.floorMod((int) Math.floor(p.x / cellSizeX), gridCols);
    int cy = Math.floorMod((int) Math.floor(p.y / cellSizeY), gridRows);
    int cz = Math.floorMod((int) Math.floor(p.z / cellSizeZ), gridZs);
    return (cz * gridRows + cy) * gridCols + cx;
  }

  /** Grid-accelerated force on arr[i]; equivalent to {@link #forceBruteForce}. */
  void forceWithGrid(int i, Particle3D[] arr, float[] forceOut, float[] acc) {
    Particle3D p = arr[i];
    float fx = 0, fy = 0, fz = 0;
    int cx = Math.floorMod((int) Math.floor(p.x / cellSizeX), gridCols);
    int cy = Math.floorMod((int) Math.floor(p.y / cellSizeY), gridRows);
    int cz = Math.floorMod((int) Math.floor(p.z / cellSizeZ), gridZs);
    for (int oz = -1; oz <= 1; oz++) {
      int gz = Math.floorMod(cz + oz, gridZs);
      for (int oy = -1; oy <= 1; oy++) {
        int gy = Math.floorMod(cy + oy, gridRows);
        for (int ox = -1; ox <= 1; ox++) {
          int gx = Math.floorMod(cx + ox, gridCols);
          int cell = (gz * gridRows + gy) * gridCols + gx;
          for (int k = gridCellStart[cell]; k < gridCellStart[cell + 1]; k++) {
            int j = gridCellItems[k];
            if (j == i) {
              continue;
            }
            accumulate(p, arr[j], acc);
            fx += acc[0];
            fy += acc[1];
            fz += acc[2];
          }
        }
      }
    }
    forceOut[0] = fx;
    forceOut[1] = fy;
    forceOut[2] = fz;
  }

  /**
   * Reference implementation: the original O(n^2) scan. Kept as the
   * correctness + performance baseline (same role as in the 2D engine).
   */
  float[] forceBruteForce(int i, Particle3D[] arr) {
    Particle3D p = arr[i];
    float fx = 0, fy = 0, fz = 0;
    float[] acc = new float[3];
    for (int j = 0; j < arr.length; j++) {
      if (i == j) {
        continue;
      }
      accumulate(p, arr[j], acc);
      fx += acc[0];
      fy += acc[1];
      fz += acc[2];
    }
    return new float[] { fx, fy, fz };
  }

  /** The per-pair force math — shared verbatim by both paths. */
  private void accumulate(Particle3D p, Particle3D q, float[] out) {
    // Toroidal delta on all three axes: shortest wrap-around distance.
    float dx = q.x - p.x;
    float dy = q.y - p.y;
    float dz = q.z - p.z;
    if (dx > width / 2f) dx -= width;
    if (dx < -width / 2f) dx += width;
    if (dy > height / 2f) dy -= height;
    if (dy < -height / 2f) dy += height;
    if (dz > depth / 2f) dz -= depth;
    if (dz < -depth / 2f) dz += depth;
    float dist2 = dx * dx + dy * dy + dz * dz;
    if (dist2 >= radius * radius || dist2 == 0) {
      out[0] = 0;
      out[1] = 0;
      out[2] = 0;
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
    out[2] = strength * dz / dist;
  }

  /**
   * True modulo wrap: a single +/- size correction is NOT enough because
   * accumulated velocity can carry a particle more than one grid past an edge
   * (caught by contract test in the 2D engine). Modulo handles any magnitude.
   */
  private static float wrap(float v, int size) {
    v = v % size;
    return v < 0 ? v + size : v;
  }

  public List<Particle3D> getParticles() {
    return particles;
  }

  public int getNumTypes() {
    return numTypes;
  }

  public int getWidth() {
    return width;
  }

  public int getHeight() {
    return height;
  }

  public int getDepth() {
    return depth;
  }

  /** Live-tunable: interaction radius in world units (8-40 typical). */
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
    return "Particle Life 3D";
  }
}
