package org.jwildfire.ca.fluid;

/**
 * 3D Lattice Boltzmann fluid on the D3Q19 lattice (19 velocities: rest, 6 face
 * and 12 edge neighbors) with BGK collision and fullway bounce-back on walls
 * and obstacles. This is the 3D counterpart of {@link LatticeBoltzmannEngine}
 * (D2Q9) — the last missing Phase 2 fluid target ("LBM 3D D3Q19").
 *
 * Why D3Q19 and not D3Q15/D3Q27: D3Q19 is the standard accuracy/cost sweet
 * spot for 3D isothermal flow — D3Q15 loses rotational symmetry in the stress
 * tensor (visible as lattice artifacts in swirls), D3Q27 costs 42% more per
 * cell for gains invisible at preview resolution.
 *
 * Units are lattice units throughout (cell spacing = 1, time step = 1);
 * viscosity enters only through tau: nu = (tau - 0.5) / 3.
 *
 * The grid is deliberately kept small (<= 64^3) — the Engine Lab renders a
 * density projection, and 64^3 * 19 floats = 12.5MB is the practical ceiling
 * for a preview that must keep ticking at ~30fps alongside the UI.
 */
public class LatticeBoltzmann3DEngine {

  // D3Q19 velocity set: index -> (dx, dy, dz)
  private static final int[] DX = { 0, 1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0 };
  private static final int[] DY = { 0, 0, 0, 1, -1, 0, 0, 1, -1, -1, 1, 0, 0, 0, 0, 1, -1, 1, -1 };
  private static final int[] DZ = { 0, 0, 0, 0, 0, 1, -1, 0, 0, 0, 0, 1, -1, -1, 1, 1, -1, -1, 1 };
  // Opposite direction index for bounce-back: pairs (1,2) (3,4) (5,6) (7,8) (9,10) (11,12) (13,14) (15,16) (17,18)
  private static final int[] OPP = { 0, 2, 1, 4, 3, 6, 5, 8, 7, 10, 9, 12, 11, 14, 13, 16, 15, 18, 17 };
  private static final float[] WEIGHT = {
      1f / 3f,
      1f / 18f, 1f / 18f, 1f / 18f, 1f / 18f, 1f / 18f, 1f / 18f,
      1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f,
      1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f, 1f / 36f };

  private int width, height, depth;
  private float[] f;      // distributions, 19 * n interleaved as f[dir * n + cell]
  private float[] fNext;
  private float[] rho;
  private float[] ux, uy, uz;
  private boolean[] obstacle;
  private float tau = 1.0f;   // relaxation time (nu = (tau - 0.5)/3)
  private float forceX = 0.008f; // constant body force -> drives the flow

  public void init(int width, int height, int depth) {
    this.width = width;
    this.height = height;
    this.depth = depth;
    int n = width * height * depth;
    f = new float[19 * n];
    fNext = new float[19 * n];
    rho = new float[n];
    ux = new float[n];
    uy = new float[n];
    uz = new float[n];
    obstacle = new boolean[n];
    // Uniform rest state (rho = 1, u = 0)
    for (int cell = 0; cell < n; cell++) {
      for (int d = 0; d < 19; d++) {
        f[d * n + cell] = WEIGHT[d];
      }
      rho[cell] = 1.0f;
    }
  }

  /** Bounce-back obstacle at one cell (the Engine Lab drops a sphere here). */
  public void addObstacle(int x, int y, int z) {
    if (x >= 0 && x < width && y >= 0 && y < height && z >= 0 && z < depth) {
      obstacle[index(x, y, z)] = true;
    }
  }

  /** Convenience: solid sphere obstacle of given radius at (cx,cy,cz). */
  public void addSphereObstacle(int cx, int cy, int cz, int radius) {
    for (int z = 0; z < depth; z++) {
      for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
          int dx = x - cx, dy = y - cy, dz = z - cz;
          if (dx * dx + dy * dy + dz * dz <= radius * radius) {
            obstacle[index(x, y, z)] = true;
          }
        }
      }
    }
  }

  public void step() {
    int n = width * height * depth;
    // --- collision (BGK) with a constant body force in +x ---
    for (int cell = 0; cell < n; cell++) {
      if (obstacle[cell]) {
        continue;
      }
      float r = rho[cell];
      float vx = ux[cell], vy = uy[cell], vz = uz[cell];
      float u2 = vx * vx + vy * vy + vz * vz;
      float omega = 1.0f / tau;
      for (int d = 0; d < 19; d++) {
        float cu = DX[d] * vx + DY[d] * vy + DZ[d] * vz;
        float feq = WEIGHT[d] * r * (1.0f + 3.0f * cu + 4.5f * cu * cu - 1.5f * u2);
        int idx = d * n + cell;
        f[idx] += omega * (feq - f[idx]);
        // Split body force term (Guo-style simplification: shift x-velocities)
        f[idx] += WEIGHT[d] * 3.0f * forceX * DX[d];
      }
    }

    // --- streaming with fullway bounce-back ---
    java.util.Arrays.fill(fNext, 0f);
    for (int z = 0; z < depth; z++) {
      for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
          int cell = index(x, y, z);
          if (obstacle[cell]) {
            continue;
          }
          for (int d = 0; d < 19; d++) {
            float pop = f[d * n + cell];
            int tx = x + DX[d], ty = y + DY[d], tz = z + DZ[d];
            if (tx < 0 || tx >= width || ty < 0 || ty >= height || tz < 0 || tz >= depth
                || obstacle[index(tx, ty, tz)]) {
              // Wall/obstacle: reflect into the opposite direction at this cell
              fNext[OPP[d] * n + cell] += pop;
            } else {
              fNext[d * n + index(tx, ty, tz)] += pop;
            }
          }
        }
      }
    }
    float[] tmp = f;
    f = fNext;
    fNext = tmp;

    // --- macroscopic quantities ---
    for (int cell = 0; cell < n; cell++) {
      if (obstacle[cell]) {
        rho[cell] = 1.0f;
        ux[cell] = uy[cell] = uz[cell] = 0;
        continue;
      }
      float r = 0, px = 0, py = 0, pz = 0;
      for (int d = 0; d < 19; d++) {
        float pop = f[d * n + cell];
        r += pop;
        px += pop * DX[d];
        py += pop * DY[d];
        pz += pop * DZ[d];
      }
      rho[cell] = r;
      float inv = r > 1e-6f ? 1.0f / r : 0f;
      ux[cell] = px * inv;
      uy[cell] = py * inv;
      uz[cell] = pz * inv;
    }
  }

  private int index(int x, int y, int z) {
    return (z * height + y) * width + x;
  }

  /** Density field, flattened x-fastest: rho[z * height * width + y * width + x]. */
  public float[] getDensity() {
    return rho;
  }

  public boolean[] getObstacles() {
    return obstacle;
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

  /** Live-tunable: relaxation time tau (0.51-2.0; nu = (tau - 0.5) / 3). */
  public void setTau(float tau) {
    this.tau = Math.min(2.0f, Math.max(0.51f, tau));
  }

  /** Live-tunable: body force driving the flow (+x). 0 = static fluid. */
  public void setForce(float forceX) {
    this.forceX = forceX;
  }

  public String getName() {
    return "Lattice Boltzmann 3D (D3Q19)";
  }
}
