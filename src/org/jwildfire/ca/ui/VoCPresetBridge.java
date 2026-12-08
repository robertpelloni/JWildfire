package org.jwildfire.ca.ui;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * VoC-format preset bridge - the Preset ecosystem entry's remaining slice
 * ("import/export from the VoC preset format where fields map cleanly").
 *
 * <p>VoC saves per-mode presets as plain {@code [Settings]} INI text
 * ({@code Key=Value}, spaces in keys; e.g. {@code Examples/Data/100 3 3 10
 * cells.HPM}). This bridge converts the fields that have clean counterparts
 * in our {@code .properties} preset format (presets/README.md) and
 * deliberately ignores the rest: VoC fields such as {@code Palette},
 * {@code Background Color} or {@code View Distance} (different units than our
 * perception radius) have no faithful counterpart, so they are never
 * silently converted - import drops them, export omits them.</p>
 *
 * <p>Two families map cleanly today (see {@link #HPM_FIELDS} /
 * {@link #BOI_FIELDS}): {@code .HPM} Hodgepodge ({@code K1/K2/G} to
 * {@code param.k1/k2/g}) and {@code .BOI} Boids ({@code Boid Count},
 * {@code Max Speed} x10, {@code Max Steer Force} x1000,
 * {@code Separation/Alignment/Cohesion Strength} x100 to the matching scaled
 * parameter rows - the same integer scaling the panel enforces).</p>
 */
public final class VoCPresetBridge {

  /** Engine labels as shown in the Engine Lab dropdown. */
  public static final String ENGINE_HODGEPODGE = "Hodgepodge machine";
  public static final String ENGINE_BOIDS = "Boids (flocking)";

  /** One cleanly-mappable VoC field: VoC key, our param label, scale. */
  public static final class Field {
    public final String vocKey;
    public final String paramLabel;
    /** VoC value * scale = our integer parameter row value. */
    public final double scale;

    public Field(String vocKey, String paramLabel, double scale) {
      this.vocKey = vocKey;
      this.paramLabel = paramLabel;
      this.scale = scale;
    }
  }

  /** .HPM (Hodgepodge) clean fields, in the file's own order. */
  public static final Map<String, Field> HPM_FIELDS = mapOf(
      new Field("K1", "k1", 1),
      new Field("K2", "k2", 1),
      new Field("G", "g", 1));

  /** .BOI (Boids) clean fields, in the file's own order. */
  public static final Map<String, Field> BOI_FIELDS = mapOf(
      new Field("Boid Count", "Boids", 1),
      new Field("Max Speed", "Max speed x10", 10),
      new Field("Max Steer Force", "Max force x1000", 1000),
      new Field("Separation Strength", "Separation x100", 100),
      new Field("Alignment Strength", "Alignment x100", 100),
      new Field("Cohesion Strength", "Cohesion x100", 100));

  private VoCPresetBridge() {
  }

  /**
   * Parses VoC {@code [Settings]} INI text: keys keep their spaces, later
   * duplicates win, comments ({@code ;} {@code #}), blank lines, junk lines
   * and any other section's keys are ignored. A file without a
   * {@code [Settings]} section fails loudly - silently reading nothing would
   * "import" a default look and lose the user's file.
   */
  public static Map<String, String> parseSettings(String text) throws IOException {
    if (text == null || text.trim().isEmpty()) {
      throw new IOException("empty VoC settings text");
    }
    Map<String, String> out = new LinkedHashMap<>();
    boolean sawSettings = false;
    boolean inSettings = false;
    for (String rawLine : text.split("\r?\n", -1)) {
      String line = rawLine.trim();
      if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) {
        continue;
      }
      if (line.startsWith("[") && line.endsWith("]")) {
        inSettings = "settings".equalsIgnoreCase(line.substring(1, line.length() - 1).trim());
        sawSettings |= inSettings;
        continue;
      }
      int eq = line.indexOf('=');
      if (eq <= 0 || !inSettings) {
        continue;
      }
      out.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
    }
    if (!sawSettings) {
      throw new IOException("no [Settings] section in VoC text");
    }
    return out;
  }

  /**
   * Builds an Engine Lab preset from parsed VoC settings: {@code engine=}
   * plus one {@code param.<label>} per cleanly-mapped field, scaled and
   * rounded to the integer row value. Unmapped fields and unparseable values
   * are skipped (the row keeps its default - the panel's applyPreset rule).
   */
  public static Properties toEnginePreset(String engineLabel, Map<String, Field> fields,
      Map<String, String> settings) throws IOException {
    if (engineLabel == null || engineLabel.trim().isEmpty()) {
      throw new IOException("no engine label");
    }
    if (fields == null || fields.isEmpty()) {
      throw new IOException("no field mapping");
    }
    if (settings == null) {
      throw new IOException("no settings");
    }
    Properties props = new Properties();
    props.setProperty("engine", engineLabel);
    for (Field field : fields.values()) {
      String raw = settings.get(field.vocKey);
      if (raw == null) {
        continue;
      }
      Double value = parseFinite(raw);
      if (value == null) {
        continue;
      }
      props.setProperty("param." + field.paramLabel,
          Long.toString(Math.round(value * field.scale)));
    }
    return props;
  }

  /**
   * Writes a preset back out as VoC {@code [Settings]} text: the mapped
   * fields only, in the family's own order (deterministic), values divided by
   * their scale. Output is stable for a given preset - two exports are
   * byte-identical.
   */
  public static String toVocSettings(Properties preset, Map<String, Field> fields)
      throws IOException {
    if (preset == null) {
      throw new IOException("no preset");
    }
    if (fields == null || fields.isEmpty()) {
      throw new IOException("no field mapping");
    }
    StringBuilder sb = new StringBuilder("[Settings]\r\n");
    for (Field field : fields.values()) {
      String raw = preset.getProperty("param." + field.paramLabel);
      if (raw == null) {
        continue;
      }
      Double value = parseFinite(raw);
      if (value == null) {
        continue;
      }
      sb.append(field.vocKey).append('=').append(formatNumber(value / field.scale)).append("\r\n");
    }
    return sb.toString();
  }

  /** Engine label for a VoC preset filename (.HPM -> Hodgepodge, .BOI -> Boids). */
  public static String engineForFile(String filename) throws IOException {
    String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".hpm")) {
      return ENGINE_HODGEPODGE;
    }
    if (lower.endsWith(".boi")) {
      return ENGINE_BOIDS;
    }
    throw new IOException("no VoC mapping for " + filename + " (supported: .HPM Hodgepodge, .BOI Boids)");
  }

  /** Field mapping for a VoC preset filename; fails loudly on unknown types. */
  public static Map<String, Field> fieldsForFile(String filename) throws IOException {
    String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".hpm")) {
      return HPM_FIELDS;
    }
    if (lower.endsWith(".boi")) {
      return BOI_FIELDS;
    }
    throw new IOException("no VoC mapping for " + filename + " (supported: .HPM Hodgepodge, .BOI Boids)");
  }

  private static Map<String, Field> mapOf(Field... fields) {
    Map<String, Field> map = new LinkedHashMap<>();
    for (Field field : fields) {
      map.put(field.vocKey, field);
    }
    return map;
  }

  private static Double parseFinite(String raw) {
    try {
      double value = Double.parseDouble(raw.trim());
      return Double.isFinite(value) ? value : null;
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  /** Minimal deterministic decimal: integral values without a decimal point. */
  private static String formatNumber(double value) {
    if (value == Math.rint(value) && Math.abs(value) < 1e15) {
      return Long.toString((long) value);
    }
    return Double.toString(value);
  }
}
