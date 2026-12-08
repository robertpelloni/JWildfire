package org.jwildfire.ml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * PythonRpcMlBridge against an in-process mock HTTP server (JDK HttpServer) —
 * runs headlessly with no Python. Verifies the wire contract
 * {"model":id,"data":[...],"shape":[...]} / {"data":[...],"shape":[...]},
 * availability probing, and error surfacing.
 */
public class PythonRpcMlBridgeTest {

  private HttpServer server;
  private String endpoint;
  private final AtomicReference<String> lastRequestBody = new AtomicReference<>();

  @BeforeEach
  public void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/health", exchange -> respond(exchange, 200, "{\"status\":\"ok\"}"));
    server.createContext("/infer", exchange -> {
      lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      // canned model: doubles the input, same shape
      respond(exchange, 200, "{\"data\":[2.0,4.0,6.0],\"shape\":[1,3]}");
    });
    server.start();
    endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  public void tearDown() {
    server.stop(0);
  }

  private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream os = exchange.getResponseBody()) {
      os.write(bytes);
    }
  }

  @Test
  public void testInferRoundTrip() throws MlException {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      MlTensor out = bridge.infer("demo", new MlTensor(new float[] { 1f, 2f, 3f }, new long[] { 1, 3 }));
      assertEquals(3, out.size());
      assertEquals(2f, out.data()[0]);
      assertEquals(4f, out.data()[1]);
      assertEquals(6f, out.data()[2]);
      assertEquals(1L, out.shape()[0]);
      assertEquals(3L, out.shape()[1]);

      String sent = lastRequestBody.get();
      assertTrue(sent.startsWith("{\"model\":\"demo\",\"data\":[1.0,2.0,3.0],\"shape\":[1,3]}"),
          "request must match the wire schema, got: " + sent);
    }
  }

  @Test
  public void testIsAvailable() {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      assertTrue(bridge.isAvailable());
    }
    // Dead endpoint (port 1): must report false quickly, not blow up
    try (PythonRpcMlBridge dead = new PythonRpcMlBridge("http://127.0.0.1:1", Duration.ofMillis(500))) {
      assertFalse(dead.isAvailable());
    }
  }

  @Test
  public void testHttpErrorSurfacesAsMlException() {
    server.removeContext("/infer");
    server.createContext("/infer", exchange -> respond(exchange, 500, "{\"error\":\"boom\"}"));
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      MlException e = assertThrows(MlException.class, () -> bridge.infer("demo", MlTensor.vector(1f)));
      assertTrue(e.getMessage().contains("500"));
    }
  }

  @Test
  public void testMalformedResponseSurfacesAsMlException() {
    server.removeContext("/infer");
    server.createContext("/infer", exchange -> respond(exchange, 200, "not json at all"));
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      assertThrows(MlException.class, () -> bridge.infer("demo", MlTensor.vector(1f)));
    }
  }

  @Test
  public void testShapeMismatchInResponseRejected() {
    server.removeContext("/infer");
    server.createContext("/infer", exchange -> respond(exchange, 200, "{\"data\":[1.0],\"shape\":[2]}"));
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      MlException e = assertThrows(MlException.class, () -> bridge.infer("demo", MlTensor.vector(1f)));
      assertTrue(e.getMessage().contains("invalid response tensor"));
    }
  }

  @Test
  public void testModelIdEscaping() throws MlException {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      bridge.infer("a\"b\\c", MlTensor.vector(1f, 2f, 3f));
      assertTrue(lastRequestBody.get().contains("\"model\":\"a\\\"b\\\\c\""));
    }
  }

  @Test
  public void testPrettyPrintedResponseParses() {
    server.removeContext("/infer");
    server.createContext("/infer", exchange -> respond(exchange, 200, "{\n  \"shape\" : [ 1, 3 ],\n  \"data\" : [ 2.0, 4.0, 6.0 ]\n}"));
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      try {
        MlTensor out = bridge.infer("demo", MlTensor.vector(1f, 2f, 3f));
        assertEquals(3, out.size());
      }
      catch (MlException e) {
        throw new AssertionError("pretty-printed JSON must parse", e);
      }
    }
  }
}
