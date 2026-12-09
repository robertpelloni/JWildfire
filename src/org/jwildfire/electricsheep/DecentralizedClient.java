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

package org.jwildfire.electricsheep;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;

import org.jwildfire.electricsheep.ipfs.IpfsCid;
import org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror;

/**
 * Electric Sheep decentralized rendering client — the TODO's
 * DecentralizedClient: NIO socket connections, polling the tracking server for
 * fractal rendering jobs and submitting finished frame results back.
 *
 * <p>Wire protocol: one JSON object per line (UTF-8, {@code \n} terminated):</p>
 * <pre>
 *   client -> server  {"type":"poll"}
 *   server -> client  {"type":"job","jobId":"...","frames":N,"payload":"..."}
 *                 or  {"type":"idle"}
 *   client -> server  {"type":"result","jobId":"...","frame":n,"data":"<base64>"}
 *                 or  {"type":"result-cid","jobId":"...","frame":n,"cid":"..."}
 *   server -> client  {"type":"ack","jobId":"..."}
 * </pre>
 *
 * <p><b>IPFS phase 2:</b> with an {@link IpfsGenomeMirror} attached
 * ({@link #withIpfsMirror}), job payloads of the form {@code ipfs:<cid>}
 * resolve through the verified mirror to the genome bytes before the job is
 * handed to the caller, and {@link #submitFrameByCid} publishes frames as
 * content-addressed blocks and sends only the CID. Legacy servers and legacy
 * inline payloads keep working unchanged — the mirror is opportunistic, never
 * required, so an IPFS daemon being down cannot take the client offline
 * (graceful-degradation contract).</p>
 *
 * <p>Transport and protocol failures surface as {@link IOException}; bad
 * arguments as {@link IllegalArgumentException}. The client is
 * AutoCloseable; close() is idempotent.</p>
 */
public final class DecentralizedClient implements AutoCloseable {

  /** A rendering job handed out by the tracking server. */
  public record RenderJob(String jobId, int frames, String payload) {
    public RenderJob {
      Objects.requireNonNull(jobId, "jobId == null");
      if (frames <= 0) {
        throw new IllegalArgumentException("frames must be > 0: " + frames);
      }
      Objects.requireNonNull(payload, "payload == null");
    }
  }

  /** Prefix marking a job payload as an IPFS CID reference rather than inline genome XML. */
  public static final String IPFS_PAYLOAD_PREFIX = "ipfs:";

  private static final int MAX_LINE_BYTES = 64 * 1024 * 1024; // frame results are base64 blobs

  private final String host;
  private final int port;
  private final long timeoutMillis;
  private SocketChannel channel;
  private final ByteBuffer readBuffer = ByteBuffer.allocate(8192);
  private final StringBuilder lineAccumulator = new StringBuilder();
  /** Optional; null = legacy inline-only mode (phase 1 behavior). */
  private IpfsGenomeMirror ipfsMirror;

  public DecentralizedClient(String host, int port) {
    this(host, port, 30_000);
  }

  public DecentralizedClient(String host, int port, long timeoutMillis) {
    if (host == null || host.isBlank()) {
      throw new IllegalArgumentException("host required");
    }
    if (port < 1 || port > 65535) {
      throw new IllegalArgumentException("port out of [1,65535]: " + port);
    }
    if (timeoutMillis <= 0) {
      throw new IllegalArgumentException("timeout must be > 0: " + timeoutMillis);
    }
    this.host = host;
    this.port = port;
    this.timeoutMillis = timeoutMillis;
  }

  /**
   * Attach (or detach, with null) the verified IPFS mirror for genome/frame
   * exchange. Fluent: returns this client.
   */
  public DecentralizedClient withIpfsMirror(IpfsGenomeMirror mirror) {
    this.ipfsMirror = mirror;
    return this;
  }

  /** The attached mirror, or null in legacy inline-only mode. */
  public IpfsGenomeMirror ipfsMirror() {
    return ipfsMirror;
  }

