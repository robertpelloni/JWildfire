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
    for (int i = 0; i < n; i++) {
      Particle p = arr[i];
      float fx = 0, fy = 0;
      for (int j = 0; j < n; j++) {
        if (i == j) {
          continue;
        }
        Particle q = arr[j];
        // Toroidal delta: shortest wrap-around distance, not raw subtraction.
        float dx = q.x - p.x;
        float dy = q.y - p.y;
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
        float shape = d < beta
            ? d / beta - 1.0f                       // repulsive core
            : 1.0f - (d - beta) / (1.0f - beta);    // matrix-scaled lobe
        float strength = maxForce * matrix[p.type][q.type] * shape;
        fx += strength * dx / dist;
        fy += strength * dy / dist;
      }
      p.vx = (p.vx + fx) * (1.0f - friction);
      p.vy = (p.vy + fy) * (1.0f - friction);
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
