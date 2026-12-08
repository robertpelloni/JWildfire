package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.jwildfire.ca.ConwayLifeEngine;
import org.jwildfire.ca.abm.ParticleLifeEngine;
import org.junit.jupiter.api.Test;

/**
 * Contract for {@link EngineTimelineRecorder}: frame counts follow the
 * ceil(steps/stride) rule with the final state always captured, output is
 * loadable at the adapter's exact size, recording is deterministic across runs
 * (given cloned engine state), and bad inputs fail loudly instead of writing
 * half a timeline.
 */
public class EngineTimelineRecorderTest {

  private static final int SIZE = 64;

  private static VoCEngineAdapters.VoCEngineAdapter newGridAdapter() {
    VoCEngineAdapters.GridCAAdapter adapter =
        new VoCEngineAdapters.GridCAAdapter(new ConwayLifeEngine(), VoCEngineAdapters::conwayPalette);
    adapter.init(SIZE, SIZE);
    return adapter;
  }

  private static File outDir(String name) throws IOException {
    File dir = new File("build", "timeline-test-" + name + "-" + System.nanoTime());
    if (!dir.mkdirs()) {
      throw new IOException("cannot create " + dir);
    }
    return dir;
  }

  private static int gifFrameCount(File gif) throws IOException {
    try (ImageInputStream iis = ImageIO.createImageInputStream(gif)) {
      ImageReader reader = ImageIO.getImageReadersByFormatName("gif").next();
      reader.setInput(iis);
      return reader.getNumImages(true);
    }
  }

  @Test
  public void recordsExpectedFramesAndGif() throws IOException {
    File dir = outDir("frames");
    // ceil(25 / 10) = 3 frames: after steps 10, 20 and (final) 25.
    int frames = EngineTimelineRecorder.record(
        newGridAdapter(), SIZE, SIZE, 25, 10, dir, "tl", true);
    assertEquals(3, frames);
    for (int i = 0; i < 3; i++) {
      File png = new File(dir, "tl_" + String.format("%04d", i) + ".png");
      assertTrue(png.isFile(), "missing " + png.getName());
      BufferedImage img = ImageIO.read(png);
      assertEquals(SIZE, img.getWidth());
      assertEquals(SIZE, img.getHeight());
    }
    File gif = new File(dir, "tl.gif");
    assertTrue(gif.isFile(), "GIF not written");
    assertEquals(3, gifFrameCount(gif));
  }

  @Test
  public void zeroStepsRecordsSingleCurrentFrame() throws IOException {
    File dir = outDir("zero");
    int frames = EngineTimelineRecorder.record(
        newGridAdapter(), SIZE, SIZE, 0, 5, dir, "z", false);
    assertEquals(1, frames);
    assertTrue(new File(dir, "z_0000.png").isFile());
    assertTrue(!new File(dir, "z.gif").exists(), "GIF requested=false must not write one");
  }

  @Test
  public void strideClampsAndFinalStateAlwaysCaptured() throws IOException {
    // stride 0 clamps to 1 -> one frame per step.
    File dirA = outDir("strideA");
    assertEquals(5, EngineTimelineRecorder.record(
        newGridAdapter(), SIZE, SIZE, 5, 0, dirA, "a", false));
    // stride larger than steps -> only the final state, still 1 frame.
    File dirB = outDir("strideB");
    assertEquals(1, EngineTimelineRecorder.record(
        newGridAdapter(), SIZE, SIZE, 7, 100, dirB, "b", false));
    assertTrue(new File(dirB, "b_0000.png").isFile());
  }

  @Test
  public void recordingIsDeterministicAcrossRuns() throws IOException {
    // The recorder owns no randomness, but the engines do - so clone one
    // engine's full state (ParticleLifeEngine.copyStateFrom) and prove two
    // runs from identical state produce byte-identical PNG timelines.
    VoCEngineAdapters.ParticleLifeAdapter a = new VoCEngineAdapters.ParticleLifeAdapter();
    a.init(SIZE, SIZE);
    VoCEngineAdapters.ParticleLifeAdapter b = new VoCEngineAdapters.ParticleLifeAdapter();
    b.init(SIZE, SIZE);
    ((ParticleLifeEngine) b.backend()).copyStateFrom((ParticleLifeEngine) a.backend());

    File dirA = outDir("detA");
    File dirB = outDir("detB");
    assertEquals(4, EngineTimelineRecorder.record(a, SIZE, SIZE, 12, 3, dirA, "run", false));
    assertEquals(4, EngineTimelineRecorder.record(b, SIZE, SIZE, 12, 3, dirB, "run", false));
    for (int i = 0; i < 4; i++) {
      byte[] ba = Files.readAllBytes(new File(dirA, "run_" + String.format("%04d", i) + ".png").toPath());
      byte[] bb = Files.readAllBytes(new File(dirB, "run_" + String.format("%04d", i) + ".png").toPath());
      assertArrayEquals(ba, bb, "frame " + i + " differs between identical runs");
    }
  }

  @Test
  public void badInputsFailLoudly() throws IOException {
    File dir = outDir("bad");
    // Frame size mismatch (adapter is SIZE x SIZE, caller claims 63 x 63).
    assertThrows(IOException.class, () -> EngineTimelineRecorder.record(
        newGridAdapter(), 63, 63, 2, 1, dir, "m", false));
    // Empty base name.
    assertThrows(IOException.class, () -> EngineTimelineRecorder.record(
        newGridAdapter(), SIZE, SIZE, 2, 1, dir, "  ", false));
    // Null adapter.
    assertThrows(IOException.class, () -> EngineTimelineRecorder.record(
        null, SIZE, SIZE, 2, 1, dir, "n", false));
  }
}
