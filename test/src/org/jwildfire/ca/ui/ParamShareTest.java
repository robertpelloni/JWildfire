package org.jwildfire.ca.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Contract for share codes: exact round-trips, URL-safety of the alphabet,
 * deterministic encoding, and graceful rejection of corrupt input.
 */
public class ParamShareTest {

  @Test
  public void testRoundTripPreservesLabelAndValues() {
    String[] labels = {
        "Gray-Scott reaction-diffusion",
        "Conway's Game of Life",
        "R\u00f6ssler attractor",
        "Life 3D (B56/S45)"
    };
    int[][] valueSets = {
        {},
        { 35 },
        { 35, -5, 0, 2147483647, -2147483648 },
        { 5, 6, 4, 5 }
    };
    for (int s = 0; s < labels.length; s++) {
      String code = ParamShare.encode(labels[s], valueSets[s]);
      ParamShare.Decoded d = ParamShare.decode(code);
      assertEquals(labels[s], d.engineLabel, "label exact for " + labels[s]);
      assertArrayEquals(valueSets[s], d.values, "values for " + labels[s]);
    }
  }

  @Test
  public void testCodeIsUrlSafeAlphabetOnly() {
    String code = ParamShare.encode("R\u00f6ssler attractor", new int[] { -12345, 67890 });
    assertTrue(code.matches("[A-Za-z0-9._~-]+"), "code must be RFC3986 unreserved only: " + code);
    assertTrue(code.indexOf('=') < 0 && code.indexOf('+') < 0 && code.indexOf('/') < 0,
        "no base64 padding or unsafe chars");
    assertTrue(code.indexOf(' ') < 0, "no spaces");
  }

  @Test
  public void testEncodingIsDeterministic() {
    assertEquals(
        ParamShare.encode("Boids (flocking)", new int[] { 1, 2, 3 }),
        ParamShare.encode("Boids (flocking)", new int[] { 1, 2, 3 }));
  }

  @Test
  public void testCorruptCodesAreRejectedGracefully() {
    String good = ParamShare.encode("Physarum (slime mold)", new int[] { 400, 45, 9 });

    // Tampered value: checksum must catch it.
    String tampered = good.replace("400", "401");
    assertThrows(IllegalArgumentException.class, () -> ParamShare.decode(tampered));

    // Truncation.
    assertThrows(IllegalArgumentException.class, () -> ParamShare.decode(good.substring(0, good.length() / 2)));

    // Empty / null / wrong version / garbage.
    assertThrows(IllegalArgumentException.class, () -> ParamShare.decode(""));
    assertThrows(IllegalArgumentException.class, () -> ParamShare.decode(null));
    assertThrows(IllegalArgumentException.class, () -> ParamShare.decode("v9~abc~1~2"));
    assertThrows(IllegalArgumentException.class, () -> ParamShare.decode("not a code at all"));

    // Non-numeric value passes checksum only if forged consistently; forge it
    // through encode's shape to prove the numeric parse is also defended.
    String forged = good.substring(0, good.lastIndexOf('~')) ;
    String nonNumeric = forged.replace("400", "abc");
    String fixed = nonNumeric + "~" + recheck(nonNumeric);
    assertThrows(IllegalArgumentException.class, () -> ParamShare.decode(fixed));
  }

  /** Test-local checksum mirror (same rule as ParamShare) to forge consistent codes. */
  private static char recheck(String payload) {
    long sum = 0;
    for (int i = 0; i < payload.length(); i++) {
      sum += payload.charAt(i);
    }
    return Character.forDigit((int) (sum % 36), 36);
  }
}
