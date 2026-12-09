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

package org.jwildfire.electricsheep.ipfs;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;

/**
 * Content addressing for the Electric Sheep IPFS genome mirror: CIDv1 of raw
 * blocks with sha2-256, in the multibase base32lower form ({@code b...}) that
 * IPFS tooling prints everywhere.
 *
 * <p><b>Why hand-rolled:</b> the whole point of content addressing is that the
 * address IS the checksum — a mirror can verify a fetched genome without
 * trusting the transport. That verification is pure byte math (RFC 4648
 * base32 + the canonical CIDv1 header), and doing it in-house keeps the
 * mirror dependency-free and testable on any machine with no daemon.</p>
 *
 * <p><b>Scope honesty:</b> exactly one CID flavor is spoken — version 1, raw
 * codec ({@code 0x55}), sha2-256 multihash ({@code 0x12}, length {@code 0x20}).
 * All three header pieces are single-byte varints. Anything else is rejected
 * loudly rather than misparsed.</p>
 */
public final class IpfsCid {

  /** Canonical CIDv1 header for raw + sha2-256: multicodec 0x55, multihash 0x12, length 0x20. */
  private static final byte[] CID_HEADER = { 0x55, 0x12, 0x20 };
  private static final int DIGEST_LEN = 32;
  private static final String BASE32_ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";

  private final String cid;
  private final byte[] digest;

  private IpfsCid(String cid, byte[] digest) {
    this.cid = cid;
    this.digest = digest;
  }

  /** The canonical lowercase base32 string form ({@code bafkrei...}). */
  @Override
  public String toString() {
    return cid;
  }

  /** The raw sha2-256 digest the CID commits to (defensive copy). */
  public byte[] digest() {
    return digest.clone();
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof IpfsCid other && cid.equals(other.cid);
  }

  @Override
  public int hashCode() {
    return cid.hashCode();
  }

  /** Compute the CID of raw content bytes. */
  public static IpfsCid of(byte[] content) {
    if (content == null) {
      throw new IllegalArgumentException("content == null");
    }
    byte[] digest = sha256(content);
    byte[] cidBytes = new byte[CID_HEADER.length + DIGEST_LEN];
    System.arraycopy(CID_HEADER, 0, cidBytes, 0, CID_HEADER.length);
    System.arraycopy(digest, 0, cidBytes, CID_HEADER.length, DIGEST_LEN);
    return new IpfsCid("b" + base32Encode(cidBytes), digest);
  }

  /** Compute the CID of a UTF-8 string (genome XML convenience). */
  public static IpfsCid of(String content) {
    if (content == null) {
      throw new IllegalArgumentException("content == null");
    }
    return of(content.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Parse and structurally validate a base32 CID string.
   *
   * @throws IllegalArgumentException on any malformed or out-of-scope CID
   */
  public static IpfsCid parse(String cid) {
    if (cid == null || cid.length() < 2 || cid.charAt(0) != 'b') {
      throw new IllegalArgumentException("CID must be a base32lower multibase string (b...): " + cid);
    }
    byte[] raw = base32Decode(cid.substring(1));
    if (raw.length != CID_HEADER.length + DIGEST_LEN) {
      throw new IllegalArgumentException("CID has wrong length " + raw.length + ": " + cid);
    }
    for (int i = 0; i < CID_HEADER.length; i++) {
      if (raw[i] != CID_HEADER[i]) {
        throw new IllegalArgumentException("only raw + sha2-256 CIDv1 is supported: " + cid);
      }
    }
    return new IpfsCid(cid.toLowerCase(Locale.ROOT),
        Arrays.copyOfRange(raw, CID_HEADER.length, raw.length));
  }

  /**
   * Verify that content is exactly what the CID commits to.
   *
   * @throws IllegalArgumentException when the content hashes to a different CID
   */
  public void verify(byte[] content) {
    IpfsCid actual = of(content);
    if (!this.equals(actual)) {
      throw new IllegalArgumentException("content mismatch: expected " + cid + " but content hashes to " + actual);
    }
  }

  private static byte[] sha256(byte[] content) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(content);
    }
    catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e); // every JVM has it
    }
  }

  /** RFC 4648 base32 (lowercase, no padding). */
  static String base32Encode(byte[] bytes) {
    StringBuilder sb = new StringBuilder((bytes.length * 8 + 4) / 5);
    int buffer = 0;
    int bits = 0;
    for (byte b : bytes) {
      buffer = (buffer << 8) | (b & 0xFF);
      bits += 8;
      while (bits >= 5) {
        bits -= 5;
        sb.append(BASE32_ALPHABET.charAt((buffer >> bits) & 0x1F));
      }
    }
    if (bits > 0) {
      sb.append(BASE32_ALPHABET.charAt((buffer << (5 - bits)) & 0x1F));
    }
    return sb.toString();
  }

  /** RFC 4648 base32 (lowercase, no padding). Leftover bits must be zero (canonical). */
  static byte[] base32Decode(String s) {
    int outLen = s.length() * 5 / 8;
    byte[] out = new byte[outLen];
    int buffer = 0;
    int bits = 0;
    int at = 0;
    for (int i = 0; i < s.length(); i++) {
      int v = BASE32_ALPHABET.indexOf(s.charAt(i));
      if (v < 0) {
        throw new IllegalArgumentException("invalid base32 character '" + s.charAt(i) + "' at " + i);
      }
      buffer = (buffer << 5) | v;
      bits += 5;
      if (bits >= 8) {
        bits -= 8;
        out[at++] = (byte) ((buffer >> bits) & 0xFF);
      }
    }
    if (bits > 0 && (buffer & ((1 << bits) - 1)) != 0) {
      throw new IllegalArgumentException("non-canonical base32 (nonzero trailing bits)");
    }
    return out;
  }
}
