package org.jwildfire.ca.ui;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Compact URL-safe serialization of an Engine Lab state (engine label +
 * parameter values): the share-code feature. Format:
 *
 * <pre>v1~&lt;base64url(label)&gt;~&lt;v0&gt;.&lt;v1&gt;...&lt;~check&gt;</pre>
 *
 * Every character is RFC 3986 unreserved ({@code A-Z a-z 0-9 - _ . ~}), so the
 * code drops into a URL query untouched. The label travels as base64url UTF-8
 * so case and unicode (Rössler attractor) round-trip exactly. The trailing
 * base36 checksum character rejects truncated or typo'd codes the same way
 * presets reject corrupt lines: with a clear failure, never an exception leak.
 */
public final class ParamShare {

  private static final String VERSION = "v1";

  private ParamShare() {
  }

  /** Encodes an engine label + its parameter values into a share code. */
  public static String encode(String engineLabel, int[] values) {
    String label = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(engineLabel.getBytes(StandardCharsets.UTF_8));
    StringBuilder vals = new StringBuilder();
    for (int i = 0; i < values.length; i++) {
      if (i > 0) {
        vals.append('.');
      }
      vals.append(values[i]);
    }
    String payload = VERSION + "~" + label + "~" + vals;
    return payload + "~" + checksum(payload);
  }

  /** Decoded share code: the engine label and its parameter values. */
  public static final class Decoded {
    public final String engineLabel;
    public final int[] values;

    Decoded(String engineLabel, int[] values) {
      this.engineLabel = engineLabel;
      this.values = values;
    }
  }

  /**
   * Decodes a share code.
   *
   * @throws IllegalArgumentException on any malformed, truncated or
   *     checksum-failing input (never a raw runtime exception)
   */
  public static Decoded decode(String code) {
    if (code == null) {
      throw new IllegalArgumentException("empty share code");
    }
    String trimmed = code.trim();
    String[] parts = trimmed.split("~", 4);
    if (parts.length != 4 || !VERSION.equals(parts[0])) {
      throw new IllegalArgumentException("unrecognized share code format");
    }
    String payload = parts[0] + "~" + parts[1] + "~" + parts[2];
    if (!String.valueOf(checksum(payload)).equals(parts[3])) {
      throw new IllegalArgumentException("share code checksum failed (typo or truncation?)");
    }
    String label;
    try {
      label = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException("share code label is not valid base64url");
    }
    String vals = parts[2];
    int[] values;
    if (vals.isEmpty()) {
      values = new int[0];
    } else {
      String[] items = vals.split("\\.", -1);
      values = new int[items.length];
      for (int i = 0; i < items.length; i++) {
        try {
          values[i] = Integer.parseInt(items[i]);
        } catch (NumberFormatException ex) {
          throw new IllegalArgumentException("share code has a non-numeric value: " + items[i]);
        }
      }
    }
    return new Decoded(label, values);
  }

  /** One base36 character over the payload's codepoint sum. */
  private static char checksum(String payload) {
    long sum = 0;
    for (int i = 0; i < payload.length(); i++) {
      sum += payload.charAt(i);
    }
    return Character.forDigit((int) (sum % 36), 36);
  }
}
