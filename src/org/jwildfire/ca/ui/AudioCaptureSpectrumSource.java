package org.jwildfire.ca.ui;

import org.jwildfire.visualizer.AudioCapture;
import org.jwildfire.visualizer.AudioListener;

/**
 * Live microphone spectrum source for the audio-reactive Engine Lab mode:
 * wraps {@link AudioCapture}, keeps the latest FFT magnitudes, and folds
 * them into three normalized bands (bass / mid / treble) using a slowly
 * decaying auto-gain so the levels land in 0..1 regardless of the capture
 * sensitivity.
 */
public final class AudioCaptureSpectrumSource implements AudioReactiveBinding.SpectrumSource, AudioListener {

  private final AudioCapture capture = new AudioCapture();
  private float[] spectrum = new float[0];
  private float gain = 1e-3f;

  /** Starts microphone capture. Throws if no capture line is available. */
  public void start() throws Exception {
    capture.addListener(this);
    capture.start();
  }

  public void stop() {
    try {
      capture.stop();
    } catch (RuntimeException ignored) {
      // stopping a never-started capture is fine
    }
  }

  @Override
  public synchronized void onAudioData(float[] pcmData, float[] spectrumData) {
    spectrum = spectrumData.clone();
    for (float v : spectrumData) {
      if (Float.isFinite(v) && v > gain) {
        gain = v;
      }
    }
    gain *= 0.995f; // slow decay so quiet passages re-normalize
    if (gain < 1e-3f) {
      gain = 1e-3f;
    }
  }

  @Override
  public int bands() {
    return 3;
  }

  @Override
  public float level(int band) {
    float[] s;
    float g;
    synchronized (this) {
      s = spectrum;
      g = gain;
    }
    if (s.length < 4 || g <= 0) {
      return 0.0f;
    }
    // Proportional bin folding: bass ~[1,4%), mid ~[4,16%), treble ~[16,48%)
    // of the magnitude bins.
    int lo;
    int hi;
    if (band == 0) {
      lo = 1;
      hi = Math.max(2, s.length * 4 / 100);
    } else if (band == 1) {
      lo = Math.max(1, s.length * 4 / 100);
      hi = Math.max(2, s.length * 16 / 100);
    } else {
      lo = Math.max(1, s.length * 16 / 100);
      hi = Math.max(2, s.length * 48 / 100);
    }
    hi = Math.min(hi, s.length);
    float sum = 0;
    int n = 0;
    for (int i = lo; i < hi; i++) {
      float v = s[i];
      if (Float.isFinite(v)) {
        sum += v;
        n++;
      }
    }
    return n == 0 ? 0.0f : Math.max(0.0f, Math.min(1.0f, (sum / n) / g));
  }
}
