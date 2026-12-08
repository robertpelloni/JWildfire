package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.jwildfire.ca.ConwayLifeEngine;
import org.jwildfire.ca.Life3DEngine;
import org.jwildfire.ca.export.ObjGeometry;
import org.jwildfire.ca.export.VoCObjExporter;
import org.jwildfire.ca.math.LorenzAttractorEngine;
import org.jwildfire.ca.ui.VoCEngineAdapters.AttractorAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.Grid3DSliceAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.GridCAAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Export-path contract: engine state -> {@link ObjGeometry} -> OBJ + MTL pair.
 * Guards the pieces importers depend on: 1-based indices, mtllib/usemtl
 * agreement between the two files, full-volume voxel export (not the preview's
 * MIP slice), and the bounded-material overflow fallback.
 */
public class VoCObjExportTest {

  @Test
  public void testVoxelExportCoversFullVolume() {
    Grid3DSliceAdapter adapter = new Grid3DSliceAdapter(new Life3DEngine(), VoCEngineAdapters::conwayPalette);
    adapter.init(24, 16);
    adapter.randomize();
    for (int i = 0; i < 5; i++) {
      adapter.tick();
    }
    ObjGeometry geo = adapter.exportGeometry();
    assertFalse(geo.isEmpty(), "voxel export must produce geometry");
    assertTrue(geo.lines.isEmpty(), "voxel export is points only");
    boolean sawOffZ0 = false;
    for (float[] v : geo.vertices) {
      assertTrue(v[0] >= 0 && v[0] < 24, "x in viewport");
      assertTrue(v[1] >= 0 && v[1] < 16, "y in viewport");
      assertTrue(v[2] >= 0, "z non-negative");
      if (v[2] > 0) {
        sawOffZ0 = true;
      }
    }
    // FULL volume, not the z=0 slice the old preview showed
    assertTrue(sawOffZ0, "export must include voxels above the z=0 plane");
    for (float[] c : geo.colors) {
      for (float comp : c) {
        assertTrue(comp >= 0f && comp <= 1f, "color channels normalized");
      }
    }
  }

  @Test
  public void testGrid2DExportIsPlanar() {
    GridCAAdapter adapter = new GridCAAdapter(new ConwayLifeEngine(), VoCEngineAdapters::conwayPalette);
    adapter.init(32, 32);
    adapter.randomize();
    for (int i = 0; i < 3; i++) {
      adapter.tick();
    }
    ObjGeometry geo = adapter.exportGeometry();
    assertFalse(geo.isEmpty(), "2D CA export must produce geometry");
    for (float[] v : geo.vertices) {
      assertEquals(0f, v[2], "2D cells live on the z=0 plane");
    }
  }

  @Test
  public void testAttractorTraceExportsAsPolyline() {
    AttractorAdapter adapter = new AttractorAdapter(new LorenzAttractorEngine());
    adapter.init(64, 48);
    for (int i = 0; i < 50; i++) {
      adapter.tick();
    }
    ObjGeometry geo = adapter.exportGeometry();
    assertEquals(50, geo.vertices.size(), "one vertex per recorded step");
    assertEquals(49, geo.lines.size(), "polyline connects consecutive steps");
    for (int i = 0; i < geo.lines.size(); i++) {
      assertEquals(i, geo.lines.get(i)[0], "segment start");
      assertEquals(i + 1, geo.lines.get(i)[1], "segment end");
    }
  }

  @Test
  public void testObjMtlRoundTrip(@TempDir Path tmp) throws Exception {
    ObjGeometry geo = new ObjGeometry();
    geo.addPoint(1, 2, 3, 1f, 0f, 0f);
    geo.addPoint(4, 5, 6, 0f, 1f, 0f);
    int a = geo.addVertex(0, 0, 0, 0f, 0f, 1f);
    int b = geo.addVertex(9, 9, 9, 0f, 0f, 1f);
    geo.addLineSegment(a, b);

    VoCObjExporter.write(geo, tmp.resolve("engine").toString());
    String obj = new String(Files.readAllBytes(tmp.resolve("engine.obj")), StandardCharsets.UTF_8);
    String mtl = new String(Files.readAllBytes(tmp.resolve("engine.mtl")), StandardCharsets.UTF_8);

    assertTrue(obj.contains("mtllib engine.mtl"), "OBJ references its MTL");
    assertTrue(obj.contains("v 1.0000 2.0000 3.0000 1.0000 0.0000 0.0000"), "vertex with inline color");
    assertTrue(obj.contains("f 1"), "1-based point face");
    assertTrue(obj.contains("l 3 4"), "1-based polyline element");
    assertTrue(mtl.contains("newmtl mat0"), "red material declared");
    assertTrue(mtl.contains("newmtl mat2"), "blue material declared");
    assertTrue(mtl.contains("Kd 1.0000 0.0000 0.0000"), "diffuse matches vertex color");
  }

  @Test
  public void testMaterialCapFallsBackToVertexColor(@TempDir Path tmp) throws Exception {
    ObjGeometry geo = new ObjGeometry();
    // 200 distinct quantized colors > the 128-material cap -> overflow fallback
    for (int i = 0; i < 200; i++) {
      geo.addPoint(i, 0, 0, (i % 20) * 0.05f, (i / 20) * 0.05f, 0.5f);
    }
    VoCObjExporter.write(geo, tmp.resolve("many").toString());
    String obj = new String(Files.readAllBytes(tmp.resolve("many.obj")), StandardCharsets.UTF_8);
    String mtl = new String(Files.readAllBytes(tmp.resolve("many.mtl")), StandardCharsets.UTF_8);

    assertTrue(obj.contains("usemtl vertexcolor"), "overflow uses the fallback material");
    assertFalse(obj.contains("usemtl mat"), "no matN slots may leak into the overflow OBJ");
    assertTrue(mtl.contains("newmtl vertexcolor"), "MTL declares the fallback material");
    // OBJ and MTL must agree on the material set (1 declaration = 1 fallback)
    assertEquals(2, mtl.split("newmtl", -1).length, "exactly one newmtl in fallback MTL");
  }

  @Test
  public void testEmptyGeometryWritesValidFiles(@TempDir Path tmp) throws Exception {
    ObjGeometry geo = new ObjGeometry();
    VoCObjExporter.write(geo, tmp.resolve("empty").toString());
    String obj = new String(Files.readAllBytes(tmp.resolve("empty.obj")), StandardCharsets.UTF_8);
    String mtl = new String(Files.readAllBytes(tmp.resolve("empty.mtl")), StandardCharsets.UTF_8);
    assertTrue(obj.contains("mtllib empty.mtl"), "even an empty export names its MTL");
    assertFalse(obj.contains("\nv "), "no vertices for empty geometry");
    assertFalse(mtl.contains("newmtl"), "no materials for empty geometry");
  }
}
