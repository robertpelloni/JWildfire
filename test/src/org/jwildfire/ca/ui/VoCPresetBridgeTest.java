package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;

/**
 * Contract for {@link VoCPresetBridge}: the [Settings] INI parse (spaces in
 * keys, last-wins, comments/other sections ignored), the clean-field mappings
 * for .HPM Hodgepodge and .BOI Boids with their documented integer scaling,
 * mapped-fields-only round-trips, deterministic export, and loud failures
 * (including the honest "unsupported VoC type" error). Real VoC sample text
 * from Examples/Data is the fixture.
 */
public class VoCPresetBridgeTest {

  /** Verbatim shape of Examples/Data/100 3 3 10 cells.HPM. */
  private static final String HPM_SAMPLE = String.join("\r\n",
      "[Settings]",
      "Max States=100",
      "K1=3",
      "K2=3",
      "G=10",
      "Palette=Drive3.MAP",
      "");

  /** Verbatim shape of Examples/Data/10000 confined boids.BOI (mapped fields). */
  private static final String BOI_SAMPLE = String.join("\r\n",
      "[Settings]",
      "Boid Count=10000",
      "Max Steer Force=0.05",
      "Max Speed=2",
      "Separation Strength=1.7",
      "Alignment Strength=1",
      "Cohesion Strength=1.5",
      "View Distance=1",
      "Background Color=clBlack",
      "");

  @Test
  public void parseSettingsContract() throws IOException {
    Map<String, String> settings = VoCPresetBridge.parseSettings(
        "; comment\r\n# comment\r\n[Other]\r\nIgnored=1\r\n" + HPM_SAMPLE + "K1=9\r\n");
    assertEquals("9", settings.get("K1"), "later duplicate wins");
    assertEquals("3", settings.get("K2"), "spaces in keys are preserved");
    assertEquals("Drive3.MAP", settings.get("Palette"));
    assertFalse(settings.containsKey("Ignored"), "other sections are ignored");
    assertEquals("3", VoCPresetBridge.parseSettings(HPM_SAMPLE).get("K1"), "LF text parses too");
  }

  @Test
  public void hpmImportMapsCleanFieldsOnly() throws IOException {
    Properties props = VoCPresetBridge.toEnginePreset(VoCPresetBridge.ENGINE_HODGEPODGE,
        VoCPresetBridge.HPM_FIELDS, VoCPresetBridge.parseSettings(HPM_SAMPLE));
    assertEquals("Hodgepodge machine", props.getProperty("engine"));
    assertEquals("3", props.getProperty("param.k1"));
    assertEquals("3", props.getProperty("param.k2"));
    assertEquals("10", props.getProperty("param.g"));
    // Max States (no counterpart row) and Palette (a .MAP file) are NOT
    // silently invented as parameters.
    assertEquals(4, props.size());
  }

  @Test
  public void boiImportAppliesDocumentedScaling() throws IOException {
    Properties props = VoCPresetBridge.toEnginePreset(VoCPresetBridge.ENGINE_BOIDS,
        VoCPresetBridge.BOI_FIELDS, VoCPresetBridge.parseSettings(BOI_SAMPLE));
    assertEquals("Boids (flocking)", props.getProperty("engine"));
    assertEquals("10000", props.getProperty("param.Boids"));
    assertEquals("20", props.getProperty("param.Max speed x10"), "2 * 10");
    assertEquals("50", props.getProperty("param.Max force x1000"), "0.05 * 1000");
    assertEquals("170", props.getProperty("param.Separation x100"), "1.7 * 100");
    assertEquals("100", props.getProperty("param.Alignment x100"));
    assertEquals("150", props.getProperty("param.Cohesion x100"), "1.5 * 100");
    // View Distance (different units) and Background Color stay out.
    assertEquals(7, props.size());
  }