  /**
   * Poll the tracking server for work.
   *
   * @return the next job, or empty when the server has none
   */
  public Optional<RenderJob> pollJob() throws IOException {
    sendLine("{\"type\":\"poll\"}");
    String response = readLine();
    String type = Protocol.stringField(response, "type");
    if ("idle".equals(type)) {
      return Optional.empty();
    }
    if (!"job".equals(type)) {
      throw new IOException("unexpected poll response type: " + type);
    }
    int frames = (int) Protocol.numberField(response, "frames");
    String jobId = Protocol.stringField(response, "jobId");
    String payload = Protocol.stringField(response, "payload");
    if (payload.startsWith(IPFS_PAYLOAD_PREFIX)) {
      // Resolve the CID reference to verified genome bytes before handing the
      // job on: callers keep seeing plain genome XML regardless of transport.
      payload = resolveIpfsPayload(payload);
    }
    return Optional.of(new RenderJob(jobId, frames, payload));
  }

  /**
   * Resolve an {@code ipfs:<cid>} payload through the verified mirror.
   * The fetch verifies the content address, so a poisoned mirror cannot
   * substitute a different genome for this job. Without a mirror attached the
   * genome is genuinely unavailable — a named IOException, not a silent empty
   * job, and never a fabricated payload.
   */
  private String resolveIpfsPayload(String payload) throws IOException {
    if (ipfsMirror == null) {
      throw new IOException("job payload references IPFS (" + payload
          + ") but no IPFS mirror is configured; attach one via withIpfsMirror()");
    }
    String cid = payload.substring(IPFS_PAYLOAD_PREFIX.length());
    byte[] genome = ipfsMirror.fetchGenome(cid);
    return new String(genome, StandardCharsets.UTF_8);
  }

  /**
   * Submit one finished frame for a job and await the server's ack
   * (legacy inline path: the frame bytes travel as base64 in the message).
   *
   * @param job        the job this frame belongs to
   * @param frameIndex zero-based frame index inside the job
   * @param frameData  encoded frame bytes (PNG/FLAME as the pipeline defines)
   */
  public void submitFrame(RenderJob job, int frameIndex, byte[] frameData) throws IOException {
    Objects.requireNonNull(job, "job == null");
    Objects.requireNonNull(frameData, "frameData == null");
    if (frameIndex < 0 || frameIndex >= job.frames()) {
      throw new IllegalArgumentException("frameIndex out of [0," + job.frames() + "): " + frameIndex);
    }
    String data = Base64.getEncoder().encodeToString(frameData);
    sendLine("{\"type\":\"result\",\"jobId\":" + Protocol.quote(job.jobId())
        + ",\"frame\":" + frameIndex + ",\"data\":" + Protocol.quote(data) + "}");
    awaitAck(job);
  }

  /**
   * Submit one finished frame via IPFS (phase 2): publish the frame as a
   * content-addressed block (verified before and after the transport hop by
   * {@link IpfsGenomeMirror#publish}), then send only its CID. The frame bytes
   * can be re-fetched by anyone who has the CID — this is the frame-exchange
   * half of the IPFS migration. Returns the published CID.
   *
   * <p>Requires {@link #withIpfsMirror}; legacy servers that only understand
   * inline results keep using {@link #submitFrame}.</p>
   */
  public String submitFrameByCid(RenderJob job, int frameIndex, byte[] frameData) throws IOException {
    Objects.requireNonNull(job, "job == null");
    Objects.requireNonNull(frameData, "frameData == null");
    if (frameIndex < 0 || frameIndex >= job.frames()) {
      throw new IllegalArgumentException("frameIndex out of [0," + job.frames() + "): " + frameIndex);
    }
    if (ipfsMirror == null) {
      throw new IllegalStateException(
          "no IPFS mirror configured; use submitFrame() for the legacy inline path");
    }
    IpfsCid cid = ipfsMirror.publish(frameData);
    sendLine("{\"type\":\"result-cid\",\"jobId\":" + Protocol.quote(job.jobId())
        + ",\"frame\":" + frameIndex + ",\"cid\":" + Protocol.quote(cid.toString()) + "}");
    awaitAck(job);
    return cid.toString();
  }

  /** Shared ack handshake for both submission paths. */
  private void awaitAck(RenderJob job) throws IOException {
    String response = readLine();
    String type = Protocol.stringField(response, "type");
    if (!"ack".equals(type)) {
      throw new IOException("expected ack, got: " + type);
    }
    String ackedJob = Protocol.stringField(response, "jobId");
    if (!job.jobId().equals(ackedJob)) {
      throw new IOException("ack for wrong job: " + ackedJob + " != " + job.jobId());
    }
  }

