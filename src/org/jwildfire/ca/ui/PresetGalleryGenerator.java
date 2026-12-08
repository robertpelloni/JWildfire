package org.jwildfire.ca.ui;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Properties;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

/**
 * Batch-renders every shipped preset to a thumbnail plus an index page
 * (IDEAS.md: "Preset gallery generator ... doubles as a regression corpus
 * for the golden-image harness"). Headless: drives the same
 * applyPreset/tick pipeline the UI uses, no Swing surface needed.
 */
public final class PresetGalleryGenerator {

  private PresetGalleryGenerator() {
  }

  /**
   * Renders every *.properties in {@code presetsDir} to {@code outDir}:
   * one 128px PNG thumbnail each plus index.html. Returns the count.
   */
  public static int generate(File presetsDir, File outDir, int steps) throws IOException {
    File[] files = presetsDir.listFiles((d, name) -> name.endsWith(".properties"));
    if (files == null || files.length == 0) {
      throw new IOException("no preset files in " + presetsDir);
    }
    Arrays.sort(files);
    if (!outDir.isDirectory() && !outDir.mkdirs()) {
      throw new IOException("cannot create output dir " + outDir);
    }
    VoCEnginePanel panel = new VoCEnginePanel();
    StringBuilder rows = new StringBuilder();
    int count = 0;
    for (File file : files) {
      Properties props = new Properties();
      try (FileInputStream in = new FileInputStream(file)) {
        props.load(in);
      }
      if (!panel.applyPreset(props)) {
        continue;
      }
      int[] argb = panel.tickAndGetArgb(steps);
      int side = (int) Math.sqrt(argb.length);
      if (side * side != argb.length || side < 1) {
        continue;
      }
      BufferedImage img = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
      img.setRGB(0, 0, side, side, argb, 0, side);
      BufferedImage thumb = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
      Graphics2D g = thumb.createGraphics();
      g.drawImage(img, 0, 0, 128, 128, null);
      g.dispose();
      String base = file.getName().replace(".properties", "");
      ImageIO.write(thumb, "png", new File(outDir, base + ".png"));
      rows.append("  <div class=\"preset\"><a href=\"").append(base).append(".png\">")
          .append("<img src=\"").append(base).append(".png\" width=\"128\" height=\"128\"/></a>")
          .append("<div class=\"name\">").append(base).append("</div>")
          .append("<div class=\"engine\">").append(panel.currentEngineLabel()).append("</div></div>\n");
      count++;
    }
    String html = "<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\"/>"
        + "<title>VoC Engine Lab preset gallery</title>\n"
        + "<style>body{background:#101828;color:#cfe;font-family:sans-serif}"
        + ".preset{display:inline-block;margin:8px;text-align:center;vertical-align:top}"
        + ".name{font-size:12px}.engine{font-size:10px;color:#8ac}</style></head><body>\n"
        + "<h1>VoC Engine Lab preset gallery</h1>\n"
        + "<p>" + count + " presets rendered by PresetGalleryGenerator.</p>\n"
        + rows + "</body></html>\n";
    Files.write(new File(outDir, "index.html").toPath(), html.getBytes(StandardCharsets.UTF_8));
    return count;
  }

  /** CLI: renders presets/ into presets/gallery/ by default. */
  public static void main(String[] args) throws Exception {
    File presetsDir = new File(args.length > 0 ? args[0] : "presets");
    File outDir = new File(args.length > 1 ? args[1] : "presets/gallery");
    int count = generate(presetsDir, outDir, 60);
    System.out.println("[preset-gallery] rendered " + count + " presets to " + outDir);
  }
}
