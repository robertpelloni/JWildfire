package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;

import org.junit.jupiter.api.Test;

/**
 * Contract for the preset gallery generator: every shipped preset renders
 * to a valid 128px thumbnail and is listed in the index page.
 */
public class PresetGalleryGeneratorTest {

  @Test
  public void testGalleryCoversAllShippedPresets() throws IOException {
    File presetsDir = new File("presets");
    assumeTrue(presetsDir.isDirectory(), "presets/ not present in this checkout");
    File[] files = presetsDir.listFiles((d, name) -> name.endsWith(".properties"));
    assertNotNull(files);
    assertTrue(files.length > 0, "shipped presets exist");

    Path out = Files.createTempDirectory("preset-gallery");
    int count = PresetGalleryGenerator.generate(presetsDir, out.toFile(), 20);
    assertEquals(files.length, count, "every shipped preset renders");

    String html = new String(Files.readAllBytes(out.resolve("index.html")), StandardCharsets.UTF_8);
    for (File file : files) {
      String base = file.getName().replace(".properties", "");
      File png = new File(out.toFile(), base + ".png");
      assertTrue(png.isFile(), base + " thumbnail written");
      BufferedImage img = ImageIO.read(png);
      assertNotNull(img, base + " thumbnail is a valid PNG");
      assertEquals(128, img.getWidth(), base + " thumbnail width");
      assertEquals(128, img.getHeight(), base + " thumbnail height");
      assertTrue(html.contains(base), base + " listed in index.html");
    }
  }
}
