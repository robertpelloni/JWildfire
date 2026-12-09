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
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Read-only IPFS mirror of the Electric Sheep genome archive — phase 1 of the
 * IPFS migration (IDEAS.md: "start with a read-only IPFS mirror of the genome
 * archive before touching the render client"). Fetches genome XMLs by CID and
 * hands back verified bytes; the tracker/render protocol in
 * {@code DecentralizedClient} is deliberately untouched.
 *
 * <p><b>Content addressing is the trust model:</b> every fetched byte blob is
 * hashed and checked against the requested CID before it is returned or
 * cached. A poisoned mirror, a MITM'd daemon, or a corrupted cache cannot make
 * this class hand out a genome that does not match its name. Verification
 * failures surface as {@link IOException} ("content mismatch") — loud, never a
 * silently-wrong genome.</p>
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