  private void ensureConnected() throws IOException {
    if (channel == null || !channel.isOpen()) {
      channel = SocketChannel.open();
      channel.configureBlocking(true);
      channel.socket().connect(new java.net.InetSocketAddress(host, port), (int) timeoutMillis);
      channel.socket().setSoTimeout((int) timeoutMillis);
    }
  }

  private void sendLine(String line) throws IOException {
    ensureConnected();
    ByteBuffer out = ByteBuffer.wrap((line + "\n").getBytes(StandardCharsets.UTF_8));
    while (out.hasRemaining()) {
      channel.write(out);
    }
  }

  private String readLine() throws IOException {
    while (true) {
      int newline = indexOfNewline(lineAccumulator);
      if (newline >= 0) {
        String line = lineAccumulator.substring(0, newline);
        lineAccumulator.delete(0, newline + 1);
        return line;
      }
      if (lineAccumulator.length() > MAX_LINE_BYTES) {
        throw new IOException("response line exceeds " + MAX_LINE_BYTES + " bytes");
      }
      readBuffer.clear();
      int n = channel.read(readBuffer);
      if (n < 0) {
        throw new IOException("server closed the connection");
      }
      if (n == 0) {
        continue;
      }
      readBuffer.flip();
      lineAccumulator.append(StandardCharsets.UTF_8.decode(readBuffer));
    }
  }

  private static int indexOfNewline(StringBuilder sb) {
    for (int i = 0; i < sb.length(); i++) {
      if (sb.charAt(i) == '\n') {
        return i;
      }
    }
    return -1;
  }

  @Override
  public void close() throws IOException {
    if (channel != null) {
      channel.close();
      channel = null;
    }
  }

  /** Minimal flat-JSON field access for the fixed protocol messages. */
  static final class Protocol {

    private Protocol() {
    }

    static String quote(String s) {
      StringBuilder sb = new StringBuilder(s.length() + 2);
      sb.append('"');
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        if (c == '"' || c == '\\') {
          sb.append('\\').append(c);
        }
        else if (c == '\n') {
          sb.append("\\n");
        }
        else if (c < 0x20) {
          sb.append(String.format("\\u%04x", (int) c));
        }
        else {
          sb.append(c);
        }
      }
      sb.append('"');
      return sb.toString();
    }

    static String stringField(String json, String key) throws IOException {
      int colon = findKey(json, key);
      int i = colon + 1;
      while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
        i++;
      }
      if (i >= json.length() || json.charAt(i) != '"') {
        throw new IOException("field '" + key + "' is not a string");
      }
      i++;
      StringBuilder sb = new StringBuilder();
      while (i < json.length()) {
        char c = json.charAt(i++);
        if (c == '"') {
          return sb.toString();
        }
        if (c == '\\') {
          if (i >= json.length()) {
            throw new IOException("unterminated escape in '" + key + "'");
          }
          char e = json.charAt(i++);
          switch (e) {
            case '"':
            case '\\':
            case '/':
              sb.append(e);
              break;
            case 'n':
              sb.append('\n');
              break;
            case 't':
              sb.append('\t');
              break;
            case 'u':
              if (i + 4 > json.length()) {
                throw new IOException("bad unicode escape in '" + key + "'");
              }
              sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
              i += 4;
              break;
            default:
              throw new IOException("bad escape '\\" + e + "'");
          }
        }
        else {
          sb.append(c);
        }
      }
      throw new IOException("unterminated string field '" + key + "'");
    }

    static double numberField(String json, String key) throws IOException {
      int colon = findKey(json, key);
      int i = colon + 1;
      while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
        i++;
      }
      int start = i;
      while (i < json.length() && ("-+.eE0123456789".indexOf(json.charAt(i)) >= 0)) {
        i++;
      }
      if (i == start) {
        throw new IOException("field '" + key + "' is not a number");
      }
      try {
        return Double.parseDouble(json.substring(start, i));
      }
      catch (NumberFormatException e) {
        throw new IOException("bad number for '" + key + "'", e);
      }
    }

    /** Find {@code "key":} and return the index of the colon. */
    private static int findKey(String json, String key) throws IOException {
      String needle = "\"" + key + "\"";
      int at = json.indexOf(needle);
      if (at < 0) {
        throw new IOException("missing field '" + key + "'");
      }
      int colon = json.indexOf(':', at + needle.length());
      if (colon < 0) {
        throw new IOException("malformed field '" + key + "'");
      }
      return colon;
    }
  }
}
