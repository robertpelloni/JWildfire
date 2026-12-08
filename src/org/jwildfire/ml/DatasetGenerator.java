/*
  JWildfire - an image and animation processor written in Java 
  Copyright (C) 1995-2011 Andreas Maschke

  This is free software; you can redistribute it and/or modify it under the terms of the GNU Lesser 
  General Public License as published by the Free Software Foundation; either version 2.1 of the 
  License, or (at your option) any later version.
 
  This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without 
  even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU 
  Lesser General Public License for more details.

  You should have received a copy of the GNU Lesser General Public License along with this software; 
  if not, write to the Free Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
  02110-1301 USA.
*/

package org.jwildfire.ml;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

import javax.imageio.ImageIO;

/**
 * Procedural generator of synthetic image+caption datasets for fine-tuning
 * SDXL/Flux LoRAs — the TODO's DatasetGenerator.
 *
 * <p>Properties that make the output actually usable for training:</p>
 * <ul>
 *   <li><b>Deterministic</b>: sample {@code i} depends only on
 *       {@code seed + i} — same config reproduces byte-identical datasets.</li>
 *   <li><b>Streaming</b>: one sample at a time; "massive" counts don't blow
 *       up memory.</li>
 *   <li><b>Paired</b>: every image gets a caption file and one
 *       {@code manifest.jsonl} line ({"file":..., "caption":...}) — the
 *       standard image-caption layout LoRA trainers consume.</li>
 * </ul>
 */
public final class DatasetGenerator {

  /** Generation configuration. */
  public record Config(Path outputDir, int count, int width, int height, long seed, List<String> subjects,
      List<String> styles, List<String> backgrounds) {

    public Config {
      Objects.requireNonNull(outputDir, "outputDir == null");
      if (count <= 0 || count > 1_000_000) {
        throw new IllegalArgumentException("count out of (0, 1e6]: " + count);
      }
      if (width <= 0 || width > 2048 || height <= 0 || height > 2048) {
        throw new IllegalArgumentException("bad dimensions: " + width + "x" + height);
      }
      subjects = requireNonEmpty(subjects, "subjects");
      styles = requireNonEmpty(styles, "styles");
      backgrounds = requireNonEmpty(backgrounds, "backgrounds");
    }

    private static List<String> requireNonEmpty(List<String> list, String name) {
      if (list == null || list.isEmpty()) {
        throw new IllegalArgumentException(name + " must not be empty");
      }
      return List.copyOf(list);
    }

    /** Sensible default pools so callers can just pick sizes and a seed. */
    public static Config of(Path outputDir, int count, int width, int height, long seed) {
      return new Config(outputDir, count, width, height, seed,
          List.of("spiral", "fractal", "plasma", "nebula", "waveform", "crystal"),
          List.of("glowing", "holographic", "matte", "iridescent", "volumetric"),
          List.of("starfield", "gradient", "nebula clouds", "geometric grid", "aurora"));
    }
  }

  /** Result summary of one generation run. */
  public record Result(Path manifest, int generated) {
  }

  /**
   * Generate the dataset described by {@code config} into its output
   * directory. Existing files with the same names are overwritten.
   */
  public Result generate(Config config) throws MlException {
    Objects.requireNonNull(config, "config == null");
    try {
      Files.createDirectories(config.outputDir());
    }
    catch (IOException e) {
      throw new MlException("cannot create output dir: " + e.getMessage(), e);
    }
    Path manifest = config.outputDir().resolve("manifest.jsonl");
    try {
      Files.writeString(manifest, "", StandardCharsets.UTF_8);
    }
    catch (IOException e) {
      throw new MlException("cannot write manifest: " + e.getMessage(), e);
    }

    StringBuilder manifestLines = new StringBuilder();
    for (int i = 0; i < config.count(); i++) {
      Random rng = new Random(config.seed() + i);
      String caption = buildCaption(config, rng);
      String stem = String.format("sample_%06d", i);
      Path imageFile = config.outputDir().resolve(stem + ".png");
      renderImage(imageFile, config.width(), config.height(), rng);
      try {
        Files.writeString(config.outputDir().resolve(stem + ".txt"), caption, StandardCharsets.UTF_8);
      }
      catch (IOException e) {
        throw new MlException("cannot write caption: " + e.getMessage(), e);
      }
      manifestLines.append("{\"file\":\"").append(stem).append(".png\",\"caption\":")
          .append(quote(caption)).append("}\n");
    }
    try {
      Files.writeString(manifest, manifestLines.toString(), StandardCharsets.UTF_8);
    }
    catch (IOException e) {
      throw new MlException("cannot write manifest: " + e.getMessage(), e);
    }
    return new Result(manifest, config.count());
  }

  private static String buildCaption(Config config, Random rng) {
    String subject = config.subjects().get(rng.nextInt(config.subjects().size()));
    String style = config.styles().get(rng.nextInt(config.styles().size()));
    String background = config.backgrounds().get(rng.nextInt(config.backgrounds().size()));
    return "a " + style + " " + subject + " over " + background + ", highly detailed";
  }

  /** Deterministic procedural pattern: radial plasma with per-sample palette. */
  private static void renderImage(Path file, int width, int height, Random rng) throws MlException {
    double freq = 0.05 + rng.nextDouble() * 0.25;
    double phase = rng.nextDouble() * Math.PI * 2;
    int r0 = rng.nextInt(256), g0 = rng.nextInt(256), b0 = rng.nextInt(256);
    int r1 = rng.nextInt(256), g1 = rng.nextInt(256), b1 = rng.nextInt(256);

    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    double cx = width / 2.0;
    double cy = height / 2.0;
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        double dx = x - cx;
        double dy = y - cy;
        double d = Math.sqrt(dx * dx + dy * dy);
        double t = 0.5 + 0.5 * Math.sin(d * freq - phase);
        int r = (int) (r0 + (r1 - r0) * t);
        int g = (int) (g0 + (g1 - g0) * t);
        int b = (int) (b0 + (b1 - b0) * t);
        image.setRGB(x, y, (r << 16) | (g << 8) | b);
      }
    }
    try {
      if (!ImageIO.write(image, "png", file.toFile())) {
        throw new MlException("no PNG writer available");
      }
    }
    catch (IOException e) {
      throw new MlException("cannot write image: " + e.getMessage(), e);
    }
  }

  private static String quote(String s) {
    StringBuilder sb = new StringBuilder(s.length() + 2);
    sb.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '"' || c == '\\') {
        sb.append('\\').append(c);
      }
      else if (c == '\n') {
        sb.append("\\n");
      }
      else {
        sb.append(c);
      }
    }
    sb.append('"');
    return sb.toString();
  }
}
