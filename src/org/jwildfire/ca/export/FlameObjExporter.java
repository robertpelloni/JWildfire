package org.jwildfire.ca.export;

import java.io.File;
import java.io.IOException;

/**
 * Exports flame renders - and, generically, any per-frame ARGB source - as
 * textured OBJ+MTL meshes with real emission materials (IDEAS.md: "Finish the
 * OBJ/MTL scope ... flame renders and animation frame sequences as textured
 * meshes (heightfield/displacement OBJ from the z-buffer, flame point clouds
 * with real MTL emission materials)").
 *
 * Two shapes:
 * <ul>
 * <li><b>Heightfield</b>: a W*H grid displaced by luminance. Flame renders
 *   carry no depth buffer, so luminance is the honest displacement source -
 *   the "z-buffer" in the IDEAS entry means exactly this surrogate. Black
 *   pixels still form geometry so the mesh is a closed displacement surface,
 *   and quads (not triangles) keep the grid structure visible on import.</li>
 * <li><b>Point cloud</b>: one vertex per pixel at/above a luminance
 *   threshold, exported as OBJ points (the 1-point-face convention shared
 *   with PointCloudOBJWriter) - the classic "flame particles" import.</li>
 * </ul>
 *
 * Both write through {@link VoCObjExporter} in <b>emission mode</b>, so every
 * material carries a {@code Ke} line next to its {@code Kd} - the flame glow
 * survives import into Blender/MeshLab instead of flattening to diffuse.
 * Pixel coordinates are passed through as-is (x right, y DOWN as in the
 * image); importers that want Y-up should flip at import.
 */
public final class FlameObjExporter {

  private FlameObjExporter() {
  }

  /** Frame source for sequence export: renders frame {@code index} as ARGB. */
  @FunctionalInterface
  public interface FrameSource {
    int[] renderFrame(int index);
  }

  /** Writes one heightfield mesh (<basePath>.obj/.mtl) in emission mode. */
  public static void writeHeightfield(int[] argb, int width, int height, float zScale,
      String basePath) {
    VoCObjExporter.write(heightfield(argb, width, height, zScale), basePath, true);
  }

  /** Writes one point-cloud mesh (<basePath>.obj/.mtl) in emission mode. */
  public static void writePointCloud(int[] argb, int width, int height, float minLuma,
      float zScale, String basePath) {
    VoCObjExporter.write(pointCloud(argb, width, height, minLuma, zScale), basePath, true);
  }

  /**
   * Writes exactly {@code frames} heightfield frames (indices 0..frames-1) as
   * {@code baseName_NNNN.obj/.mtl} pairs into {@code outDir}; returns the
   * count written. {@code frames <= 0} writes nothing and returns 0 - there
   * is no "single current frame" case here (unlike the timeline recorder),
   * because a sequence source is meaningless without an index range.
   */
  public static int writeFrameSequence(FrameSource source, int frames, int width, int height,
      float zScale, File outDir, String baseName) throws IOException {
    if (source == null) {
      throw new IOException("no frame source");
    }
    if (baseName == null || baseName.trim().isEmpty()) {
      throw new IOException("empty output base name");
    }
    if (width <= 0 || height <= 0) {
      throw new IOException("bad frame size " + width + "x" + height);
    }
    if (frames <= 0) {
      return 0;
    }
    if (!outDir.isDirectory() && !outDir.mkdirs()) {
      throw new IOException("cannot create output dir " + outDir);
    }
    for (int i = 0; i < frames; i++) {
      int[] argb = source.renderFrame(i);
      if (argb == null || argb.length != width * height) {
        throw new IOException("frame " + i + " is "
            + (argb == null ? "null" : argb.length + " px") + ", expected " + (width * height));
      }
      String basePath = new File(outDir,
          baseName + "_" + String.format("%04d", i)).getPath();
      VoCObjExporter.write(heightfield(argb, width, height, zScale), basePath, true);
    }
    return frames;
  }

  /**
   * W*H grid vertices (z = luminance * zScale) with one quad per grid cell.
   * Count contract (tested): vertices = w*h, quads = (w-1)*(h-1) for w,h >= 2.
   */
  static ObjGeometry heightfield(int[] argb, int width, int height, float zScale) {
    checkDims(argb, width, height);
    ObjGeometry geo = new ObjGeometry();
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int p = argb[y * width + x];
        float r = ((p >> 16) & 0xFF) / 255f;
        float g = ((p >> 8) & 0xFF) / 255f;
        float b = (p & 0xFF) / 255f;
        geo.addVertex(x, y, luma(r, g, b) * zScale, r, g, b);
      }
    }
    for (int y = 0; y + 1 < height; y++) {
      for (int x = 0; x + 1 < width; x++) {
        int a = y * width + x;
        geo.addQuad(a, a + 1, a + width + 1, a + width);
      }
    }
    return geo;
  }

  /** One vertex per pixel with luminance >= minLuma (0..1), z = luma * zScale. */
  static ObjGeometry pointCloud(int[] argb, int width, int height, float minLuma, float zScale) {
    checkDims(argb, width, height);
    ObjGeometry geo = new ObjGeometry();
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int p = argb[y * width + x];
        float r = ((p >> 16) & 0xFF) / 255f;
        float g = ((p >> 8) & 0xFF) / 255f;
        float b = (p & 0xFF) / 255f;
        float l = luma(r, g, b);
        if (l >= minLuma) {
          geo.addPoint(x, y, l * zScale, r, g, b);
        }
      }
    }
    return geo;
  }

  private static void checkDims(int[] argb, int width, int height) {
    if (argb == null || width <= 0 || height <= 0 || argb.length != width * height) {
      throw new IllegalArgumentException("frame is "
          + (argb == null ? "null" : argb.length + " px") + ", expected " + (width * height));
    }
  }

  /** Rec.709 luma - the standard perceptual brightness weights. */
  private static float luma(float r, float g, float b) {
    return 0.2126f * r + 0.7152f * g + 0.0722f * b;
  }
}
