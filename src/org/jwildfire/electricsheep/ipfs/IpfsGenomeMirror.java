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

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * IPFS mirror of the Electric Sheep genome archive — phase 1 added the
 * read-only side (fetch genome XMLs by CID, verified bytes out), phase 2 the
 * verified publish side used for genome/frame exchange. The tracker/render
 * protocol in {@code DecentralizedClient} consumes this mirror opportunistically
 * and falls back to its legacy inline path.
 *
 * <p><b>Content addressing is the trust model:</b> every fetched byte blob is
 * hashed and checked against the requested CID before it is returned or
 * cached, and every published blob is checked against its locally-computed CID
 * before AND after the transport hop. A poisoned mirror, a MITM'd daemon, or a
 * corrupted cache cannot make this class hand out — or silently misname — a
 * genome that does not match its name. Verification failures surface as
 * {@link IOException} ("content mismatch") — loud, never a silently-wrong
 * genome.</p>
 *
 * <p>The cache holds only verified content, keyed by CID string, so repeated
 * reads are transport-free. Transport failures are not cached: a daemon that
 * is down now may be up on the next request.</p>
 */
public final class IpfsGenomeMirror {

  private final IpfsTransport transport;
  private final Map<String, byte[]> verifiedCache = new ConcurrentHashMap<>();

  public IpfsGenomeMirror(IpfsTransport transport) {
    this.transport = Objects.requireNonNull(transport, "transport == null");
  }

  /**
   * Fetch a genome block by CID, verifying its content address on the way in.
   *
   * @param cidString the base32 CID of the genome block
   * @return the verified raw bytes
   * @throws IOException          on transport failure or content mismatch
   * @throws IllegalArgumentException on a malformed/unsupported CID
   */
  public byte[] fetchGenome(String cidString) throws IOException {
    IpfsCid cid = IpfsCid.parse(cidString);
    byte[] cached = verifiedCache.get(cid.toString());
    if (cached != null) {
      return cached.clone(); // callers must not mutate the cache
    }
    byte[] fetched = transport.fetch(cid);
    if (fetched == null) {
      throw new IOException("transport returned no content for " + cid);
    }
    try {
      cid.verify(fetched);
    }
    catch (IllegalArgumentException e) {
      throw new IOException("content mismatch for " + cid + ": " + e.getMessage(), e);
    }
    verifiedCache.put(cid.toString(), fetched.clone());
    // Return a fresh copy: the transport may reuse its own buffers (real
    // implementations do), and callers must never hold or mutate cache memory.
    return fetched.clone();
  }

  /**
   * Seed the mirror with already-held content (an offline archive import):
   * verified exactly like a fetch, cached on success.
   */
  public void putVerified(byte[] content) {
    if (content == null) {
      throw new IllegalArgumentException("content == null");
    }
    IpfsCid cid = IpfsCid.of(content);
    verifiedCache.put(cid.toString(), content.clone());
  }

  /**
   * Publish a genome and verify its content address before AND after the
   * transport hop — the write-side counterpart to {@link #fetchGenome}
   * (phase 2: genome/frame exchange).
   *
   * <p>Verification is two-sided because publishing crosses trust boundaries
   * in both directions:</p>
   * <ol>
   *   <li>the daemon's returned CID must equal the CID computed locally
   *       ({@link IpfsCid#of}) — a daemon must not be able to name our
   *       content wrongly;</li>
   *   <li>a round-trip fetch of that CID must return byte-identical content —
   *       a daemon must not be able to store something other than what was
   *       published.</li>
   * </ol>
   * Only after both checks does the genome enter the verified cache, so the
   * cache remains "verified content only" in both directions.
   *
   * @param genome the genome bytes to publish (non-empty)
   * @return the content-address CID the genome was published under
   * @throws IOException on transport failure, a wrongly-named CID, or a
   *                     round-trip content mismatch
   */
  public IpfsCid publish(byte[] genome) throws IOException {
    if (genome == null || genome.length == 0) {
      throw new IllegalArgumentException("genome == null or empty");
    }
    IpfsCid expected = IpfsCid.of(genome);
    IpfsCid returned = transport.put(genome);
    if (returned == null) {
      throw new IOException("transport returned no CID for the published genome");
    }
    // Compare canonical strings: the CID is the name; a daemon naming our
    // content differently breaks the content-address contract outright.
    if (!expected.toString().equals(returned.toString())) {
      throw new IOException("IPFS daemon named the published genome wrongly: expected "
          + expected + " but daemon returned " + returned);
    }
    byte[] roundTrip = transport.fetch(expected);
    if (roundTrip == null || roundTrip.length != genome.length) {
      throw new IOException("IPFS round-trip verification failed for " + expected
          + ": stored bytes differ from what was published");
    }
    for (int i = 0; i < genome.length; i++) {
      if (roundTrip[i] != genome[i]) {
        throw new IOException("IPFS round-trip verification failed for " + expected
            + ": stored bytes differ from what was published (first at byte " + i + ")");
      }
    }
    verifiedCache.put(expected.toString(), genome.clone());
    return expected;
  }

  /** The CID the given content would have (for archive manifests / listings). */
  public static String cidOf(byte[] content) {
    return IpfsCid.of(content).toString();
  }

  /** Number of verified blocks held locally. */
  public int cachedCount() {
    return verifiedCache.size();
  }

  /** Drop all cached blocks (cache hygiene; verified content only is ever stored). */
  public void clearCache() {
    verifiedCache.clear();
  }

  /** Non-empty when no IPFS daemon can be reached; for UI diagnostics. */
  public static String availabilityMessage() {
    try {
      // Liveness uses /api/v0/id (answers on every live daemon), NOT cat() on
      // an absent block — a live daemon missing the probe block must not be
      // misreported as unavailable.
      new HttpIpfsTransport().ping();
      return null;
    }
    catch (IOException e) {
      return "IPFS daemon unavailable: " + e.getMessage();
    }
    catch (RuntimeException e) {
      return "IPFS transport error: " + e;
    }
  }
}
