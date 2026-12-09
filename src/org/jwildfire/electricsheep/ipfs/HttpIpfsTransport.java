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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * IPFS HTTP API transport: {@code POST <base>/api/v0/cat?arg=<cid>} against a
 * local (or remote) IPFS daemon, returning the raw block bytes. Uses the JDK's
 * {@link HttpURLConnection} — no new dependencies, same policy as every other
 * bridge in this codebase.
 *
 * <p>Every failure mode (daemon down, 5xx, non-2xx, empty body) surfaces as
 * {@link IOException} with the endpoint in the message; nothing here throws
 * unchecked on infrastructure problems.</p>
 */
public final class HttpIpfsTransport implements IpfsTransport {

  /** Default go-ipfs/kubo daemon API endpoint. */
  public static final String DEFAULT_API_BASE = "http://127.0.0.1:5001";

  private final String apiBase;
  private final int connectTimeoutMillis;
  private final int readTimeoutMillis;

  public HttpIpfsTransport() {
    this(DEFAULT_API_BASE);
  }

  public HttpIpfsTransport(String apiBase) {
    this(apiBase, 5000, 30_000);
  }

  public HttpIpfsTransport(String apiBase, int connectTimeoutMillis, int readTimeoutMillis) {
    if (apiBase == null || apiBase.isBlank()) {
      throw new IllegalArgumentException("apiBase required");
    }
    // Trailing slash would double up in the endpoint URL below.
    String trimmed = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
    if (connectTimeoutMillis <= 0 || readTimeoutMillis <= 0) {
      throw new IllegalArgumentException("timeouts must be > 0");
    }
    this.apiBase = trimmed;
    this.connectTimeoutMillis = connectTimeoutMillis;
    this.readTimeoutMillis = readTimeoutMillis;
  }

  /**
   * Daemon liveness probe: {@code POST /api/v0/id} answers on every live
   * go-ipfs/kubo daemon regardless of block availability. This is what
   * separates "daemon is down" from "daemon is up but lacks the block" —
   * probing with cat() on an absent block would conflate the two.
   */
  public void ping() throws IOException {
    String endpoint = apiBase + "/api/v0/id";
    HttpURLConnection conn;
    try {
      conn = (HttpURLConnection) new URL(endpoint).openConnection();
    }
    catch (IOException e) {
      throw new IOException("IPFS API unreachable at " + endpoint + ": " + e.getMessage(), e);
    }
    conn.setRequestMethod("POST");
    conn.setConnectTimeout(connectTimeoutMillis);
    conn.setReadTimeout(readTimeoutMillis);
    conn.setDoOutput(true);
    int status;
    try (OutputStream out = conn.getOutputStream()) {
      out.write(new byte[0]);
      status = conn.getResponseCode();
    }
    catch (IOException e) {
      throw new IOException("IPFS API unreachable at " + endpoint + ": " + e.getMessage(), e);
    }
    if (status != HttpURLConnection.HTTP_OK) {
      throw new IOException("IPFS daemon ping failed (HTTP " + status + ") at " + endpoint);
    }
    readAll(conn.getInputStream());
  }

  @Override
  public byte[] fetch(IpfsCid cid) throws IOException {
    Objects.requireNonNull(cid, "cid == null");
    String endpoint = apiBase + "/api/v0/cat?arg=" + cid;
    HttpURLConnection conn;
    try {
      conn = (HttpURLConnection) new URL(endpoint).openConnection();
    }
    catch (IOException e) {
      throw new IOException("IPFS API unreachable at " + endpoint + ": " + e.getMessage(), e);
    }
    conn.setRequestMethod("POST"); // the IPFS HTTP API uses POST for /api/v0/*
    conn.setConnectTimeout(connectTimeoutMillis);
    conn.setReadTimeout(readTimeoutMillis);
    conn.setDoOutput(true);
    int status;
    try (OutputStream out = conn.getOutputStream()) {
      out.write(new byte[0]); // no request body; /cat takes arg in the query
      status = conn.getResponseCode();
    }
    catch (IOException e) {
      // Connect/write failures surface here (e.g. connection refused); keep
      // the contract that every failure names the endpoint.
      throw new IOException("IPFS API unreachable at " + endpoint + ": " + e.getMessage(), e);
    }
    if (status != HttpURLConnection.HTTP_OK) {
      String detail = new String(readAll(conn.getErrorStream()), StandardCharsets.UTF_8);
      throw new IOException("IPFS cat failed for " + cid + " (HTTP " + status + ")"
          + (detail.isBlank() ? "" : ": " + detail.trim()));
    }
    byte[] body = readAll(conn.getInputStream());
    if (body.length == 0) {
      throw new IOException("IPFS cat returned empty content for " + cid);
    }
    return body;
  }

  private static byte[] readAll(InputStream in) throws IOException {
    if (in == null) {
      return new byte[0];
    }
    try (InputStream src = in; ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
      byte[] chunk = new byte[8192];
      int n;
      while ((n = src.read(chunk)) > 0) {
        buf.write(chunk, 0, n);
      }
      return buf.toByteArray();
    }
    catch (IOException e) {
      throw new IOException("IPFS response read failed: " + e.getMessage(), e);
    }
  }
}
