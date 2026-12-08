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
 * StableDiffusionWrapper + AudioReactiveParams against the JDK mock HTTP
 * server — headless, no real diffusion model. Verifies the wire params,
 * response passthrough, and the deterministic audio perturbation.
 */
public class StableDiffusionWrapperTest {

  private HttpServer server;
  private String endpoint;
  private final AtomicReference<String> lastRequestBody = new AtomicReference<>();

  @BeforeEach
  public void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/infer", exchange -> {
      lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      // canned model: 3x2x2 image tensor
      respond(exchange, 200, "{\"data\":[0.1,0.2,0.3,0.4,0.5,0.6,0.7,0.8,0.9,1.0,1.1,1.2],\"shape\":[3,2,2]}");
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
  public void testGenerateWireContract() throws MlException {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      StableDiffusionWrapper wrapper = new StableDiffusionWrapper(bridge, StableDiffusionWrapper.MODEL_SDXL);

      MlTensor image = wrapper.generate("a cat \"in space\"", "blurry, lowres", 42L, 30, 7.5);

      assertEquals(12, image.size());
      assertEquals(3L, image.shape()[0]);
      assertEquals(StableDiffusionWrapper.MODEL_SDXL, wrapper.modelId());

      String sent = lastRequestBody.get();
      assertTrue(sent.contains("\"model\":\"sdxl\""), "request: " + sent);
      assertTrue(sent.contains("a cat \\\"in space\\\""), "prompt JSON-escaped: " + sent);
      assertTrue(sent.contains("\"negative\":\"blurry, lowres\""), "negative prompt: " + sent);
      assertTrue(sent.contains("\"seed\":42.0"), "seed: " + sent);
      assertTrue(sent.contains("\"steps\":30.0"), "steps: " + sent);
      assertTrue(sent.contains("\"cfg\":7.5"), "cfg: " + sent);
    }
  }

  @Test
  public void testAudioReactiveMappingIsDeterministic() {
    float[] spectrum = new float[30];
    for (int i = 0; i < 10; i++) {
      spectrum[i] = 3f;       // bass band
      spectrum[10 + i] = 1f;  // mid band
      spectrum[20 + i] = 0f;  // treble band
    }
    AudioReactiveParams a = AudioReactiveParams.fromSpectrum(spectrum);
    AudioReactiveParams b = AudioReactiveParams.fromSpectrum(spectrum);
    assertEquals(a, b, "mapping must be a pure function");

    assertEquals(3.0 / 4.0, a.bassEnergy(), 1e-9, "saturating normalize: 3/(3+1)");
    assertEquals(0.5, a.midEnergy(), 1e-9);
    assertEquals(0.0, a.trebleEnergy(), 1e-9);
    assertEquals(3.0 * 0.75, a.cfgDelta(), 1e-9);
    assertEquals(0, a.stepsDelta());
    assertEquals(5000L, a.seedJitter(), "mid energy 0.5 * 10000");

    AudioReactiveParams silent = AudioReactiveParams.fromSpectrum(new float[12]);
    assertEquals(0.0, silent.cfgDelta());
    assertEquals(0, silent.stepsDelta());
    assertEquals(0L, silent.seedJitter());
  }

  @Test
  public void testTrebleDrivesStepsBassDrivesCfg() {
    float[] bassHeavy = new float[30];
    float[] trebleHeavy = new float[30];
    for (int i = 0; i < 10; i++) {
      bassHeavy[i] = 5f;
      trebleHeavy[20 + i] = 5f;
    }
    AudioReactiveParams bass = AudioReactiveParams.fromSpectrum(bassHeavy);
    AudioReactiveParams treble = AudioReactiveParams.fromSpectrum(trebleHeavy);
    assertTrue(bass.cfgDelta() > treble.cfgDelta(), "bass drives cfg");
    assertTrue(treble.stepsDelta() > bass.stepsDelta(), "treble drives steps");
  }

  @Test
  public void testGenerateReactivePerturbsParams() throws MlException {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      StableDiffusionWrapper wrapper = new StableDiffusionWrapper(bridge, StableDiffusionWrapper.MODEL_FLUX);

      float[] spectrum = new float[30];
      java.util.Arrays.fill(spectrum, 0, 10, 3f); // bass = 0.75 -> cfg + 2.25

      wrapper.generateReactive("reactive prompt", null, 100L, 20, 7.0, spectrum);

      String sent = lastRequestBody.get();
      assertTrue(sent.contains("\"cfg\":9.25"), "cfg perturbed by bass: " + sent);
      assertTrue(sent.contains("\"seed\":100.0"), "seed unchanged (mid silent): " + sent);
      assertTrue(sent.contains("\"steps\":20.0"), "steps unchanged (treble silent): " + sent);
      assertTrue(sent.contains("\"audio_bass\":0.75"), "band energies travel for the service: " + sent);
    }
  }

  @Test
  public void testValidation() {
    try (PythonRpcMlBridge bridge = new PythonRpcMlBridge(endpoint, Duration.ofSeconds(5))) {
      StableDiffusionWrapper wrapper = new StableDiffusionWrapper(bridge, StableDiffusionWrapper.MODEL_SDXL);
      assertThrows(IllegalArgumentException.class, () -> wrapper.generate(null, null, 0, 30, 7.0));
      assertThrows(IllegalArgumentException.class, () -> wrapper.generate(" ", null, 0, 30, 7.0));
      assertThrows(IllegalArgumentException.class, () -> wrapper.generate("x", null, -1, 30, 7.0));
      assertThrows(IllegalArgumentException.class, () -> wrapper.generate("x", null, 0, 0, 7.0));
      assertThrows(IllegalArgumentException.class, () -> wrapper.generate("x", null, 0, 151, 7.0));
      assertThrows(IllegalArgumentException.class, () -> wrapper.generate("x", null, 0, 30, 41.0));
      assertThrows(IllegalArgumentException.class, () -> wrapper.generate("x", null, 0, 30, Double.NaN));
      assertThrows(IllegalArgumentException.class,
          () -> wrapper.generateReactive("x", null, 0, 30, 7.0, null));
    }
  }
}
