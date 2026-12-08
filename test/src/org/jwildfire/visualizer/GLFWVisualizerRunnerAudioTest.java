package org.jwildfire.visualizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Pub/sub wiring contract for the legacy GL path: GLFWVisualizerRunner must
 * consume audio through AudioListener.onAudioData — the same contract the
 * JavaFX MusicVisualizerController uses — so both frontends stay compatible
 * through the JavaFX rewrite. Runs headlessly: no GLFW window, no microphone.
 */
public class GLFWVisualizerRunnerAudioTest {

  private static final class StubVisualizer implements Visualizer {
    final List<float[]> pcmSeen = new ArrayList<>();
    final List<float[]> spectrumSeen = new ArrayList<>();

    @Override
    public String getName() {
      return "stub";
    }

    @Override
    public void init() {
    }

    @Override
    public void updateAudio(float[] pcmData, float[] spectrum) {
      pcmSeen.add(pcmData);
      spectrumSeen.add(spectrum);
    }

    @Override
    public void render(int width, int height) {
    }

    @Override
    public void dispose() {
    }
  }

  @Test
  public void testListenerPushReachesVisualizer() {
    StubVisualizer stub = new StubVisualizer();
    AudioCapture capture = new AudioCapture();
    GLFWVisualizerRunner runner = new GLFWVisualizerRunner(stub, capture);

    float[] pcm = new float[] { 0.1f, -0.2f };
    float[] spectrum = new float[] { 3f, 4f };
    // Simulate the capture thread's dispatch with a direct callback
    runner.onAudioData(pcm, spectrum);
    runner.deliverAudio();

    assertEquals(1, stub.pcmSeen.size());
    assertSame(pcm, stub.pcmSeen.get(0), "stable buffer identity passes through");
    assertSame(spectrum, stub.spectrumSeen.get(0), "stable buffer identity passes through");
  }

  @Test
  public void testNoDeliverBeforeCaptureStarts() {
    StubVisualizer stub = new StubVisualizer();
    AudioCapture capture = new AudioCapture();
    GLFWVisualizerRunner runner = new GLFWVisualizerRunner(stub, capture);

    // Never started, never pushed: buffers are null and must not reach the
    // visualizer (they used to, unchecked).
    runner.deliverAudio();
    assertTrue(stub.pcmSeen.isEmpty(), "null buffers must not reach the visualizer");
  }

  @Test
  public void testRunnerAutoJoinsAndLeavesTheBus() {
    StubVisualizer stub = new StubVisualizer();
    AudioCapture capture = new AudioCapture();
    assertEquals(0, capture.getListenerCount());
    GLFWVisualizerRunner runner = new GLFWVisualizerRunner(stub, capture);
    assertEquals(1, capture.getListenerCount(), "runner registers itself at construction");
    capture.removeListener(runner);
    assertEquals(0, capture.getListenerCount(), "runner can leave the bus");
  }
}