  @Test
  public void roundTripPreservesMappedFields() throws IOException {
    Properties first = VoCPresetBridge.toEnginePreset(VoCPresetBridge.ENGINE_BOIDS,
        VoCPresetBridge.BOI_FIELDS, VoCPresetBridge.parseSettings(BOI_SAMPLE));
    String text = VoCPresetBridge.toVocSettings(first, VoCPresetBridge.BOI_FIELDS);
    Properties second = VoCPresetBridge.toEnginePreset(VoCPresetBridge.ENGINE_BOIDS,
        VoCPresetBridge.BOI_FIELDS, VoCPresetBridge.parseSettings(text));
    assertEquals(first, second, "mapped fields must survive a full round trip");
    // And the written text itself carries the plain VoC values back.
    assertEquals("2", VoCPresetBridge.parseSettings(text).get("Max Speed"));
    assertEquals("0.05", VoCPresetBridge.parseSettings(text).get("Max Steer Force"));
    assertEquals("1.7", VoCPresetBridge.parseSettings(text).get("Separation Strength"));
  }

  @Test
  public void exportIsDeterministicAndMappedOnly() throws IOException {
    Properties props = VoCPresetBridge.toEnginePreset(VoCPresetBridge.ENGINE_HODGEPODGE,
        VoCPresetBridge.HPM_FIELDS, VoCPresetBridge.parseSettings(HPM_SAMPLE));
    String a = VoCPresetBridge.toVocSettings(props, VoCPresetBridge.HPM_FIELDS);
    String b = VoCPresetBridge.toVocSettings(props, VoCPresetBridge.HPM_FIELDS);
    assertEquals(a, b, "export must be byte-stable");
    assertEquals("[Settings]\r\nK1=3\r\nK2=3\r\nG=10\r\n", a);
    assertFalse(a.contains("Palette"), "unmapped fields never come back");
    assertEquals(1, countOccurrences(a, "K1="), "no duplicate keys");
  }

  @Test
  public void unparseableValuesKeepDefaults() throws IOException {
    Map<String, String> settings = VoCPresetBridge.parseSettings(
        "[Settings]\r\nK1=abc\r\nK2=NaN\r\nG=7\r\n");
    Properties props = VoCPresetBridge.toEnginePreset(VoCPresetBridge.ENGINE_HODGEPODGE,
        VoCPresetBridge.HPM_FIELDS, settings);
    assertEquals("7", props.getProperty("param.g"));
    assertFalse(props.containsKey("param.k1"), "unparseable -> row keeps its default");
    assertFalse(props.containsKey("param.k2"), "NaN is not a value");
  }

  @Test
  public void loudFailures() {
    assertThrows(IOException.class, () -> VoCPresetBridge.parseSettings(null));
    assertThrows(IOException.class, () -> VoCPresetBridge.parseSettings("  "));
    assertThrows(IOException.class,
        () -> VoCPresetBridge.parseSettings("K1=3\r\nK2=4\r\n"), "no [Settings] section");
    assertThrows(IOException.class, () -> VoCPresetBridge.toEnginePreset(
        VoCPresetBridge.ENGINE_BOIDS, VoCPresetBridge.BOI_FIELDS, null));
    assertThrows(IOException.class, () -> VoCPresetBridge.toEnginePreset(
        VoCPresetBridge.ENGINE_BOIDS, null, VoCPresetBridge.parseSettings(BOI_SAMPLE)));
    assertThrows(IOException.class, () -> VoCPresetBridge.toVocSettings(
        null, VoCPresetBridge.HPM_FIELDS));
    assertThrows(IOException.class, () -> VoCPresetBridge.engineForFile("look.MCA"),
        "unsupported VoC types fail loudly rather than importing garbage");
    assertThrows(IOException.class, () -> VoCPresetBridge.fieldsForFile("look.xyz"));
  }

  @Test
  public void fileTypesRouteToTheirEngine() throws IOException {
    assertEquals(VoCPresetBridge.ENGINE_HODGEPODGE, VoCPresetBridge.engineForFile("100 3 3 10 cells.HPM"));
    assertEquals(VoCPresetBridge.ENGINE_BOIDS, VoCPresetBridge.engineForFile("10000 confined boids.BOI"));
    assertEquals(VoCPresetBridge.ENGINE_BOIDS, VoCPresetBridge.engineForFile("BOIDS.boi"),
        "extension matching is case-insensitive");
  }

  private static int countOccurrences(String text, String needle) {
    int count = 0;
    int idx = 0;
    while ((idx = text.indexOf(needle, idx)) >= 0) {
      count++;
      idx += needle.length();
    }
    return count;
  }
}
