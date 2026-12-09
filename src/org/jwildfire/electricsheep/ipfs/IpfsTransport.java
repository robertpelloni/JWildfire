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

/**
 * Seam over "get me the bytes behind this CID" and "publish these bytes" —
 * the IPFS genome mirror's only network dependency. The production
 * implementation is {@link HttpIpfsTransport} (local daemon HTTP API); tests
 * inject in-memory fakes so mirror contracts run with no daemon at all.
 */
public interface IpfsTransport {

  /**
   * Fetch the raw content of a block.
   *
   * @param cid the parsed CID to resolve
   * @return the raw block bytes
   * @throws IOException on any transport, daemon, or resolution failure
   */
  byte[] fetch(IpfsCid cid) throws IOException;

  /**
   * Publish raw content as a single raw-codec block and return its CID.
   *
   * <p>Phase 2 of the IPFS migration: the write-side counterpart to
   * {@link #fetch} for genome/frame exchange. The single-block raw contract
   * (kubo {@code cid-version=1&raw-leaves=true&chunker=size-N}) guarantees the
   * returned CID equals {@link IpfsCid#of} of the content — which is what
   * makes content-address verification meaningful on the way out as well as
   * on the way in.</p>
   *
   * @param content the bytes to publish (non-empty, single-block sized)
   * @return the CID the daemon assigned to the published block
   * @throws IOException on any transport, daemon, or publish failure
   */
  IpfsCid put(byte[] content) throws IOException;
}
