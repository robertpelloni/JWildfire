package org.jwildfire.ml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * DatasetGenerator — headless, deterministic, temp-dir based. Verifies the
 * image+caption+manifest layout a LoRA trainer consumes, byte-level
 * reproducibility, and input validation.
 */
public class DatasetGeneratorTest {

  private static DatasetGenerator.Config smallConfig(Path dir, long seed) {
    return new DatasetGenerator.Config(dir, 3, 8, 6, seed,
        List.of("spiral"), List.of("glowing"), List.of("starfield"));
  }

  @Test
  public void testGeneratesPairedImageCaptionManifest(@TempDir Path dir) throws Exception {
    DatasetGenerator generator = new DatasetGenerator();
    DatasetGenerator.Result result = generator.generate(smallConfig(dir, 42));

    assertEquals(3, result.generated());
    assertTrue(Files.isRegularFile(result.manifest()));

    List<String> manifestLines = Files.readAllLines(result.manifest(), StandardCharsets.UTF_8);
    assertEquals(3, manifestLines.size(), "one manifest line per sample");
    for (int i = 0; i < 3; i++) {
      String stem = String.format("sample_%06d", i);
      Path png = dir.resolve(stem + ".png");
      Path txt = dir.resolve(stem + ".txt");
      assertTrue(Files.isRegularFile(png), "image " + i);
      assertTrue(Files.isRegularFile(txt), "caption " + i);

      BufferedImage image = ImageIO.read(png.toFile());
      assertEquals(8, image.getWidth(), "PNG dims");
      assertEquals(6, image.getHeight(), "PNG dims");

      String caption = Files.readString(txt, StandardCharsets.UTF_8);
      assertTrue(caption.contains("glowing spiral over starfield"), "caption content: " + caption);
      assertTrue(caption.contains("highly detailed"), "caption content: " + caption);

      assertTrue(manifestLines.get(i).contains("\"file\":\"" + stem + ".png\""),
          "manifest pairs file: " + manifestLines.get(i));
      assertTrue(manifestLines.get(i).contains("\"caption\":\""), "manifest pairs caption: " + manifestLines.get(i));
    }
  }

  @Test
  public void testSameSeedIsByteIdentical(@TempDir Path dirA, @TempDir Path dirB) throws Exception {
    DatasetGenerator generator = new DatasetGenerator();
    generator.generate(smallConfig(dirA, 7));
    generator.generate(smallConfig(dirB, 7));

    for (int i = 0; i < 3; i++) {
      String stem = String.format("sample_%06d", i);
      byte[] a = Files.readAllBytes(dirA.resolve(stem + ".png"));
      byte[] b = Files.readAllBytes(dirB.resolve(stem + ".png"));
      assertEquals(a.length, b.length, "PNG length for " + stem);
      assertTrue(java.util.Arrays.equals(a, b), "same seed must reproduce " + stem + " byte-identically");
    }
    assertEquals(Files.readString(dirA.resolve("manifest.jsonl")), Files.readString(dirB.resolve("manifest.jsonl")));
  }

  @Test
  public void testDifferentSeedsDiffer(@TempDir Path dir) throws Exception {
    DatasetGenerator generator = new DatasetGenerator();
    generator.generate(smallConfig(dir, 1));
    byte[] first = Files.readAllBytes(dir.resolve("sample_000000.png"));

    generator.generate(smallConfig(dir, 2));
    byte[] second = Files.readAllBytes(dir.resolve("sample_000000.png"));

    assertNotEquals(first.length, 0);
    assertTrue(!java.util.Arrays.equals(first, second), "different seeds must produce different pixels");
  }

  @Test
  public void testCustomWordPoolsAreUsed(@TempDir Path dir) throws Exception {
    DatasetGenerator generator = new DatasetGenerator();
    generator.generate(new DatasetGenerator.Config(dir, 1, 4, 4, 0,
        List.of("cat"), List.of("matte"), List.of("void")));

    String caption = Files.readString(dir.resolve("sample_000000.txt"), StandardCharsets.UTF_8);
    assertEquals("a matte cat over void, highly detailed", caption);
  }

  @Test
  public void testValidation(@TempDir Path dir) {
    DatasetGenerator generator = new DatasetGenerator();
    assertThrows(IllegalArgumentException.class,
        () -> generator.generate(new DatasetGenerator.Config(dir, 0, 8, 8, 0, List.of("a"), List.of("b"), List.of("c"))));
    assertThrows(IllegalArgumentException.class,
        () -> generator.generate(new DatasetGenerator.Config(dir, 1, 0, 8, 0, List.of("a"), List.of("b"), List.of("c"))));
    assertThrows(IllegalArgumentException.class,
        () -> generator.generate(new DatasetGenerator.Config(dir, 1, 8, 8, 0, List.of(), List.of("b"), List.of("c"))));
    assertThrows(NullPointerException.class, () -> generator.generate(null));
  }
}
