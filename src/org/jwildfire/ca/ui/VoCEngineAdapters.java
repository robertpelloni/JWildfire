package org.jwildfire.ca.ui;

import org.jwildfire.ca.CellularAutomata3DEngine;
import org.jwildfire.ca.CellularAutomataEngine;
import org.jwildfire.ca.export.ObjGeometry;
import org.jwildfire.ca.abm.BoidEngine;
import org.jwildfire.ca.abm.ParticleLife3DEngine;
import org.jwildfire.ca.abm.ParticleLifeEngine;
import org.jwildfire.ca.abm.PhysarumEngine;
import org.jwildfire.ca.fluid.LatticeBoltzmann3DEngine;
import org.jwildfire.ca.fluid.LatticeBoltzmannEngine;
import org.jwildfire.ca.fluid.SphFluidEngine;
import org.jwildfire.ca.math.AttractorEngine;

/**
 * Adapter layer normalizing the heterogeneous VoC engine APIs (grid CA, 3D CA,
 * agent-based, fluid, attractors) behind one rendering contract so the Engine Lab
 * UI can drive every engine with a single code path.
 *
 * Why adapters instead of forcing one interface onto the engines: the engines were
 * ported straight from VoC with their natural APIs (init/tick vs init/step,
 * int[] states vs float[] densities vs agent lists). Rewriting the engines would
 * risk the verified simulation math; adapters keep that math untouched and confine
 * all presentation mapping (state -> ARGB pixel) to this one file.
 */
public final class VoCEngineAdapters {

  private VoCEngineAdapters() {
    // static holder only
  }

  /** Uniform contract the UI renders and ticks. */
  public interface VoCEngineAdapter {
    String getName();

    /** (Re)allocate engine state for a w*h viewport. */
    void init(int width, int height);

    /** Advance exactly one generation/step. */
    void tick();

    /** Re-seed the current state without reallocating. */
    void randomize();

    /** Current view as width*height packed ARGB pixels (length set by last init). */
    int[] getArgb();

    /**
     * The wrapped engine object, so the parameter form can bind engine-specific
     * knobs (rule numbers, reaction constants) without per-engine UI classes.
     */
    Object backend();

    /**
     * Geometry snapshot for OBJ/MTL export (cell/voxel points, trajectory
     * polylines). Default: empty — the Export button reports "nothing to
     * export" for adapters that do not override this.
     */
    default ObjGeometry exportGeometry() {
      return new ObjGeometry();
    }
  }

  /** Palette mapping for discrete cell-state integers -> ARGB. */
  @FunctionalInterface
  public interface StatePalette {
    int toArgb(int state);
  }

  // ---------------------------------------------------------------- 2D CA

  /** Wraps any {@link CellularAutomataEngine} (Conway, Elementary, CyclicCA, Gray-Scott, Hodgepodge, Turing). */
  public static final class GridCAAdapter implements VoCEngineAdapter {
    private final CellularAutomataEngine engine;
    private final StatePalette palette;
    private int width;
    private int height;

    public GridCAAdapter(CellularAutomataEngine engine, StatePalette palette) {
      this.engine = engine;
      this.palette = palette;
    }

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      engine.init(width, height);
      engine.randomize();
    }

    @Override
    public void tick() {
      engine.tick();
    }

    @Override
    public void randomize() {
      engine.randomize();
    }

    @Override
    public int[] getArgb() {
      int[] state = engine.getGridState();
      int[] out = new int[width * height];
      int n = Math.min(state.length, out.length);
      for (int i = 0; i < n; i++) {
        out[i] = palette.toArgb(state[i]);
      }
      return out;
    }

