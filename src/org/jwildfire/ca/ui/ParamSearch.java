package org.jwildfire.ca.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.function.IntBinaryOperator;

/**
 * Headless param-search core for the Engine Lab: random-restart sweeps that
 * rank engine parameter sets by how "interesting" the resulting state looks,
 * measured as edge density (mean absolute luminance gradient between
 * neighbors). No Swing here - the panel supplies a {@link Probe}, tests
 * supply fakes.
 */
public final class ParamSearch {

  private ParamSearch() {
  }

  /** What the search needs from an engine: params in, pixels out. */
  public interface Probe {
    void setParams(int[] values);

    /** Re-seed engine state (fresh noise) without changing params. */
    void reseed();

    void step(int steps);

    /** Row-major ARGB pixels of the current state. */
    int[] getArgb();

    int width();

    int height();
  }

  /** One search result: the params that produced a high-scoring state. */
  public static final class Candidate {
    public final int[] params;
    public final double score;
    public final int[] argb;
    public final int width;
    public final int height;

    Candidate(int[] params, double score, int[] argb, int width, int height) {
      this.params = params.clone();
      this.score = score;
      this.argb = argb.clone();
      this.width = width;
      this.height = height;
    }
  }

  /**
   * Edge density: mean absolute luminance difference against the right and
   * bottom neighbors. A blank or flat field scores ~0; texture, spirals and
   * labyrinths score high. (Blank < checkerboard is pinned by contract test.)
   */
  public static double edgeDensity(int[] argb, int width, int height) {
    if (width < 2 || height < 2) {
      return 0.0;
    }
    IntBinaryOperator lum = (x, y) -> {
      int p = argb[y * width + x];
      return (((p >> 16) & 0xFF) + ((p >> 8) & 0xFF) + (p & 0xFF)) / 3;
    };
    long total = 0;
    long count = 0;
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int l = lum.applyAsInt(x, y);
        if (x + 1 < width) {
          total += Math.abs(l - lum.applyAsInt(x + 1, y));
          count++;
        }
        if (y + 1 < height) {
          total += Math.abs(l - lum.applyAsInt(x, y + 1));
          count++;
        }
      }
    }
    return count == 0 ? 0.0 : (double) total / count;
  }

  /**
   * Random-restart sweep: draw uniform random params within [min, max], run
   * the engine for {@code steps} steps from a fresh seed, score the state,
   * and keep the top {@code topN} candidates (descending score).
   *
   * Fully deterministic for a given seed and probe behavior.
   */
  public static List<Candidate> search(Probe probe, int[] min, int[] max,
      int restarts, int steps, int topN, long seed) {
    if (min.length != max.length) {
      throw new IllegalArgumentException("min/max length mismatch");
    }
    Random random = new Random(seed);
    List<Candidate> best = new ArrayList<>();
    for (int r = 0; r < restarts; r++) {
      int[] params = new int[min.length];
      for (int i = 0; i < params.length; i++) {
        int lo = Math.min(min[i], max[i]);
        int hi = Math.max(min[i], max[i]);
        params[i] = lo + (hi == lo ? 0 : random.nextInt(hi - lo + 1));
      }
      probe.setParams(params);
      probe.reseed();
      probe.step(steps);
      int[] argb = probe.getArgb();
      double score = edgeDensity(argb, probe.width(), probe.height());
      best.add(new Candidate(params, score, argb, probe.width(), probe.height()));
      best.sort(Comparator.comparingDouble((Candidate c) -> c.score).reversed());
      while (best.size() > topN) {
        best.remove(best.size() - 1);
      }
    }
    return best;
  }
}
