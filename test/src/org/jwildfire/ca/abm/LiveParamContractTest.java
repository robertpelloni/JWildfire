package org.jwildfire.ca.abm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.jwildfire.ca.Life3DEngine;

/**
 * Contract for the first-class params wired into the Engine Lab form
 * (Life 3D birth/survival ranges, Boids flocking knobs, Physarum sensor
 * knobs): every setter clamps to its documented range, and every engine stays
 * stable (finite state, still stepping) when driven to the extremes.
 */
public class LiveParamContractTest {

  // --- Life 3D: birth/survival ranges --------------------------------------

  @Test
  public void testLife3DRangesClampAndOrder() {
    Life3DEngine engine = new Life3DEngine();
    engine.setBirthRange(30, -5);
    int[] birth = engine.getBirthRange();
    assertEquals(0, birth[0], "low clamped to 0");
    assertEquals(26, birth[1], "high clamped to 26");

    // Reversed input comes back ordered (low <= high).
    engine.setSurvivalRange(20, 3);
    int[] surv = engine.getSurvivalRange();
    assertEquals(3, surv[0]);
    assertEquals(20, surv[1]);
  }

  @Test
  public void testLife3DStepStableAtExtremeRules() {
    Life3DEngine engine = new Life3DEngine();
    engine.init(24, 24, 24);
    // Maximal rule: everything is born and survives (grid must saturate at 1).
    engine.setBirthRange(0, 26);
    engine.setSurvivalRange(0, 26);
    for (int i = 0; i < 20; i++) {
      engine.tick();
    }
    int[] grid = engine.getGridState();
    boolean anyAlive = false;
    for (int v : grid) {
      assertTrue(v == 0 || v == 1, "state stays binary");
      anyAlive |= v == 1;
    }
    assertTrue(anyAlive, "maximal rule keeps cells alive");

    // Minimal rule: nothing is ever born or survives (grid must die out).
    engine.setBirthRange(26, 26);
    engine.setSurvivalRange(26, 26);
    for (int i = 0; i < 30; i++) {
      engine.tick();
    }
    grid = engine.getGridState();
    for (int v : grid) {
      assertEquals(0, v, "impossible rule dies out");
    }
  }

  // --- Boids: flocking knobs -----------------------------------------------

  @Test
  public void testBoidKnobsClamp() {
    BoidEngine engine = new BoidEngine();
    engine.init(300, 300, 50);
    engine.setMaxSpeed(9999);
    engine.setMaxForce(-1);
    engine.setPerceptionRadius(0);
    engine.setSeparationWeight(100);
    engine.setAlignmentWeight(-100);
    engine.setCohesionWeight(1000);
    // No accessors: the contract is that clamping keeps step() finite below.
    for (int i = 0; i < 30; i++) {
      engine.step();
    }
    for (BoidEngine.Boid b : engine.getBoids()) {
      assertTrue(Float.isFinite(b.x) && Float.isFinite(b.y), "position stays finite at extreme knobs");
      assertTrue(Float.isFinite(b.vx) && Float.isFinite(b.vy), "velocity stays finite at extreme knobs");
    }
  }

  @Test
  public void testBoidZeroWeightsStillStep() {
    BoidEngine engine = new BoidEngine();
    engine.init(300, 300, 50);
    engine.setSeparationWeight(0);
    engine.setAlignmentWeight(0);
    engine.setCohesionWeight(0);
    for (int i = 0; i < 30; i++) {
      engine.step();
    }
    for (BoidEngine.Boid b : engine.getBoids()) {
      assertTrue(Float.isFinite(b.x) && Float.isFinite(b.y));
    }
  }

  // --- Physarum: sensor knobs -----------------------------------------------

  @Test
  public void testPhysarumKnobsClampAndStep() {
    PhysarumEngine engine = new PhysarumEngine();
    engine.init(200, 200, 200);
    // Drive every knob past its bound in both directions.
    engine.setSensorAngle(-10);
    engine.setSensorDist(0);
    engine.setStepSize(0);
    engine.setTurnSpeed(99);
    engine.setDecayRate(2);
    engine.setDiffuseRate(-3);
    for (int i = 0; i < 30; i++) {
      engine.step();
    }
    float[] trail = engine.getTrailMap();
    for (float t : trail) {
      assertTrue(Float.isFinite(t), "trail stays finite at extreme knobs");
    }

    // Opposite extremes: full fan, max blur, near-permanent trails.
    engine.setSensorAngle(1000);
    engine.setSensorDist(1000);
    engine.setStepSize(1000);
    engine.setTurnSpeed(1000);
    engine.setDecayRate(1);
    engine.setDiffuseRate(1);
    for (int i = 0; i < 30; i++) {
      engine.step();
    }
    trail = engine.getTrailMap();
    for (float t : trail) {
      assertTrue(Float.isFinite(t), "trail stays finite at opposite extremes");
    }
  }
}
