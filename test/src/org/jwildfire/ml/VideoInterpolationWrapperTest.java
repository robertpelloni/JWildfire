package org.jwildfire.ml;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * VideoInterpolationWrapper against the JDK mock HTTP server — headless, no
 * real FILM/RIFE. Verifies the packed wire layout (data = [A..., B...],
 * shape = [2]+frameShape, params.alpha) and input validation.
 */
public class VideoInterpolationWrapperTest {

  private HttpServer server;
  private String endpoint;
  private final AtomicReference<String> lastRequestBody = new AtomicReference<>();

  @BeforeEach
  public void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/infer", exchange -> {
      lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      // canned model: returns a 1-element result tensor
      respond(exchange, 200, "{\"data\":[9.0],\"shape\":[1]}");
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
  public void testInterpolatePacksFramesAndAlpha() throws MlException {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      VideoInterpolationWrapper wrapper = new VideoInterpolationWrapper(bridge, VideoInterpolationWrapper.MODEL_RIFE);

      MlTensor frameA = new MlTensor(new float[] { 1f, 2f }, new long[] { 1, 2 });
      MlTensor frameB = new MlTensor(new float[] { 3f, 4f }, new long[] { 1, 2 });
      MlTensor out = wrapper.interpolate(frameA, frameB, 0.5);

      assertEquals(9f, out.data()[0], "response tensor passes through");
      assertEquals(VideoInterpolationWrapper.MODEL_RIFE, wrapper.modelId());

      String sent = lastRequestBody.get();
      assertTrue(sent.contains("\"model\":\"rife\""), "request: " + sent);
      assertTrue(sent.contains("\"data\":[1.0,2.0,3.0,4.0]"), "frames concat A-then-B: " + sent);
      assertTrue(sent.contains("\"shape\":[2,1,2]"), "shape = [2]+frameShape: " + sent);
      assertTrue(sent.contains("\"params\":{\"alpha\":0.5}"), "alpha travels as a param: " + sent);
    }
  }

  @Test
  public void testShapeMismatchRejected() {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      VideoInterpolationWrapper wrapper = new VideoInterpolationWrapper(bridge, VideoInterpolationWrapper.MODEL_FILM);
      MlTensor frameA = new MlTensor(new float[] { 1f, 2f }, new long[] { 1, 2 });
      MlTensor frameB = new MlTensor(new float[] { 3f, 4f, 5f }, new long[] { 1, 3 });
      assertThrows(IllegalArgumentException.class, () -> wrapper.interpolate(frameA, frameB, 0.5));
    }
  }

  @Test
  public void testAlphaRangeEnforced() {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      VideoInterpolationWrapper wrapper = new VideoInterpolationWrapper(bridge, VideoInterpolationWrapper.MODEL_FILM);
      MlTensor frame = MlTensor.vector(1f, 2f);
      assertThrows(IllegalArgumentException.class, () -> wrapper.interpolate(frame, frame, -0.1));
      assertThrows(IllegalArgumentException.class, () -> wrapper.interpolate(frame, frame, 1.1));
      assertThrows(IllegalArgumentException.class, () -> wrapper.interpolate(frame, frame, Double.NaN));
    }
  }

  @Test
  public void testPackFramesLayout() {
    MlTensor a = new MlTensor(new float[] { 1f, 2f, 3f }, new long[] { 1, 3 });
    MlTensor b = new MlTensor(new float[] { 4f, 5f, 6f }, new long[] { 1, 3 });
    MlTensor packed = VideoInterpolationWrapper.packFrames(a, b);
    assertEquals(6, packed.size());
    assertEquals(2L, packed.shape()[0]);
    assertEquals(1L, packed.shape()[1]);
    assertEquals(3L, packed.shape()[2]);
    assertEquals(4f, packed.data()[3], "second half is frame B");
  }
}
