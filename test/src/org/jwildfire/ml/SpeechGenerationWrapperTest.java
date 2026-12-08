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
 * SpeechGenerationWrapper against the JDK mock HTTP server — headless, no
 * real F5-TTS/Zonos. Verifies the text/speed params travel on the wire (with
 * JSON string escaping) and validation stays tight.
 */
public class SpeechGenerationWrapperTest {

  private HttpServer server;
  private String endpoint;
  private final AtomicReference<String> lastRequestBody = new AtomicReference<>();

  @BeforeEach
  public void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/infer", exchange -> {
      lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      // canned model: 4-sample mono waveform
      respond(exchange, 200, "{\"data\":[0.1,-0.2,0.3,-0.4],\"shape\":[4]}");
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
  public void testSpeakSendsTextAndSpeed() throws MlException {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      SpeechGenerationWrapper wrapper = new SpeechGenerationWrapper(bridge, SpeechGenerationWrapper.MODEL_F5_TTS);

      MlTensor audio = wrapper.speak("Hello \"world\"\nline2", 1.5);

      assertEquals(4, audio.size());
      assertEquals(0.1f, audio.data()[0]);
      assertEquals(4L, audio.shape()[0]);
      assertEquals(SpeechGenerationWrapper.MODEL_F5_TTS, wrapper.modelId());

      String sent = lastRequestBody.get();
      assertTrue(sent.contains("\"model\":\"f5-tts\""), "request: " + sent);
      assertTrue(sent.contains("Hello \\\"world\\\"\\nline2"), "text JSON-escaped on the wire: " + sent);
      assertTrue(sent.contains("\"speed\":1.5"), "speed param: " + sent);
      assertTrue(sent.contains("\"shape\":[0]"), "empty input tensor channel: " + sent);
    }
  }

  @Test
  public void testDefaultSpeed() throws MlException {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      SpeechGenerationWrapper wrapper = new SpeechGenerationWrapper(bridge, SpeechGenerationWrapper.MODEL_ZONOS);
      wrapper.speak("hi");
      assertTrue(lastRequestBody.get().contains("\"speed\":1.0"), lastRequestBody.get());
    }
  }

  @Test
  public void testValidation() {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      SpeechGenerationWrapper wrapper = new SpeechGenerationWrapper(bridge, SpeechGenerationWrapper.MODEL_F5_TTS);
      assertThrows(IllegalArgumentException.class, () -> wrapper.speak(null));
      assertThrows(IllegalArgumentException.class, () -> wrapper.speak("   "));
      assertThrows(IllegalArgumentException.class, () -> wrapper.speak("hi", 0.0));
      assertThrows(IllegalArgumentException.class, () -> wrapper.speak("hi", 4.5));
      assertThrows(IllegalArgumentException.class, () -> wrapper.speak("hi", Double.NaN));
    }
  }

  @Test
  public void testEmptyTensorIsConstructible() {
    MlTensor empty = new MlTensor(new float[0], new long[] { 0 });
    assertEquals(0, empty.size());
    assertThrows(IllegalArgumentException.class, () -> new MlTensor(new float[0], new long[] { -1 }));
  }
}
