package org.jwildfire.ca;

import org.jwildfire.ca.abm.ParticleLife3DEngine;
import org.jwildfire.ca.abm.ParticleLifeEngine;
import org.jwildfire.ca.export.ObjGeometry;
import org.jwildfire.ca.fluid.SphFluidEngine;
import org.jwildfire.ca.ui.VoCEngineAdapters;
import org.jwildfire.ca.ui.VoCEngineAdapters.VoCEngineAdapter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the VoC engines wired into the Engine Lab UI.
 *
 * These lock the behavior the UI depends on: init sizes the state buffer,
 * tick() advances without corrupting it, randomize() keeps the buffer size,
 * and getGridState() stays a flat width*height array. Before these existed
 * (verified 2026-12-08) all 16 engines were untested dead code; this is the
 * regression floor that makes the UI wiring safe to evolve.
 */
public class VoCEngineContractTest {

  private static final int W = 24;
  private static final int H = 16;

  /** All 2D CA engines the Engine Lab lists, as uniform adapters. */
  private static List<VoCEngineAdapter> gridEngines() {
    List<VoCEngineAdapter> out = new ArrayList<>();
    out.add(new VoCEngineAdapters.GridCAAdapter(new ConwayLifeEngine(), VoCEngineAdapters::conwayPalette));
    out.add(new VoCEngineAdapters.GridCAAdapter(new ElementaryCAEngine(), VoCEngineAdapters::grayPalette));
    out.add(new VoCEngineAdapters.GridCAAdapter(new CyclicCAEngine(), VoCEngineAdapters.huePalette(16)));
    out.add(new VoCEngineAdapters.GridCAAdapter(new GrayScottEngine(), VoCEngineAdapters::grayPalette));
    out.add(new VoCEngineAdapters.GridCAAdapter(new HodgepodgeEngine(), VoCEngineAdapters::grayPalette));
    out.add(new VoCEngineAdapters.GridCAAdapter(new TuringPatternEngine(), VoCEngineAdapters::grayPalette));
    return out;
  }

  @Test
  public void testParticleLifeContract() {
    VoCEngineAdapters.ParticleLifeAdapter engine = new VoCEngineAdapters.ParticleLifeAdapter();
    engine.setNumParticles(150);
    engine.setNumTypes(3);
    engine.init(W, H);
    for (int i = 0; i < 5; i++) {
      engine.tick();
    }
    assertEquals(W * H, engine.getArgb().length, "Particle Life buffer is width*height");

    // Particles must stay inside the torus after ticking (wrap-around works)
    ParticleLifeEngine raw = (ParticleLifeEngine) engine.backend();
    for (ParticleLifeEngine.Particle p : raw.getParticles()) {
      assertTrue(p.x >= 0 && p.x < W, "particle x in bounds");
      assertTrue(p.y >= 0 && p.y < H, "particle y in bounds");
    }

    // randomize() re-rolls the matrix/types but must not change the buffer shape
    engine.randomize();
    assertEquals(W * H, engine.getArgb().length, "buffer survives randomize");

    // Live-tunable knobs accept their ranges without corrupting state
    raw.setRadius(30);
    raw.setBeta(0.4f);
    raw.setFriction(0.5f);
    engine.tick();
    assertEquals(W * H, engine.getArgb().length, "buffer stable after retune");
  }

  @Test
  public void testParticleLife3DContract() {
    VoCEngineAdapters.ParticleLife3DAdapter engine = new VoCEngineAdapters.ParticleLife3DAdapter();
    engine.setNumParticles(150);
    engine.setNumTypes(3);
    engine.init(W, H);
    for (int i = 0; i < 5; i++) {
      engine.tick();
    }
    assertEquals(W * H, engine.getArgb().length, "Particle Life 3D buffer is width*height");

    // Particles must stay inside the 3D torus after ticking (wrap on all axes;
    // the 2D engine's single-correction wrap bug was exactly this escape)
    ParticleLife3DEngine raw = (ParticleLife3DEngine) engine.backend();
    assertTrue(raw.getDepth() >= 8, "volume has depth");
    for (ParticleLife3DEngine.Particle3D p : raw.getParticles()) {
      assertTrue(p.x >= 0 && p.x < raw.getWidth(), "particle x in bounds");
      assertTrue(p.y >= 0 && p.y < raw.getHeight(), "particle y in bounds");
      assertTrue(p.z >= 0 && p.z < raw.getDepth(), "particle z in bounds");
    }

    // randomize() re-rolls the matrix/types but must not change the buffer shape
    engine.randomize();
    assertEquals(W * H, engine.getArgb().length, "buffer survives randomize");

    // Live-tunable knobs accept their ranges without corrupting state
    raw.setRadius(30);
    raw.setBeta(0.4f);
    raw.setFriction(0.5f);
    engine.tick();
    assertEquals(W * H, engine.getArgb().length, "buffer stable after retune");

    // Export gives one point per particle in volume coordinates
    ObjGeometry geo = engine.exportGeometry();
    assertEquals(raw.getParticles().size(), geo.points.size(), "one exported point per particle");
  }

