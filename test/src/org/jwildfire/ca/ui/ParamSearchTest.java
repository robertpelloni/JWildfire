package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Contract for the Engine Lab param-search core: fitness sanity (blank <
 * checkerboard), top-N retention order, in-range params, and same-seed
 * determinism.
 */
public class ParamSearchTest {

  /** Fake probe whose output is a pure function of params + seed. */
  private static final class FakeProbe implements ParamSearch.Probe {
    int[] params = new int[1];
    long seed;
    int width = 32;
    int height = 32;

    @Override
    public void setParams(int[] values) {
      this.params = values.clone();
    }

    @Override
    public void reseed() {
      seed++;
    }

    @Override
    public void step(int steps) {
      // state is computed on demand in getArgb
    }

    @Override
    public int[] getArgb() {
      // params[0] controls edge density directly: a checkerboard whose
      // square size shrinks as params[0] grows (more edges = higher score).
      int[] argb = new int[width * height];
      int cell = Math.max(1, 32 - params[0]);
      for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
          boolean on = ((x / cell) + (y / cell)) % 2 == 0;
          argb[y * width + x] = on ? 0xFFFFFFFF : 0xFF000000;
        }
      }
      return argb;
    }

    @Override
    public int width() {
      return width;
    }

    @Override
    public int height() {
      return height;
    }
  }

  @Test
  public void testBlankScoresBelowCheckerboard() {
    int[] blank = new int[32 * 32];
    int[] checker = new int[32 * 32];
    for (int y = 0; y < 32; y++) {
      for (int x = 0; x < 32; x++) {
        checker[y * 32 + x] = ((x + y) % 2 == 0) ? 0xFFFFFFFF : 0xFF000000;
      }
    }
    double blankScore = ParamSearch.edgeDensity(blank, 32, 32);
    double checkerScore = ParamSearch.edgeDensity(checker, 32, 32);
    assertEquals(0.0, blankScore, 1e-9, "blank field has zero edge density");
    assertTrue(checkerScore > 100.0, "checkerboard is dense in edges: " + checkerScore);
    assertTrue(checkerScore > blankScore);
  }

  @Test
  public void testTopNRetentionSortedDescendingAndInRange() {
    FakeProbe probe = new FakeProbe();
    List<ParamSearch.Candidate> results =
        ParamSearch.search(probe, new int[] { 0 }, new int[] { 31 }, 40, 1, 5, 42L);
    assertEquals(5, results.size(), "topN candidates retained");
    for (int i = 1; i < results.size(); i++) {
      assertTrue(results.get(i - 1).score >= results.get(i).score, "sorted descending");
    }
    for (ParamSearch.Candidate c : results) {
      assertTrue(c.params[0] >= 0 && c.params[0] <= 31, "params within [min,max]");
    }
    // FakeProbe scores monotonically with params[0], so the winner is a max.
    assertEquals(31, results.get(0).params[0], "top candidate found the dense end");
  }

  @Test
  public void testSameSeedIsDeterministic() {
    FakeProbe probe = new FakeProbe();
    List<ParamSearch.Candidate> a =
        ParamSearch.search(probe, new int[] { 0, 5 }, new int[] { 20, 15 }, 10, 1, 3, 7L);
    List<ParamSearch.Candidate> b =
        ParamSearch.search(probe, new int[] { 0, 5 }, new int[] { 20, 15 }, 10, 1, 3, 7L);
    assertEquals(a.size(), b.size());
    for (int i = 0; i < a.size(); i++) {
      assertEquals(a.get(i).params[0], b.get(i).params[0], "same seed: identical params");
      assertEquals(a.get(i).params[1], b.get(i).params[1], "same seed: identical params");
      assertEquals(a.get(i).score, b.get(i).score, 1e-9, "same seed: identical scores");
    }
  }

  @Test
  public void testDegenerateRangeIsHandled() {
    FakeProbe probe = new FakeProbe();
    List<ParamSearch.Candidate> results =
        ParamSearch.search(probe, new int[] { 7 }, new int[] { 7 }, 5, 1, 3, 1L);
    assertEquals(3, results.size());
    for (ParamSearch.Candidate c : results) {
      assertEquals(7, c.params[0], "fixed range clamps to the only value");
    }
  }
}
