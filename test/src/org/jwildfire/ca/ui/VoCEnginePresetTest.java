package org.jwildfire.ca.ui;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Preset serialization contract for the VoC Engine Lab.
 *
 * Presets are plain .properties (engine label + param.* values). These tests
 * pin the three load-safety behaviors the UI relies on: round-trip fidelity,
 * clamping of hand-edited out-of-range values, and graceful handling of
 * corrupt or unknown input instead of crashing the panel.
 */
public class VoCEnginePresetTest {

  /**
   * Every curated preset shipped in presets/ must load cleanly through the
   * same parser the UI uses and apply without loss of its named values.
   */
  @Test
  public void testShippedPresetsApplyAndRoundTrip() throws IOException {
    File dir = new File("presets");
    assumeTrue(dir.isDirectory(), "presets/ directory not present in this checkout");
    File[] files = dir.listFiles((d, name) -> name.endsWith(".properties"));
    assertTrue(files != null && files.length > 0, "presets/ contains .properties files");
    for (File file : files) {
      Properties props = new Properties();
      try (FileInputStream in = new FileInputStream(file)) {
        props.load(in);
      }
      VoCEnginePanel panel = new VoCEnginePanel();
      assertTrue(panel.applyPreset(props), file.getName() + " must name a known engine");
      Properties exported = panel.exportCurrentPreset();
      for (String key : props.stringPropertyNames()) {
        assertEquals(props.getProperty(key), exported.getProperty(key),
            file.getName() + ": " + key + " must survive the round trip");
      }
    }
  }

  @Test
  public void testRoundTripPreservesEngineAndParams() {
    VoCEnginePanel panel = new VoCEnginePanel();
    // Select an engine with knobs (Gray-Scott: Feed/Kill) via a preset load
    Properties setup = new Properties();
    setup.setProperty("engine", "Gray-Scott reaction-diffusion");
    setup.setProperty("param.Feed x1000", "45");
    setup.setProperty("param.Kill x1000", "65");
    assertTrue(panel.applyPreset(setup), "setup preset applied");

    Properties exported = panel.exportCurrentPreset();
    assertEquals("Gray-Scott reaction-diffusion", exported.getProperty("engine"));
    assertEquals("45", exported.getProperty("param.Feed x1000"));
    assertEquals("65", exported.getProperty("param.Kill x1000"));

    // Round-trip: loading the export back must be a no-op change
    VoCEnginePanel fresh = new VoCEnginePanel();
    assertTrue(fresh.applyPreset(exported), "exported preset re-applies");
    assertEquals(exported, fresh.exportCurrentPreset());
  }

  @Test
  public void testOutOfRangeValuesAreClamped() {
    VoCEnginePanel panel = new VoCEnginePanel();
    Properties p = new Properties();
    p.setProperty("engine", "Elementary CA (1D)");
    p.setProperty("param.Rule", "9999"); // max is 255
    assertTrue(panel.applyPreset(p));
    assertEquals("255", panel.exportCurrentPreset().getProperty("param.Rule"));

    Properties neg = new Properties();
    neg.setProperty("engine", "Elementary CA (1D)");
    neg.setProperty("param.Rule", "-5"); // min is 0
    assertTrue(panel.applyPreset(neg));
    assertEquals("0", panel.exportCurrentPreset().getProperty("param.Rule"));
  }

  @Test
  public void testCorruptAndUnknownInputIsRejectedGracefully() {
    VoCEnginePanel panel = new VoCEnginePanel();

    // Unknown engine name: refused, panel unchanged
    Properties unknown = new Properties();
    unknown.setProperty("engine", "Perpetual Motion Machine");
    assertFalse(panel.applyPreset(unknown), "unknown engine rejected");

    // Missing engine key: refused
    assertFalse(panel.applyPreset(new Properties()), "empty preset rejected");

    // Non-numeric param value: engine still loads, value keeps its default
    Properties corrupt = new Properties();
    corrupt.setProperty("engine", "Elementary CA (1D)");
    corrupt.setProperty("param.Rule", "not-a-number");
    assertTrue(panel.applyPreset(corrupt), "engine loads despite corrupt knob");
    int rule = Integer.parseInt(panel.exportCurrentPreset().getProperty("param.Rule"));
    assertTrue(rule >= 0 && rule <= 255, "corrupt knob left at a legal value");
  }
}