  @Test
  public void testGridEnginesFulfillContract() {
    for (VoCEngineAdapter engine : gridEngines()) {
      engine.init(W, H);
      assertNotNull(engine.getName(), "engine name");

      for (int i = 0; i < 5; i++) {
        engine.tick();
      }
      int[] argb = engine.getArgb();
      assertEquals(W * H, argb.length, engine.getName() + ": buffer is width*height");

      // randomize() must not change the buffer geometry the preview relies on
      engine.randomize();
      assertEquals(W * H, engine.getArgb().length, engine.getName() + ": buffer survives randomize");
    }
  }

  @Test
  public void testRawGridStateLength() {
    // The raw engines (pre-adapter) must expose flat int[w*h] states: the whole
    // rendering pipeline assumes a row-major flattened grid.
    CellularAutomataEngine[] engines = {
        new ConwayLifeEngine(), new ElementaryCAEngine(), new CyclicCAEngine(),
        new GrayScottEngine(), new HodgepodgeEngine(), new TuringPatternEngine()
    };
    for (CellularAutomataEngine e : engines) {
      e.init(W, H);
      e.tick();
      assertEquals(W * H, e.getGridState().length, e.getName() + ": flat state grid");
    }
  }

  @Test
  public void testGrayScottTunableParameters() {
    GrayScottEngine e = new GrayScottEngine();
    e.init(W, H);
    e.setFeedRate(0.055f);
    e.setKillRate(0.062f);
    e.tick();
    // Parameter changes must not break the display contract
    assertEquals(W * H, e.getGridState().length);
  }

  @Test
  public void testElementaryCARuleBounds() {
    ElementaryCAEngine e = new ElementaryCAEngine();
    e.init(W, H);
    for (int rule : new int[] { 0, 30, 90, 110, 255 }) {
      e.setRule(rule);
      e.tick();
      assertEquals(W * H, e.getGridState().length, "rule " + rule);
    }
  }

  @Test
  public void testAdaptersRenderUniformBuffers() {
    // Every adapter family the Engine Lab shows must return exactly width*height
    // ARGB pixels after init, including the non-grid families.
    List<VoCEngineAdapter> all = new ArrayList<>(gridEngines());
    all.add(new VoCEngineAdapters.BoidsAdapter());
    all.add(new VoCEngineAdapters.PhysarumAdapter());
    all.add(new VoCEngineAdapters.FluidAdapter());
    all.add(new VoCEngineAdapters.AttractorAdapter(new org.jwildfire.ca.math.LorenzAttractorEngine()));
    all.add(new VoCEngineAdapters.AttractorAdapter(new org.jwildfire.ca.math.RosslerAttractorEngine()));

    for (VoCEngineAdapter engine : all) {
      engine.init(W, H);
      engine.tick();
      int[] argb = engine.getArgb();
      assertEquals(W * H, argb.length, engine.getName() + ": adapter ARGB buffer");
      engine.randomize();
      assertEquals(W * H, engine.getArgb().length, engine.getName() + ": buffer survives randomize");
    }
  }

  @Test
  public void test3DLifeVolumeMip() {
    VoCEngineAdapter engine = new VoCEngineAdapters.Grid3DSliceAdapter(new Life3DEngine(),
        VoCEngineAdapters::conwayPalette);
    engine.init(W, H);
    engine.tick();
    assertEquals(W * H, engine.getArgb().length, "3D volume MIP renders width*height");
    // MIP must observe off-plane activity: advance further and require the
    // buffer to stay well-formed across ticks (a slice view would silently
    // miss everything outside z=depth/2; MIP aggregates the whole volume).
    for (int i = 0; i < 10; i++) {
      engine.tick();
    }
    assertEquals(W * H, engine.getArgb().length, "buffer stable across ticks");
  }

  @Test
  public void testAttractorProjectionStaysInBounds() {
    VoCEngineAdapter engine = new VoCEngineAdapters.AttractorAdapter(new org.jwildfire.ca.math.LorenzAttractorEngine());
    engine.init(W, H);
    for (int i = 0; i < 200; i++) {
      engine.tick();
    }
    int[] argb = engine.getArgb();
    assertEquals(W * H, argb.length);
    // The trace must have marked at least one pixel (projection lands in-frame)
    boolean anyMarked = false;
    for (int px : argb) {
      if (px != 0xFF101828) {
        anyMarked = true;
        break;
      }
    }
    assertTrue(anyMarked, "attractor trace projected into the viewport");
  }

