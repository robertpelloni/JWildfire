package org.jwildfire.create.tina.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Contract tests for the extracted spectrum service: the FFT math must be
 * trustworthy before anything (Easy Movie Maker, the Music Visualizer) leans
 * on it. Sine-peak detection is the classic ground truth — a unit sine at an
 * exact bin k concentrates all energy there with magnitude N/2.
 */
public class AudioSpectrumServiceTest {

  private static final int N = 1024;
  private static final int RATE = 44100;

  @Test
  public void testSinePeakDetection() {
    AudioSpectrumService svc = new AudioSpectrumService(N);
    float[] pcm = new float[N];
    int bin = 32;
    for (int n = 0; n < N; n++) {
      pcm[n] = (float) Math.sin(2 * Math.PI * bin * n / N);
    }
    float[] spectrum = svc.computeSpectrum(pcm);
    assertEquals(bin, AudioSpectrumService.peakBin(spectrum), "sine peaks at its bin");
    assertEquals(N / 2.0f, spectrum[bin], N / 2.0f * 0.01f, "magnitude ~ N/2 for unit amplitude");
  }

  @Test
  public void testSilenceGivesZeroSpectrum() {
    AudioSpectrumService svc = new AudioSpectrumService(N);
    float[] spectrum = svc.computeSpectrum(new float[N]);
    for (float v : spectrum) {
      assertEquals(0f, v, 1e-6f);
    }
  }

  @Test
  public void testBytesToPcmEndianness() {
    // 0x4000 = 16384 -> 0.5f, in both byte orders
    assertEquals(0.5f, AudioSpectrumService.bytesToPcm(new byte[] { 0x00, 0x40 }, 2, false, 1.0f)[0], 1e-6f);
    assertEquals(0.5f, AudioSpectrumService.bytesToPcm(new byte[] { 0x40, 0x00 }, 2, true, 1.0f)[0], 1e-6f);
    // signed: 0xC000 = -16384 -> -0.5f
    assertEquals(-0.5f, AudioSpectrumService.bytesToPcm(new byte[] { 0x00, (byte) 0xC0 }, 2, false, 1.0f)[0], 1e-6f);
  }

  @Test
  public void testAnalyzePcmFrameGeometry() {
    AudioSpectrumService svc = new AudioSpectrumService(N);
    float[] pcm = new float[4096];
    AudioSpectrumService.SpectrumTimeline t = svc.analyzePcm(pcm, RATE, N / 2);
    assertEquals(7, t.frames.size(), "(4096-1024)/512 + 1 full windows");
    assertEquals(0.0, t.frameTimeMs(0), 1e-9);
    assertEquals(1000.0 * 512 / RATE, t.frameTimeMs(1), 1e-9);
  }

  @Test
  public void testWavFileAnalysis(@TempDir File tmp) throws Exception {
    AudioSpectrumService svc = new AudioSpectrumService(N);
    float[] pcm = new float[N * 2];
    int bin = 32;
    for (int n = 0; n < pcm.length; n++) {
      pcm[n] = (float) Math.sin(2 * Math.PI * bin * n / N);
    }
    File wav = new File(tmp, "sine.wav");
    AudioSpectrumService.writeWav(pcm, RATE, wav);
    AudioSpectrumService.SpectrumTimeline t = svc.analyzeWav(wav);
    assertTrue(t.frames.size() >= 2, "two windows analyzed");
    assertEquals(bin, AudioSpectrumService.peakBin(t.frames.get(0)), "file spectrum peaks at the sine bin");
    assertEquals(RATE, t.sampleRate);
  }
}
