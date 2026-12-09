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
 * round-trips exercise the endpoint shape, status handling, and the daemon
 * liveness ping that keeps "daemon down" distinct from "block absent".
 */
public class HttpIpfsTransportTest {

  private HttpServer server;
  private String apiBase;
  private final byte[] block = "<flame/>".getBytes(StandardCharsets.UTF_8);
  private volatile int catStatus = 200;
  private volatile int idStatus = 200;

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
    server.start();
    apiBase = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  public void stopStub() {
    server.stop(0);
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
}
