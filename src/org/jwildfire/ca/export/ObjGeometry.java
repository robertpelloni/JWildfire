package org.jwildfire.ca.export;

import java.util.ArrayList;
import java.util.List;

/**
 * Geometry snapshot of an engine's current state, format-agnostic on purpose:
 * the Engine Lab adapters fill it, the {@link VoCObjExporter} serializes it.
 *
 * Why not write OBJ directly from each adapter: the OBJ+MTL pair has fiddly
 * details (material grouping, index bases, 1-based faces) that belong in ONE
 * writer — the existing PointCloudOBJWriter already shows how duplication
 * drifts (it emits vertex colors but no MTL at all).
 *
 * Contents mirror what the engines actually produce:
 * - points: voxel/cell/particle clouds (exported as 1-point faces, the same
 *   convention PointCloudOBJWriter uses, so existing tooling keeps working);
 * - line segments: attractor trajectories (exported as OBJ `l` elements);
 * - quads: heightfield/displacement faces (exported as OBJ `f a b c d`).
 */
public final class ObjGeometry {

  public final List<float[]> vertices = new ArrayList<>();  // [x, y, z]
  public final List<float[]> colors = new ArrayList<>();    // [r, g, b] in 0..1, per vertex
  public final List<int[]> points = new ArrayList<>();      // {vertexIndex}
  public final List<int[]> lines = new ArrayList<>();       // {startIndex, endIndex}
  public final List<int[]> quads = new ArrayList<>();       // {a, b, c, d} vertex indices

  public int addVertex(float x, float y, float z, float r, float g, float b) {
    vertices.add(new float[] { x, y, z });
    colors.add(new float[] { r, g, b });
    return vertices.size() - 1;
  }

  public void addPoint(float x, float y, float z, float r, float g, float b) {
    points.add(new int[] { addVertex(x, y, z, r, g, b) });
  }

  public void addLineSegment(int startIdx, int endIdx) {
    lines.add(new int[] { startIdx, endIdx });
  }

  /** Four-corner face (heightfield/grid cell), indices into the vertex list. */
  public void addQuad(int a, int b, int c, int d) {
    quads.add(new int[] { a, b, c, d });
  }

  public boolean isEmpty() {
    return vertices.isEmpty();
  }
}
