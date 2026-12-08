package org.jwildfire.ca.fluid;

import java.util.List;

import org.jwildfire.ca.fluid.SphFluidEngine.FluidParticle;

/**
 * Headless metrics for the fluid engines (the metrics-overlay gap in the
 * IDEAS.md fluid entry): mean/max speed, cross-section throughput, and a
 * coarse speed profile. All outputs are finite; empty or garbage input
 * degrades to zeros, never NaN.
 */
public final class FluidMetrics {

  public final double meanSpeed;
  public final double maxSpeed;
  /** Net downstream flux across the mid-column (LBM) or mean drift (SPH). */
  public final double throughput;
  /** Mean speed sampled across 8 equal bins along the x axis. */
  public final double[] profile;

  private FluidMetrics(double meanSpeed, double maxSpeed, double throughput, double[] profile) {
    this.meanSpeed = meanSpeed;
    this.maxSpeed = maxSpeed;
    this.throughput = throughput;
    this.profile = profile;
  }

  private static final FluidMetrics ZERO =
      new FluidMetrics(0, 0, 0, new double[8]);

  /** Empty/invalid-state metrics (all zeros). */
  public static FluidMetrics empty() {
    return ZERO;
  }

  /**
   * LBM2D metrics from {@code LatticeBoltzmannEngine.getVelocity()}: the
   * interleaved (ux, uy) per cell, already physical (divided by rho).
   * Throughput = mean ux over the middle column (positive = downstream).
   */
  public static FluidMetrics fromVelocityField(float[] velocity, int width, int height) {
    if (velocity == null || velocity.length < 2 || width < 1 || height < 1) {
      return ZERO;
    }
    int cells = Math.min(width * height, velocity.length / 2);
    double sumSpeed = 0, maxSpeed = 0, colFlux = 0;
    int colCount = 0;
    double[] binSum = new double[8];
    long[] binCount = new long[8];
    int midCol = width / 2;
    for (int i = 0; i < cells; i++) {
      float ux = velocity[2 * i];
      float uy = velocity[2 * i + 1];
      if (!Float.isFinite(ux) || !Float.isFinite(uy)) {
        continue;
      }
      double speed = Math.hypot(ux, uy);
      sumSpeed += speed;
      maxSpeed = Math.max(maxSpeed, speed);
      int x = i % width;
      int bin = Math.min(7, x * 8 / width);
      binSum[bin] += speed;
      binCount[bin]++;
      if (x == midCol) {
        colFlux += ux;
        colCount++;
      }
    }
    double[] profile = new double[8];
    for (int b = 0; b < 8; b++) {
      profile[b] = binCount[b] == 0 ? 0 : binSum[b] / binCount[b];
    }
    return new FluidMetrics(
        cells == 0 ? 0 : sumSpeed / cells,
        maxSpeed,
        colCount == 0 ? 0 : colFlux / colCount,
        profile);
  }

  /**
   * SPH metrics from particle velocities. Throughput = mean vx (net drift).
   */
  public static FluidMetrics fromParticles(List<FluidParticle> particles, int width) {
    if (particles == null || particles.isEmpty() || width < 1) {
      return ZERO;
    }
    double sumSpeed = 0, maxSpeed = 0, drift = 0;
    double[] binSum = new double[8];
    long[] binCount = new long[8];
    int n = 0;
    for (FluidParticle p : particles) {
      if (p == null || !Float.isFinite(p.vx) || !Float.isFinite(p.vy)) {
        continue;
      }
      double speed = Math.hypot(p.vx, p.vy);
      sumSpeed += speed;
      maxSpeed = Math.max(maxSpeed, speed);
      drift += p.vx;
      n++;
      if (Float.isFinite(p.x)) {
        int bin = Math.max(0, Math.min(7, (int) (p.x * 8 / width)));
        binSum[bin] += speed;
        binCount[bin]++;
      }
    }
    if (n == 0) {
      return ZERO;
    }
    double[] profile = new double[8];
    for (int b = 0; b < 8; b++) {
      profile[b] = binCount[b] == 0 ? 0 : binSum[b] / binCount[b];
    }
    return new FluidMetrics(sumSpeed / n, maxSpeed, drift / n, profile);
  }
}
