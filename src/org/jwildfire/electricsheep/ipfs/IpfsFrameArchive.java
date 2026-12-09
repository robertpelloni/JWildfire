package org.jwildfire.electricsheep.ipfs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Verified multi-frame archive over the IPFS genome mirror — phase 3 of the
 * IPFS migration ("genome + frame distribution, then frame/AV distribution").
 * A rendered frame sequence (or any ordered binary blob list) is published as
 * a set of content-addressed blocks plus a small JSON manifest that names them
 * in order:
 *
 * <pre>
 *   {"type":"jw-ipfs-frames","version":1,"name":"sheep-1","frames":["bafk...","bafk...",...]}
 * </pre>
 *
 * <p>One manifest CID addresses the whole sequence. Everything is verified
 * through {@link IpfsGenomeMirror}'s content-address contract: every frame is
 * checked against its CID before AND after the publish hop, and every fetch —
 * manifest first, then each frame — is checked against the CID that names it.
 * A poisoned mirror can therefore neither reorder, swap, nor substitute a
 * frame without the mismatch failing loudly. Failures are named IOExceptions;
 * nothing half-verified is ever returned.</p>
 *
 * <p><b>Size contract:</b> each frame is one block, so the transport's
 * single-block publish limit applies ({@link HttpIpfsTransport#MAX_PUBLISH_BYTES},
 * 1 MiB). Preview-resolution PNG frames sit well under it; oversized frames
 * fail with the transport's named "publish limit exceeded" error rather than
 * silently becoming an unverifiable multi-block DAG. The manifest is a few KB
 * at most (one 44-char CID per frame).</p>
 *
 * <p>The manifest format is hand-rolled JSON (the repo-wide no-new-dependency
 * convention) and deliberately strict: a fetched manifest must carry the exact
 * {@code type} and {@code version} this class writes before any frame bytes
 * are trusted from it.</p>
 */
public final class IpfsFrameArchive {

  /** Manifest marker type — fetched manifests must match exactly. */
  public static final String MANIFEST_TYPE = "jw-ipfs-frames";
  /** Manifest format version — fetched manifests must match exactly. */
  public static final int MANIFEST_VERSION = 1;

  private final IpfsGenomeMirror mirror;

  public IpfsFrameArchive(IpfsGenomeMirror mirror) {
    this.mirror = Objects.requireNonNull(mirror, "mirror == null");
  }

  /**
   * Publish an ordered frame sequence; returns the manifest CID that
   * addresses the whole archive.
   *
   * @param name   a label carried in the manifest (job name, scene, etc.)
   * @param frames ordered frame bytes (PNG or any binary encoding)
   * @return the content-address CID of the manifest
   * @throws IOException on any transport failure, oversized frame, or
   *                     verification failure (nothing misnamed is ever stored)
   */
  public String publish(String name, List<byte[]> frames) throws IOException {
    if (name == null) {
      throw new IllegalArgumentException("name == null");
    }
    if (frames == null || frames.isEmpty()) {
      throw new IllegalArgumentException("frames empty");
    }
    // Validate EVERY frame before publishing any: one bad entry must not
    // leave a partial archive behind on the daemon.
    for (int i = 0; i < frames.size(); i++) {
      byte[] frame = frames.get(i);
      if (frame == null || frame.length == 0) {
        throw new IllegalArgumentException("frame " + i + " is empty");
      }
    }
    List<String> cids = new ArrayList<>(frames.size());
    for (byte[] frame : frames) {
      // Verified before AND after the hop (mirror contract): the CID this
      // frame is named by cannot be wrong, and the stored bytes cannot differ.
      cids.add(mirror.publish(frame).toString());
    }
    byte[] manifest = manifestBytes(name, cids);
    return mirror.publish(manifest).toString();
  }

  /**
   * Fetch a frame sequence by manifest CID. Every layer is verified against
   * its name: the manifest against the requested CID, each frame against the
   * CID the (verified) manifest lists. Order is the manifest's order.
   *
   * @throws IOException on transport failure, content mismatch at any layer,
   *                     or a manifest this class did not write
   */
  public List<byte[]> fetch(String manifestCid) throws IOException {
    byte[] manifestRaw = mirror.fetchGenome(manifestCid); // verified vs manifestCid
    Manifest manifest = parseManifest(new String(manifestRaw, StandardCharsets.UTF_8));
    List<byte[]> out = new ArrayList<>(manifest.frameCids.size());
    for (int i = 0; i < manifest.frameCids.size(); i++) {
      // fetchGenome verifies each frame against the manifest-named CID, so a
      // poisoned mirror cannot substitute or reorder frames silently.
      out.add(mirror.fetchGenome(manifest.frameCids.get(i)));
    }
    return out;
  }

  /** The exact manifest bytes {@link #publish} writes (public for manifest tests). */
  public static byte[] manifestBytes(String name, List<String> frameCids) {
    StringBuilder sb = new StringBuilder(64 + frameCids.size() * 48);
    sb.append("{\"type\":\"").append(MANIFEST_TYPE)
        .append("\",\"version\":").append(MANIFEST_VERSION)
        .append(",\"name\":").append(quote(name))
        .append(",\"frames\":[");
    for (int i = 0; i < frameCids.size(); i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append(quote(frameCids.get(i)));
    }
    sb.append("]}");
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  /** Parsed manifest: name + ordered frame CIDs. */
  static final class Manifest {
    final String name;
    final List<String> frameCids;

    Manifest(String name, List<String> frameCids) {
      this.name = name;
      this.frameCids = frameCids;
    }
  }

  /**
   * Strict manifest parse: type and version must match what this class writes
   * before any CID inside is trusted. Hand-rolled, matching the repo's
   * no-new-dependency JSON convention (same shape as DecentralizedClient.Protocol).
   */
  static Manifest parseManifest(String json) throws IOException {
    String type = stringField(json, "type");
    if (!MANIFEST_TYPE.equals(type)) {
      throw new IOException("not a frame manifest (type '" + type + "')");
    }
    int version = (int) numberField(json, "version");
    if (version != MANIFEST_VERSION) {
      throw new IOException("unsupported frame manifest version " + version);
    }
    String name = stringField(json, "name");
    List<String> cids = parseStringArray(json, "frames");
    if (cids.isEmpty()) {
      throw new IOException("frame manifest lists no frames");
    }
    return new Manifest(name, cids);
  }

  private static List<String> parseStringArray(String json, String key) throws IOException {
    int colon = findKey(json, key);
    int i = colon + 1;
    while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
      i++;
    }
    if (i >= json.length() || json.charAt(i) != '[') {
      throw new IOException("field '" + key + "' is not an array");
    }
    i++;
    List<String> out = new ArrayList<>();
    while (true) {
      while (i < json.length() && (Character.isWhitespace(json.charAt(i)) || json.charAt(i) == ',')) {
        i++;
      }
      if (i >= json.length()) {
        throw new IOException("unterminated array field '" + key + "'");
      }
      if (json.charAt(i) == ']') {
        return out;
      }
      if (json.charAt(i) != '"') {
        throw new IOException("array field '" + key + "' must contain strings");
      }
      StringBuilder sb = new StringBuilder();
      i++;
      while (i < json.length() && json.charAt(i) != '"') {
        sb.append(json.charAt(i++));
      }
      if (i >= json.length()) {
        throw new IOException("unterminated string in array field '" + key + "'");
      }
      i++;
      out.add(sb.toString());
    }
  }

  private static String stringField(String json, String key) throws IOException {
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
    while (i < json.length() && json.charAt(i) != '"') {
      sb.append(json.charAt(i++));
    }
    if (i >= json.length()) {
      throw new IOException("unterminated string field '" + key + "'");
    }
    return sb.toString();
  }

  private static double numberField(String json, String key) throws IOException {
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

  /** JSON string literal for the manifest writer (no control chars in names/CIDs). */
  private static String quote(String s) {
    StringBuilder sb = new StringBuilder(s.length() + 2);
    sb.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '"' || c == '\\') {
        sb.append('\\').append(c);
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
}
