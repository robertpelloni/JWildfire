package org.jwildfire.ca.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.jwildfire.render.RenderHarness;
import org.junit.jupiter.api.Test;

/**
 * Contract for {@link FlameObjExporter}: geometry counts follow the grid
 * formulas, the OBJ/MTL pair is structurally valid (mtllib/usemtl agreement,
 * 1-based indices), emission materials carry Ke lines while the legacy
 * non-emission writer does not, frame sequences follow the exact-count
 * contract, and identical inputs produce identical bytes.
 */
public class FlameObjExportTest {

  private static final int W = 32;
  private static final int H = 24;

  private static File outDir(String name) throws IOException {
    File dir = new File("build", "flameobj-test-" + name + "-" + System.nanoTime());
    if (!dir.mkdirs()) {
      throw new IOException("cannot create " + dir);
    }
    return dir;
  }

  private static String read(String path) throws IOException {
    return new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8);
  }

  private static long count(String text, String prefix) {
    long n = 0;
    for (String line : text.split("\r?\n")) {
      if (line.startsWith(prefix)) {
        n++;
      }
    }
    return n;
  }

  @Test
  public void heightfieldFromDeterministicFlameHasGridCounts() throws IOException {
    int[] argb = RenderHarness.renderPixels(RenderHarness.fixedFlame(), W, H);
    File dir = outDir("hf");
    String base = new File(dir, "flame").getPath();
    FlameObjExporter.writeHeightfield(argb, W, H, 20f, base);

    String obj = read(base + ".obj");
    String mtl = read(base + ".mtl");
    // Grid formula: w*h vertices, (w-1)*(h-1) quads, each quad 4 indices.
    assertEquals(W * H, count(obj, "v "));
    assertEquals((W - 1) * (H - 1), count(obj, "f "));
    assertTrue(obj.contains("mtllib flame.mtl"), "OBJ must reference its MTL");
    assertTrue(obj.contains("usemtl "), "OBJ must bind materials");
    // Emission materials: every newmtl block gains a Ke line.
    assertEquals(count(mtl, "newmtl "), count(mtl, "Ke "));
    // Quad faces carry 4 vertex indices (f a b c d).
    for (String line : obj.split("\r?\n")) {
      if (line.startsWith("f ")) {
        assertEquals(5, line.trim().split("\\s+").length, "quad face must have 4 indices: " + line);
      }
    }
  }

  @Test
  public void pointCloudThresholdFiltersExactly() throws IOException {
    int[] argb = new int[W * H];
    int lit = 0;
    for (int i = 0; i < argb.length; i++) {
      // Half white (luma 1.0), half black (luma 0.0).
      boolean white = (i % 2 == 0);
      argb[i] = white ? 0xFFFFFFFF : 0xFF000000;
      if (white) {
        lit++;
      }
    }
    File dir = outDir("pc");
    String base = new File(dir, "cloud").getPath();
    FlameObjExporter.writePointCloud(argb, W, H, 0.5f, 10f, base);

    String obj = read(base + ".obj");
    String mtl = read(base + ".mtl");
    assertEquals(lit, count(obj, "v "), "only pixels at/above threshold become vertices");
    assertEquals(lit, count(obj, "f "), "points export as 1-point faces");
    assertEquals(count(mtl, "newmtl "), count(mtl, "Ke "));
  }

  @Test
  public void frameSequenceFollowsExactCountContract() throws IOException {
    FlameObjExporter.FrameSource gradient = index -> {
      int[] px = new int[W * H];
      int shade = (index * 30) & 0xFF;
      java.util.Arrays.fill(px, 0xFF000000 | (shade << 16) | (shade << 8) | shade);
      return px;
    };
    File dir = outDir("seq");
    assertEquals(7, FlameObjExporter.writeFrameSequence(gradient, 7, W, H, 5f, dir, "frame"));
    for (int i = 0; i < 7; i++) {
      assertTrue(new File(dir, "frame_" + String.format("%04d", i) + ".obj").isFile(),
          "missing frame " + i);
      assertTrue(new File(dir, "frame_" + String.format("%04d", i) + ".mtl").isFile(),
          "missing frame " + i);
    }
    // frames <= 0 writes nothing at all.
    File dirZero = outDir("seq0");
    assertEquals(0, FlameObjExporter.writeFrameSequence(gradient, 0, W, H, 5f, dirZero, "f"));
    assertEquals(0, dirZero.list().length, "no files for zero frames");
  }

  @Test
  public void identicalInputsProduceIdenticalBytes() throws IOException {
    int[] argb = RenderHarness.renderPixels(RenderHarness.fixedFlame(), W, H);
    File dirA = outDir("detA");
    File dirB = outDir("detB");
    FlameObjExporter.writeHeightfield(argb, W, H, 20f, new File(dirA, "same").getPath());
    FlameObjExporter.writeHeightfield(argb, W, H, 20f, new File(dirB, "same").getPath());
    byte[] a = Files.readAllBytes(new File(dirA, "same.obj").toPath());
    byte[] b = Files.readAllBytes(new File(dirB, "same.obj").toPath());
    assertEquals(a.length, b.length);
    assertTrue(java.util.Arrays.equals(a, b), "same input must serialize to identical OBJ");
  }

  @Test
  public void legacyWriterStaysNonEmissive() throws IOException {
    // Backward-compat guard: the Engine Lab export path (write without the
    // emission flag) must not sprout Ke lines from this task's overload.
    ObjGeometry geo = new ObjGeometry();
    geo.addPoint(0, 0, 0, 1f, 0f, 0f);
    File dir = outDir("legacy");
    String base = new File(dir, "legacy").getPath();
    VoCObjExporter.write(geo, base);
    assertTrue(!read(base + ".mtl").contains("Ke "), "non-emission write must stay Kd/Ka only");
    // ...while the emission overload does add them.
    String base2 = new File(dir, "emissive").getPath();
    VoCObjExporter.write(geo, base2, true);
    assertTrue(read(base2 + ".mtl").contains("Ke "), "emission write must add Ke");
  }

  @Test
  public void badInputsFailLoudly() throws IOException {
    File dir = outDir("bad");
    assertThrows(IllegalArgumentException.class,
        () -> FlameObjExporter.heightfield(new int[3], 2, 2, 1f));
    assertThrows(IOException.class,
        () -> FlameObjExporter.writeFrameSequence(null, 2, W, H, 1f, dir, "n"));
    assertThrows(IOException.class,
        () -> FlameObjExporter.writeFrameSequence(i -> new int[W * H], 2, W, H, 1f, dir, " "));
    FlameObjExporter.FrameSource wrongSize = i -> new int[4];
    assertThrows(IOException.class,
        () -> FlameObjExporter.writeFrameSequence(wrongSize, 1, W, H, 1f, dir, "w"));
  }
}
