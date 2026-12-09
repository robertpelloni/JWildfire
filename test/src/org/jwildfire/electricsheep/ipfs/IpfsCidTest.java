package org.jwildfire.electricsheep.ipfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * Content-addressing contracts. The base32 codec is anchored to the RFC 4648
 * test vectors so the CID strings are spec-conformant, not merely
 * self-consistent; the CID layout is checked structurally (canonical
 * raw + sha2-256 header) and by roundtrip.
 */
public class IpfsCidTest {

  @Test
  public void base32MatchesRfc4648Vectors() {
    // RFC 4648 section 10 vectors, lowercased, unpadded (multibase base32lower).
    assertEquals("", IpfsCid.base32Encode(new byte[0]));
    assertEquals("my", IpfsCid.base32Encode("f".getBytes(StandardCharsets.US_ASCII)));
    assertEquals("mzxq", IpfsCid.base32Encode("fo".getBytes(StandardCharsets.US_ASCII)));
    assertEquals("mzxw6", IpfsCid.base32Encode("foo".getBytes(StandardCharsets.US_ASCII)));
    assertEquals("mzxw6yq", IpfsCid.base32Encode("foob".getBytes(StandardCharsets.US_ASCII)));
    assertEquals("mzxw6ytb", IpfsCid.base32Encode("fooba".getBytes(StandardCharsets.US_ASCII)));
    assertEquals("mzxw6ytboi", IpfsCid.base32Encode("foobar".getBytes(StandardCharsets.US_ASCII)));
    // And decode inverts encode on every vector.
    for (String s : new String[] { "", "f", "fo", "foo", "foob", "fooba", "foobar" }) {
      byte[] b = s.getBytes(StandardCharsets.US_ASCII);
      String enc = IpfsCid.base32Encode(b);
      assertTrue(java.util.Arrays.equals(b, IpfsCid.base32Decode(enc)), "roundtrip " + s);
    }
  }

  @Test
  public void cidHasCanonicalShape() {
    IpfsCid cid = IpfsCid.of("hello world");
    String s = cid.toString();
    assertTrue(s.charAt(0) == 'b', "multibase base32lower prefix, got " + s);
    // 35 bytes (3 header + 32 digest) -> ceil(35*8/5) = 56 base32 chars + 'b'.
    assertEquals(57, s.length(), "canonical raw+sha256 CIDv1 length");
    byte[] raw = IpfsCid.base32Decode(s.substring(1));
    assertEquals(0x55, raw[0] & 0xFF, "raw codec varint");
    assertEquals(0x12, raw[1] & 0xFF, "sha2-256 multihash varint");
    assertEquals(0x20, raw[2] & 0xFF, "digest length varint");
  }

  @Test
  public void parseInvertsOf() {
    IpfsCid cid = IpfsCid.of("fractal genome XML");
    IpfsCid parsed = IpfsCid.parse(cid.toString());
    assertEquals(cid, parsed);
    assertEquals(cid.toString(), parsed.toString());
    assertTrue(java.util.Arrays.equals(cid.digest(), parsed.digest()), "digest survives the trip");
  }

  @Test
  public void digestIsTheSha256OfContent() throws Exception {
    byte[] content = "flame".getBytes(StandardCharsets.UTF_8);
    byte[] expected = java.security.MessageDigest.getInstance("SHA-256").digest(content);
    assertTrue(java.util.Arrays.equals(expected, IpfsCid.of(content).digest()),
        "digest must be plain sha2-256 of the bytes");
  }

  @Test
  public void sameContentSameCidDifferentContentDifferentCid() {
    assertEquals(IpfsCid.of("abc"), IpfsCid.of("abc"));
    assertEquals(IpfsCid.of("abc").toString(), IpfsCid.of("abc").toString());
    assertNotEquals(IpfsCid.of("abc"), IpfsCid.of("abd"));
  }

  @Test
  public void verifyAcceptsMatchingAndRejectsTampered() {
    IpfsCid cid = IpfsCid.of("trusted genome");
    cid.verify("trusted genome".getBytes(StandardCharsets.UTF_8)); // must not throw
    assertThrows(IllegalArgumentException.class,
        () -> cid.verify("trusted genomE".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  public void parseRejectsMalformedCids() {
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.parse(null));
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.parse(""));
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.parse("x" + "a".repeat(56)),
        "wrong multibase prefix");
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.parse("b" + "a".repeat(10)),
        "wrong length");
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.parse("b" + "1".repeat(56)),
        "invalid base32 character");
    // Right length, wrong header: flip the codec byte (a -> c at position 0
    // changes the first decoded byte away from 0x55).
    String good = IpfsCid.of("header").toString();
    byte[] raw = IpfsCid.base32Decode(good.substring(1));
    raw[0] = 0x70; // dag-pb codec - out of scope here
    String bad = "b" + IpfsCid.base32Encode(raw);
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> IpfsCid.parse(bad));
    assertTrue(e.getMessage().contains("only raw"), e.getMessage());
    // Non-canonical trailing bits must be rejected (RFC 4648 decoders MUST).
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.base32Decode("mzxw6ytboi" + "b"));
  }

  @Test
  public void validationRejectsBadArguments() {
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.of((byte[]) null));
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.of((String) null));
    assertThrows(IllegalArgumentException.class, () -> IpfsCid.of("x").verify(null));
  }
}
