package org.jwildfire.electricsheep.ipfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * HttpIpfsTransport against an in-process stub of the IPFS HTTP API (the
 * JDK's built-in HttpServer — no daemon, no new dependencies). Real HTTP
 * round-trips exercise the endpoint shape, status handling, the daemon
 * liveness ping that keeps "daemon down" distinct from "block absent", and
 * (phase 2) the /api/v0/add publish path including its multipart envelope.
 */
public class HttpIpfsTransportTest {

  private HttpServer server;
  private String apiBase;
  private final byte[] block = "<flame/>".getBytes(StandardCharsets.UTF_8);
  private volatile int catStatus = 200;
  private volatile int idStatus = 200;
  private volatile int addStatus = 200;
  private volatile String addHashOverride;
  private volatile boolean addOmitHash;
  private volatile byte[] lastAddContent;

  @BeforeEach
  public void startStub() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/api/v0/cat", exchange -> {
      if (catStatus == 200) {
        exchange.sendResponseHeaders(200, block.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(block);
        }
      }
      else {
        byte[] err = "block not found".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(catStatus, err.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(err);
        }
      }
    });
    server.createContext("/api/v0/id", exchange -> {
      if (idStatus == 200) {
        byte[] id = "{\"ID\":\"stub\"}".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, id.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(id);
        }
      }
      else {
        exchange.sendResponseHeaders(idStatus, -1);
      }
    });
    server.createContext("/api/v0/add", exchange -> {
      byte[] body = exchange.getRequestBody().readAllBytes();
      if (addStatus == 200) {
        lastAddContent = extractMultipartFile(body);
        String hash = addHashOverride != null ? addHashOverride : IpfsCid.of(lastAddContent).toString();
        String json = addOmitHash
            ? "{\"Name\":\"blob\"}"
            : "{\"Name\":\"blob\",\"Hash\":\"" + hash + "\",\"Size\":\"" + lastAddContent.length + "\"}";
        byte[] resp = json.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, resp.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(resp);
        }
      }
      else {
        byte[] err = "add failed".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(addStatus, err.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(err);
        }
      }
    });
    server.start();
    apiBase = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  public void stopStub() {
    server.stop(0);
  }

  /** Pull the single form field's bytes out of the hand-rolled multipart envelope. */
  private static byte[] extractMultipartFile(byte[] body) {
    String marker = "\r\n\r\n";
    String asText = new String(body, StandardCharsets.ISO_8859_1); // byte-transparent
    int start = asText.indexOf(marker);
    int end = asText.lastIndexOf("\r\n--jwildfire-ipfs-publish--");
    if (start < 0 || end < 0) {
      return new byte[0];
    }
    start += marker.length();
    byte[] out = new byte[end - start];
    System.arraycopy(body, start, out, 0, out.length);
    return out;
  }

  @Test
  public void fetchReturnsBlockBytes() throws Exception {
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    byte[] got = t.fetch(IpfsCid.of(block));
    assertTrue(java.util.Arrays.equals(block, got), "cat bytes come back intact");
  }

  @Test
  public void httpErrorSurfacesAsIOExceptionWithStatus() {
    catStatus = 500;
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    IOException e = assertThrows(IOException.class, () -> t.fetch(IpfsCid.of(block)));
    assertTrue(e.getMessage().contains("HTTP 500"), e.getMessage());
    assertTrue(e.getMessage().contains("block not found"), "error body is in the message");
  }

  @Test
  public void daemonDownSurfacesAsIOException() {
    server.stop(0); // nothing listening anymore
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    IOException e = assertThrows(IOException.class, () -> t.fetch(IpfsCid.of(block)));
    assertTrue(e.getMessage().contains("IPFS"), e.getMessage());
  }

  @Test
  public void pingSeparatesDaemonLivenessFromBlockAvailability() throws Exception {
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    t.ping(); // live daemon answers /api/v0/id
    catStatus = 500; // ...even when it lacks the block we want
    IOException e = assertThrows(IOException.class, () -> t.fetch(IpfsCid.of(block)));
    assertTrue(e.getMessage().contains("HTTP 500"), e.getMessage());
    idStatus = 500; // daemon itself broken now
    assertThrows(IOException.class, t::ping);
  }

  @Test
  public void validationRejectsBadConfig() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> new HttpIpfsTransport(null));
    assertThrows(IllegalArgumentException.class, () -> new HttpIpfsTransport("  "));
    assertThrows(IllegalArgumentException.class, () -> new HttpIpfsTransport(apiBase, 0, 1000));
    assertThrows(IllegalArgumentException.class, () -> new HttpIpfsTransport(apiBase, 1000, 0));
    assertThrows(NullPointerException.class, () -> new HttpIpfsTransport(apiBase).fetch(null));
    // Trailing slash is normalized so the endpoint URL does not double up.
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase + "/");
    assertTrue(java.util.Arrays.equals(block, t.fetch(IpfsCid.of(block))),
        "normalized base must reach the same stub");
  }

  @Test
  public void defaultBaseIsTheLocalDaemon() {
    assertEquals("http://127.0.0.1:5001", HttpIpfsTransport.DEFAULT_API_BASE);
  }

  // ------------------------------------------------------------------
  // Phase 2: /api/v0/add publish path (multipart envelope, single-block raw)
  // ------------------------------------------------------------------

  @Test
  public void putPublishesBytesAndReturnsContentAddressedCid() throws Exception {
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    byte[] content = "<flame name=\"publish\"/>".getBytes(StandardCharsets.UTF_8);
    IpfsCid cid = t.put(content);
    assertEquals(IpfsCid.of(content).toString(), cid.toString(),
        "single-block raw add must return exactly the content-computable CID");
    assertTrue(java.util.Arrays.equals(content, lastAddContent),
        "the multipart envelope must carry the bytes unchanged");
  }

  @Test
  public void putRejectsOversizedContentForSingleBlockContract() {
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    byte[] big = new byte[HttpIpfsTransport.MAX_PUBLISH_BYTES + 1];
    IOException e = assertThrows(IOException.class, () -> t.put(big));
    assertTrue(e.getMessage().contains("publish limit exceeded"), e.getMessage());
  }

  @Test
  public void putRejectsEmptyContent() {
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    assertThrows(IllegalArgumentException.class, () -> t.put(new byte[0]));
    assertThrows(NullPointerException.class, () -> t.put(null));
  }

  @Test
  public void putHttpErrorSurfacesWithStatusAndDetail() {
    addStatus = 500;
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    IOException e = assertThrows(IOException.class,
        () -> t.put("<flame/>".getBytes(StandardCharsets.UTF_8)));
    assertTrue(e.getMessage().contains("HTTP 500"), e.getMessage());
    assertTrue(e.getMessage().contains("add failed"), "error body is in the message");
  }

  @Test
  public void putUnusableHashSurfacesAsNamedIOException() {
    addHashOverride = "not-a-cid";
    HttpIpfsTransport t = new HttpIpfsTransport(apiBase);
    IOException e = assertThrows(IOException.class,
        () -> t.put("<flame/>".getBytes(StandardCharsets.UTF_8)));
    assertTrue(e.getMessage().contains("unusable Hash"), e.getMessage());
    addOmitHash = true;
    IOException e2 = assertThrows(IOException.class,
        () -> t.put("<flame/>".getBytes(StandardCharsets.UTF_8)));
    assertTrue(e2.getMessage().contains("no Hash field"), e2.getMessage());
  }
}