  @Test
  public void testSphFluidContract() {
    VoCEngineAdapters.SphFluidAdapter engine = new VoCEngineAdapters.SphFluidAdapter();
    engine.setNumParticles(120);
    engine.init(W, H);
    for (int i = 0; i < 10; i++) {
      engine.tick();
    }
    assertEquals(W * H, engine.getArgb().length, "SPH buffer is width*height");

    // SPH uses a bounded box (walls with restitution), not a torus: every
    // particle must remain inside [0,W) x [0,H) after integration.
    SphFluidEngine raw = (SphFluidEngine) engine.backend();
    for (SphFluidEngine.FluidParticle p : raw.getParticles()) {
      assertTrue(p.x >= 0 && p.x < W, "fluid particle x inside walls");
      assertTrue(p.y >= 0 && p.y < H, "fluid particle y inside walls");
    }

    // randomize() re-rolls velocities without changing the buffer geometry
    engine.randomize();
    assertEquals(W * H, engine.getArgb().length, "buffer survives randomize");

    // Live-tunable knobs accept their ranges without corrupting state
    raw.setRadius(20);
    raw.setViscosity(0.4f);
    raw.setGravity(120);
    engine.tick();
    assertEquals(W * H, engine.getArgb().length, "buffer stable after retune");
  }

  @Test
  public void testLbm3DContract() {
    VoCEngineAdapters.LatticeBoltzmann3DAdapter engine = new VoCEngineAdapters.LatticeBoltzmann3DAdapter();
    engine.init(W, H);
    for (int i = 0; i < 5; i++) {
      engine.tick();
    }
    assertEquals(W * H, engine.getArgb().length, "3D LBM MIP buffer is width*height");

    org.jwildfire.ca.fluid.LatticeBoltzmann3DEngine raw =
        (org.jwildfire.ca.fluid.LatticeBoltzmann3DEngine) engine.backend();
    int n = raw.getWidth() * raw.getHeight() * raw.getDepth();
    assertEquals(n, raw.getDensity().length, "density field covers the whole volume");

    // The adapter drops a sphere obstacle at init; MIP must render its silhouette
    boolean anyObstacle = false;
    for (boolean b : raw.getObstacles()) {
      if (b) {
        anyObstacle = true;
        break;
      }
    }
    assertTrue(anyObstacle, "sphere obstacle present");

    // LBM stability contract: densities must stay finite and positive
    for (float d : raw.getDensity()) {
      assertTrue(Float.isFinite(d) && d > 0, "density finite and positive");
    }

    // randomize() restarts the experiment without changing buffer geometry
    engine.randomize();
    assertEquals(W * H, engine.getArgb().length, "buffer survives randomize");

    // Live-tunable knobs accept their ranges without corrupting state
    raw.setTau(1.5f);
    raw.setForce(0.02f);
    engine.tick();
    assertEquals(W * H, engine.getArgb().length, "buffer stable after retune");
  }

  @Test
  public void testMultiphaseSphContract() {
    VoCEngineAdapters.SphFluidAdapter engine = new VoCEngineAdapters.SphFluidAdapter();
    engine.setNumParticles(200);
    engine.init(W, H);
    SphFluidEngine raw = (SphFluidEngine) engine.backend();
    for (int i = 0; i < 10; i++) {
      engine.tick();
    }
    assertEquals(W * H, engine.getArgb().length, "SPH buffer is width*height");

    // Both phases present (default 50/50 split), all particles bounded, and
    // densities stay finite/positive through the per-phase EOS
    int phase0 = 0, phase1 = 0;
    for (SphFluidEngine.FluidParticle p : raw.getParticles()) {
      assertTrue(p.x >= 0 && p.x < W, "particle x in bounds");
      assertTrue(p.y >= 0 && p.y < H, "particle y in bounds");
      assertTrue(Float.isFinite(p.density) && p.density > 0, "density finite and positive");
      assertTrue(p.phase == 0 || p.phase == 1, "phase tag in {0,1}");
      if (p.phase == 0) {
        phase0++;
      }
      else {
        phase1++;
      }
    }
    assertTrue(phase0 > 0 && phase1 > 0, "both phases present after default split");

    // Live-tunable mixing/viscosity accept their ranges without corrupting state
    raw.setMixing(0.8f);
    raw.setViscosity(0.4f);
    engine.tick();
    assertEquals(W * H, engine.getArgb().length, "buffer stable after retune");
  }
}