    @Override
    public ObjGeometry exportGeometry() {
      // Live cells as colored points on the z=0 plane.
      ObjGeometry geo = new ObjGeometry();
      int[] state = engine.getGridState();
      int n = Math.min(state.length, width * height);
      for (int i = 0; i < n; i++) {
        if (state[i] != 0) {
          float[] c = toRgb(palette.toArgb(state[i]));
          geo.addPoint(i % width, i / width, 0, c[0], c[1], c[2]);
        }
      }
      return geo;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- 3D CA

  /**
   * Renders a {@link CellularAutomata3DEngine} volume as a maximum-intensity
   * projection (MIP): each pixel takes the brightest state along its Z column.
   * MIP shows all activity in the volume at O(width*height*depth) cost — far
   * cheaper than the raymarcher (which lives in RaymarchingVisualizer) while
   * still honest about the full 3D state, unlike the earlier middle-slice view
   * that hid everything off-plane.
   */
  public static final class Grid3DSliceAdapter implements VoCEngineAdapter {
    private final CellularAutomata3DEngine engine;
    private final StatePalette palette;
    private int width;
    private int height;
    private int depth;

    public Grid3DSliceAdapter(CellularAutomata3DEngine engine, StatePalette palette) {
      this.engine = engine;
      this.palette = palette;
    }

    @Override
    public String getName() {
      return engine.getName() + " (volume MIP)";
    }

    @Override
    public void init(int width, int height) {
      // Cube-ish volume: depth follows the viewport's shorter side, capped so a
      // 512x512 viewport does not allocate 512^3 = 134M cells on a UI reset.
      this.width = width;
      this.height = height;
      this.depth = Math.max(8, Math.min(64, Math.min(width, height) / 4));
      engine.init(width, height, depth);
    }

    @Override
    public void tick() {
      engine.tick();
    }

    @Override
    public void randomize() {
      // 3D interface has no randomize(): re-init with the same size re-rolls state.
      init(width, height);
    }

    @Override
    public int[] getArgb() {
      int[] vol = engine.getGridState();
      // MIP pass: brightest raw state down each Z column wins the pixel. The
      // raw-state buffer uses 0 = empty for every engine in the registry, so
      // plain int comparison is a correct "intensity" ordering here.
      int[] brightest = new int[width * height];
      for (int z = 0; z < depth; z++) {
        int sliceBase = z * width * height;
        for (int i = 0; i < brightest.length && sliceBase + i < vol.length; i++) {
          if (vol[sliceBase + i] > brightest[i]) {
            brightest[i] = vol[sliceBase + i];
          }
        }
      }
      int[] out = new int[width * height];
      for (int i = 0; i < out.length; i++) {
        out[i] = palette.toArgb(brightest[i]);
      }
      return out;
    }

    @Override
    public ObjGeometry exportGeometry() {
      // Export the FULL voxel set (not the MIP projection — the export is for
      // 3D use; the MIP is only how the 2D preview flattens it).
      ObjGeometry geo = new ObjGeometry();
      int[] vol = engine.getGridState();
      int plane = width * height;
      for (int z = 0; z < depth; z++) {
        int base = z * plane;
        for (int i = 0; i < plane && base + i < vol.length; i++) {
          if (vol[base + i] != 0) {
            float[] c = toRgb(palette.toArgb(vol[base + i]));
            geo.addPoint(i % width, i / width, z, c[0], c[1], c[2]);
          }
        }
      }
      return geo;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- ABM

  /** Renders BoidEngine agents as bright points on a dark field. */
  public static final class BoidsAdapter implements VoCEngineAdapter {
    private final BoidEngine engine = new BoidEngine();
    private int width;
    private int height;
    private int numBoids = 200;

    public void setNumBoids(int numBoids) {
      this.numBoids = Math.max(1, numBoids);
    }

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      engine.init(width, height, numBoids);
    }

    @Override
    public void tick() {
      engine.step();
    }

    @Override
    public void randomize() {
      init(width, height);
    }

    @Override
    public int[] getArgb() {
      int[] out = new int[width * height];
      java.util.Arrays.fill(out, 0xFF101828);
      for (BoidEngine.Boid b : engine.getBoids()) {
        int x = (int) b.x % width;
        int y = (int) b.y % height;
        if (x < 0) x += width;
        if (y < 0) y += height;
        out[y * width + x] = 0xFF7FD4FF;
      }
      return out;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  /** Renders the Physarum chemoattractant trail map as a heat gradient. */
  public static final class PhysarumAdapter implements VoCEngineAdapter, FieldView {
    private final PhysarumEngine engine = new PhysarumEngine();
    private boolean heatmap;

    @Override public boolean supportsHeatmap() { return true; }
    @Override public void setHeatmap(boolean on) { this.heatmap = on; }
    @Override public boolean isHeatmap() { return heatmap; }
    private int width;
    private int height;
    private int numAgents = 400;

    public void setNumAgents(int numAgents) {
      this.numAgents = Math.max(1, numAgents);
    }

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      engine.init(width, height, numAgents);
    }

    @Override
    public void tick() {
      engine.step();
    }

    @Override
    public void randomize() {
      init(width, height);
    }

    @Override
    public int[] getArgb() {
      if (heatmap) {
        return FieldPalette.toArgb(engine.getTrailMap(), FieldPalette.HEAT_RAMP);
      }
      float[] trail = engine.getTrailMap();
      int[] out = new int[width * height];
      int n = Math.min(trail.length, out.length);
      for (int i = 0; i < n; i++) {
        int v = (int) (Math.min(1.0f, trail[i]) * 255.0f);
        out[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
      }
      return out;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- Fluid

  /** Renders LatticeBoltzmannEngine density as a blue-white field. */
  public static final class FluidAdapter implements VoCEngineAdapter, FieldView {
    private final LatticeBoltzmannEngine engine = new LatticeBoltzmannEngine();
    private boolean heatmap;

    @Override public boolean supportsHeatmap() { return true; }
    @Override public void setHeatmap(boolean on) { this.heatmap = on; }
    @Override public boolean isHeatmap() { return heatmap; }
    private int width;
    private int height;

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      engine.init(width, height);
    }

    @Override
    public void tick() {
      engine.step();
    }

    @Override
    public void randomize() {
      // LBM equilibrium state is deterministic; re-init and drop one obstacle so
      // the flow has something to interact with and the reset is visible.
      init(width, height);
      engine.addObstacle(width / 2, height / 2);
    }

    @Override
    public int[] getArgb() {
      if (heatmap) {
        return FieldPalette.toArgb(engine.getDensity(), FieldPalette.HEAT_RAMP);
      }
      float[] density = engine.getDensity();
      int[] out = new int[width * height];
      int n = Math.min(density.length, out.length);
      for (int i = 0; i < n; i++) {
        // Density hovers around 1.0 at rest; amplify deviations for visibility.
        int v = clamp255((density[i] - 0.5f) * 512.0f);
        out[i] = 0xFF000000 | (v << 16) | (v << 8) | 0xFF;
      }
      return out;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- Attractors

  /**
   * Accumulates the attractor trajectory as a fading point trace in the viewport.
   * Projection uses (x, z): the classic Lorenz "butterfly" silhouette.
   */
  public static final class AttractorAdapter implements VoCEngineAdapter {
    private final AttractorEngine engine;
    private int width;
    private int height;
    private int[] canvas;
    /** Raw trajectory kept for OBJ polyline export (engine coordinates). */
    private final java.util.List<float[]> trace = new java.util.ArrayList<>();
    private static final int MAX_TRACE = 200_000;

    public AttractorAdapter(AttractorEngine engine) {
      this.engine = engine;
    }

    @Override
    public String getName() {
      return engine.getName() + " attractor";
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      this.canvas = new int[width * height];
      randomize();
    }

    @Override
    public void tick() {
      engine.step();
      // Keep the raw trajectory for OBJ polyline export.
      if (trace.size() < MAX_TRACE) {
        trace.add(new float[] { (float) engine.getX(), (float) engine.getY(), (float) engine.getZ() });
      }
      if (canvas == null) {
        return;
      }
      // Lorenz/Rossler live roughly in x∈[-20,20], z∈[0,50]; project to pixels.
      int px = (int) ((engine.getX() + 25.0) / 50.0 * width);
      int py = (int) ((50.0 - engine.getZ()) / 50.0 * height);
      if (px >= 0 && px < width && py >= 0 && py < height) {
        canvas[py * width + px] = 0xFF7FD4FF;
      }
    }

    @Override
    public void randomize() {
      java.util.Arrays.fill(canvas, 0xFF101828);
      trace.clear();
      // Small non-zero start: (0,0,0) is a fixed point for both attractors.
      engine.init(0.1, 0.0, 0.0);
    }

    @Override
    public int[] getArgb() {
      return canvas.clone();
    }

    @Override
    public ObjGeometry exportGeometry() {
      // Polyline in raw engine coordinates — the canonical 3D shape of the
      // attractor, not the 2D pixel projection the preview shows.
      ObjGeometry geo = new ObjGeometry();
      if (trace.isEmpty()) {
        return geo;
      }
      float[] p0 = trace.get(0);
      int prev = geo.addVertex(p0[0], p0[1], p0[2], 0.5f, 0.8f, 1.0f);
      for (int i = 1; i < trace.size(); i++) {
        float[] p = trace.get(i);
        int cur = geo.addVertex(p[0], p[1], p[2], 0.5f, 0.8f, 1.0f);
        geo.addLineSegment(prev, cur);
        prev = cur;
      }
      return geo;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- Particle Life

  /**
   * Renders {@link ParticleLifeEngine} particles as type-colored points on a
   * dark field. Hue-per-type (matching the CyclicCA palette) makes the
   * asymmetric matrix dynamics readable — same-type clustering vs chasing
   * behavior is the whole point of the visualization.
   */
  public static final class ParticleLifeAdapter implements VoCEngineAdapter {
    private final ParticleLifeEngine engine = new ParticleLifeEngine();
    private int width;
    private int height;
    private int numParticles = 600;
    private int numTypes = 4;

    public void setNumParticles(int numParticles) {
      this.numParticles = Math.max(10, numParticles);
    }

    public void setNumTypes(int numTypes) {
      this.numTypes = Math.max(2, Math.min(12, numTypes));
    }

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      engine.init(width, height, numParticles, numTypes);
    }

    @Override
    public void tick() {
      engine.step();
    }

    @Override
    public void randomize() {
      // Matrix + type re-roll without reallocating particle positions.
      engine.randomize();
    }

    @Override
    public int[] getArgb() {
      int[] out = new int[width * height];
      java.util.Arrays.fill(out, 0xFF101828);
      int types = engine.getNumTypes();
      for (ParticleLifeEngine.Particle p : engine.getParticles()) {
        int x = (int) p.x % width;
        int y = (int) p.y % height;
        if (x < 0) x += width;
        if (y < 0) y += height;
        float hue = (p.type % Math.max(2, types)) / (float) Math.max(2, types);
        out[y * width + x] = 0xFF000000 | (java.awt.Color.HSBtoRGB(hue, 0.85f, 1.0f) & 0xFFFFFF);
      }
      return out;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- Particle Life 3D

  /**
   * Particle Life in a toroidal volume. The preview is a brightness-modulated
   * volume MIP (consistent with Grid3DSliceAdapter/LatticeBoltzmann3DAdapter):
   * particles nearer the top of the volume project brighter, so MIP naturally
   * resolves the front-most particle per column while type hues survive the
   * flattening.
   */
  public static final class ParticleLife3DAdapter implements VoCEngineAdapter {
    private final ParticleLife3DEngine engine = new ParticleLife3DEngine();
    private int width;
    private int height;
    private int numParticles = 600;
    private int numTypes = 4;

    public void setNumParticles(int numParticles) {
      this.numParticles = Math.max(10, numParticles);
    }

    public void setNumTypes(int numTypes) {
      this.numTypes = Math.max(2, Math.min(12, numTypes));
    }

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      // Modest volume, same depth policy as the other 3D previews so every
      // 3D engine in the Lab flattens identically.
      int depth = Math.max(16, Math.min(48, Math.min(width, height) / 3));
      engine.init(width, height, depth, numParticles, numTypes);
    }

    @Override
    public void tick() {
      engine.step();
    }

    @Override
    public void randomize() {
      // Matrix + type re-roll without reallocating particle positions.
      engine.randomize();
    }

    @Override
    public int[] getArgb() {
      int w = engine.getWidth(), h = engine.getHeight(), d = engine.getDepth();
      int[] out = new int[width * height];
      java.util.Arrays.fill(out, 0xFF101828);
      int types = engine.getNumTypes();
      // Per-column MIP over z: brightness is z-modulated so the projection picks
      // the front-most occupied voxel, and the winner's type hue colors it.
      for (ParticleLife3DEngine.Particle3D p : engine.getParticles()) {
        int x = (int) p.x % width;
        int y = (int) p.y % height;
        int z = (int) p.z % d;
        if (x < 0) x += width;
        if (y < 0) y += height;
        if (z < 0) z += d;
        if (x >= w || y >= h) {
          continue;
        }
        int idx = y * width + x;
        int brightness = 160 + z * 95 / Math.max(1, d);
        if (brightness > (out[idx] >>> 16 & 0xFF) + (out[idx] >>> 8 & 0xFF) + (out[idx] & 0xFF)) {
          float hue = (p.type % Math.max(2, types)) / (float) Math.max(2, types);
          int rgb = java.awt.Color.HSBtoRGB(hue, 0.85f, 1.0f) & 0xFFFFFF;
          out[idx] = 0xFF000000 | rgb;
        }
      }
      return out;
    }

    @Override
    public ObjGeometry exportGeometry() {
      // Full particle set as colored points in volume coordinates.
      ObjGeometry geo = new ObjGeometry();
      int types = engine.getNumTypes();
      for (ParticleLife3DEngine.Particle3D p : engine.getParticles()) {
        float hue = (p.type % Math.max(2, types)) / (float) Math.max(2, types);
        int rgb = java.awt.Color.HSBtoRGB(hue, 0.85f, 1.0f) & 0xFFFFFF;
        float[] c = toRgb(0xFF000000 | rgb);
        geo.addPoint(p.x, p.y, p.z, c[0], c[1], c[2]);
      }
      return geo;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- SPH fluid

  /**
   * Renders {@link SphFluidEngine} particles with a per-phase hue (phase A
   * blue, phase B amber) brightened by speed (slow = deep hue, fast = white)
   * so the flow structure AND the mixing layer between the two fluids are
   * visible at a glance. Density-based shading alone reads flat in motion;
   * one hue alone hides which fluid is which.
   */
  public static final class SphFluidAdapter implements VoCEngineAdapter {
    private final SphFluidEngine engine = new SphFluidEngine();
    private int width;
    private int height;
    private int numParticles = 800;

    public void setNumParticles(int numParticles) {
      this.numParticles = Math.max(20, numParticles);
    }

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      engine.init(width, height, numParticles);
    }

    @Override
    public void tick() {
      engine.step();
    }

    @Override
    public void randomize() {
      engine.randomize();
    }

    @Override
    public int[] getArgb() {
      int[] out = new int[width * height];
      java.util.Arrays.fill(out, 0xFF0A1428);
      for (SphFluidEngine.FluidParticle p : engine.getParticles()) {
        int x = (int) p.x % width;
        int y = (int) p.y % height;
        if (x < 0) x += width;
        if (y < 0) y += height;
        float speed = (float) Math.sqrt(p.vx * p.vx + p.vy * p.vy);
        int v = clamp255(speed * 12.0f);
        if (p.phase == 0) {
          // Phase A: blue -> white with speed (the original single-phase look)
          out[y * width + x] = 0xFF000000 | (v / 3 << 16) | (v / 2 << 8) | (0x80 + v / 2);
        }
        else {
          // Phase B: amber -> white with speed — the hue split is what makes
          // the miscible-mixing layer readable in the preview
          out[y * width + x] = 0xFF000000 | ((0x80 + v / 2) << 16) | ((0x50 + v / 2) << 8) | (v / 3);
        }
      }
      return out;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- 3D LBM

  /**
   * Renders {@link LatticeBoltzmann3DEngine} density as a maximum-intensity
   * projection over Z (same projection as Grid3DSliceAdapter so the two 3D
   * previews read consistently). Obstacles render as dark cutouts — the
   * silhouette is how you see the wake forming behind them.
   */
  public static final class LatticeBoltzmann3DAdapter implements VoCEngineAdapter, FieldView {
    private final LatticeBoltzmann3DEngine engine = new LatticeBoltzmann3DEngine();
    private boolean heatmap;

    @Override public boolean supportsHeatmap() { return true; }
    @Override public void setHeatmap(boolean on) { this.heatmap = on; }
    @Override public boolean isHeatmap() { return heatmap; }
    private int width;
    private int height;

    @Override
    public String getName() {
      return engine.getName();
    }

    @Override
    public void init(int width, int height) {
      this.width = width;
      this.height = height;
      // Modest volume: density MIP reads well at low depth and 3D LBM is the
      // heaviest engine here (19 populations per cell).
      int depth = Math.max(16, Math.min(48, Math.min(width, height) / 3));
      engine.init(width, height, depth);
      engine.addSphereObstacle(width / 2, height / 2, depth / 2, Math.max(2, width / 12));
    }

    @Override
    public void tick() {
      engine.step();
    }

    @Override
    public void randomize() {
      // Re-init + fresh obstacle: the LBM equilibrium state is deterministic,
      // so "randomize" means "restart the experiment".
      init(width, height);
    }

    @Override
    public int[] getArgb() {
      if (heatmap) {
        // False-color density MIP: same volume projection, heat ramp instead
        // of the blue-tinted plain encoding.
        float[] field = new float[width * height];
        float[] hmRho = engine.getDensity();
        boolean[] hmObs = engine.getObstacles();
        int hw = engine.getWidth(), hh = engine.getHeight(), hd = engine.getDepth();
        for (int y = 0; y < height && y < hh; y++) {
          for (int x = 0; x < width && x < hw; x++) {
            float best = 0;
            for (int z = 0; z < hd; z++) {
              int cell = (z * hh + y) * hw + x;
              if (!hmObs[cell] && hmRho[cell] > best) {
                best = hmRho[cell];
              }
            }
            field[y * width + x] = best;
          }
        }
        return FieldPalette.toArgb(field, FieldPalette.HEAT_RAMP);
      }
      float[] rho = engine.getDensity();
      boolean[] obs = engine.getObstacles();
      int w = engine.getWidth(), h = engine.getHeight(), d = engine.getDepth();
      int[] out = new int[width * height];
      java.util.Arrays.fill(out, 0xFF0A1428);
      for (int y = 0; y < height && y < h; y++) {
        for (int x = 0; x < width && x < w; x++) {
          float best = 0;
          boolean blocked = false;
          for (int z = 0; z < d; z++) {
            int cell = (z * h + y) * w + x;
            if (obs[cell]) {
              blocked = true; // silhouette still shows through MIP
              break;
            }
            if (rho[cell] > best) {
              best = rho[cell];
            }
          }
          if (blocked) {
            out[y * width + x] = 0xFF202838;
          } else {
            // Density hovers near 1.0 at rest; amplify deviations for visibility
            int v = clamp255((best - 0.5f) * 512.0f);
            out[y * width + x] = 0xFF000000 | (v / 3 << 16) | (v / 2 << 8) | 0xFF;
          }
        }
      }
      return out;
    }

    @Override
    public Object backend() {
      return engine;
    }
  }

  // ---------------------------------------------------------------- palettes

  /** Grayscale 0..255 state display (Gray-Scott V density, Turing amplitudes). */
  public static int grayPalette(int state) {
    int v = clamp255(state);
    return 0xFF000000 | (v << 16) | (v << 8) | v;
  }

  /** Binary Conway palette: alive cells glow green, dead stay near-black. */
  public static int conwayPalette(int state) {
    return state != 0 ? 0xFF66FF99 : 0xFF101828;
  }

  /** Hue-per-state palette for multi-state CyclicCA grids. */
  public static StatePalette huePalette(int numStates) {
    return state -> {
      float hue = (state % Math.max(2, numStates)) / (float) Math.max(2, numStates);
      return 0xFF000000 | (java.awt.Color.HSBtoRGB(hue, 0.75f, 1.0f) & 0xFFFFFF);
    };
  }

  private static int clamp255(float v) {
    int i = (int) v;
    return i < 0 ? 0 : Math.min(255, i);
  }

  private static int clamp255(int v) {
    return v < 0 ? 0 : Math.min(255, v);
  }

  /** Unpack a palette ARGB int to 0..1 RGB floats for OBJ export. */
  static float[] toRgb(int argb) {
    return new float[] { ((argb >> 16) & 0xFF) / 255f, ((argb >> 8) & 0xFF) / 255f, (argb & 0xFF) / 255f };
  }
}
