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
 * {@link IpfsTransport} over the kubo/go-ipfs HTTP API on localhost
 * (default {@code http://127.0.0.1:5001}).
 *
 * <p>Every failure — connect refused, non-200, empty body, malformed
 * response — surfaces as a named {@link IOException} that names the endpoint,
 * never as a raw transport error or a silent null. The trust model still
 * belongs to {@link IpfsGenomeMirror}: this class moves bytes, the mirror
 * verifies content addresses.</p>
 */
public final class HttpIpfsTransport implements IpfsTransport {

  public static final String DEFAULT_API_BASE = "http://127.0.0.1:5001";
  public static final int DEFAULT_CONNECT_TIMEOUT_MILLIS = 5_000;
  public static final int DEFAULT_READ_TIMEOUT_MILLIS = 15_000;

  /**
   * Maximum single-block publish size (1 MiB): far past genome XML sizes, and
   * the cap that keeps the {@code chunker=size-N} guarantee true — the file is
   * exactly one raw block, so its CID is content-computable with
   * {@link IpfsCid#of}. Larger content would silently become a multi-block
   * DAG whose root CID this class cannot verify; refusing is the honest move.
   */
  public static final int MAX_PUBLISH_BYTES = 1024 * 1024;

  private static final String MULTIPART_BOUNDARY = "jwildfire-ipfs-publish";

  private final String apiBase;
  private final int connectTimeoutMillis;
  private final int readTimeoutMillis;

  public HttpIpfsTransport() {
    this(DEFAULT_API_BASE);
  }

  public HttpIpfsTransport(String apiBase) {
    this(apiBase, DEFAULT_CONNECT_TIMEOUT_MILLIS, DEFAULT_READ_TIMEOUT_MILLIS);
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

  @Override
  public IpfsCid put(byte[] content) throws IOException {
    Objects.requireNonNull(content, "content == null");
    if (content.length == 0) {
      throw new IllegalArgumentException("content empty");
    }
    if (content.length > MAX_PUBLISH_BYTES) {
      throw new IOException("IPFS publish limit exceeded: " + content.length + " > "
          + MAX_PUBLISH_BYTES + " bytes (single-block raw contract)");
    }
    // cid-version=1&raw-leaves=true&chunker=size-N pins the encoding to the
    // exact scheme IpfsCid computes locally; pin=false because these are
    // exchange payloads, not archive content the daemon should retain.
    String endpoint = apiBase + "/api/v0/add?cid-version=1&raw-leaves=true&chunker=size-"
        + MAX_PUBLISH_BYTES + "&pin=false";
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
    conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + MULTIPART_BOUNDARY);
    byte[] body = multipartBody(content);
    int status;
    try (OutputStream out = conn.getOutputStream()) {
      out.write(body);
      status = conn.getResponseCode();
    }
    catch (IOException e) {
      throw new IOException("IPFS API unreachable at " + endpoint + ": " + e.getMessage(), e);
    }
    if (status != HttpURLConnection.HTTP_OK) {
      String detail = new String(readAll(conn.getErrorStream()), StandardCharsets.UTF_8);
      throw new IOException("IPFS add failed (HTTP " + status + ") at " + endpoint
          + (detail.isBlank() ? "" : ": " + detail.trim()));
    }
    String json = new String(readAll(conn.getInputStream()), StandardCharsets.UTF_8);
    String hash = extractHash(json);
    if (hash == null) {
      throw new IOException("IPFS add response carried no Hash field: " + json.trim());
    }
    try {
      return IpfsCid.parse(hash);
    }
    catch (IllegalArgumentException e) {
      throw new IOException("IPFS add returned an unusable Hash '" + hash + "': " + e.getMessage(), e);
    }
  }

  /**
   * Hand-rolled multipart/form-data body in the exact shape the kubo
   * {@code /api/v0/add} endpoint accepts (one form field named "file").
   * No dependency for one envelope.
   */
  private static byte[] multipartBody(byte[] content) {
    byte[] prefix = ("--" + MULTIPART_BOUNDARY + "\r\n"
        + "Content-Disposition: form-data; name=\"file\"; filename=\"blob\"\r\n"
        + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
    byte[] suffix = ("\r\n--" + MULTIPART_BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8);
    byte[] body = new byte[prefix.length + content.length + suffix.length];
    System.arraycopy(prefix, 0, body, 0, prefix.length);
    System.arraycopy(content, 0, body, prefix.length, content.length);
    System.arraycopy(suffix, 0, body, prefix.length + content.length, suffix.length);
    return body;
  }

  /** Pull {@code "Hash":"..."} out of the single-object add response. */
  private static String extractHash(String json) {
    int at = json.indexOf("\"Hash\"");
    if (at < 0) {
      return null;
    }
    int colon = json.indexOf(':', at + 6);
    if (colon < 0) {
      return null;
    }
    int q1 = json.indexOf('"', colon + 1);
    if (q1 < 0) {
      return null;
    }
    int q2 = json.indexOf('"', q1 + 1);
    return q2 < 0 ? null : json.substring(q1 + 1, q2);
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
