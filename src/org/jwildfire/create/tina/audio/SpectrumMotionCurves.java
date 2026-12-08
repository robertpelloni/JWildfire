package org.jwildfire.create.tina.audio;

import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

import org.jwildfire.create.tina.base.motion.MotionCurve;
import org.jwildfire.create.tina.audio.AudioSpectrumService.SpectrumTimeline;

/**
 * Maps an offline audio spectrum envelope onto motion curves - the "Easy
 * Movie Maker audio hookup" (IDEAS.md FFT entry follow-up: {@code
 * SpectrumTimeline -> motion curves}).
 *
 * <p>A recorded .wav/.mp3 is analyzed to a {@link SpectrumTimeline}; this
 * folds each frame's magnitudes into a band envelope using EXACTLY the same
 * proportional bin folding as the live audio-reactive engine mode ({@code
 * AudioCaptureSpectrumSource}: bass [1,4%), mid [4,16%), treble [16,48%) of
 * the magnitude bins, mean of finite entries), so "bass" means the same thing
 * offline and live. The envelope is normalized to the track's own peak
 * (silence settles to {@code base}, no 0/0), optionally EMA-smoothed, and
 * written as {@code base + gain * envelope} clamped to [0, 1].</p>
 *
 * <p>Frame mapping (contract-tested): timeline hop {@code i} lands on movie
 * frame {@code round(i * hopSize * fps / sampleRate)}; sub-frame hops merge
 * per movie frame with the peak winning (peaks matter for audio reactivity).
 * Fill semantics: the curve is CLEARED first and ends up with exactly the
 * produced keyframes in ascending frame order, then enabled - a filled curve
 * that stays disabled would silently do nothing.</p>
 */
public final class SpectrumMotionCurves {

  /** The three folded bands, matching AudioCaptureSpectrumSource's indices. */
  public enum Band {
    BASS, MID, TREBLE
  }

  private SpectrumMotionCurves() {
  }

  /**
   * Fills {@code curve} with the band envelope of {@code timeline}.
   *
   * @param curve     target; cleared first, then exactly the produced keys
   * @param timeline  offline analysis result (AudioSpectrumService)
   * @param fps       movie frames per second (the curve's x unit)
   * @param band      which folded band to track
   * @param base      value at silence (clamped into [0,1])
   * @param gain      value span at full envelope (added to base, clamped)
   * @param smoothing EMA factor in [0, 0.99]; 0 = raw envelope
   */
  public static void fillCurve(MotionCurve curve, SpectrumTimeline timeline, int fps, Band band,
      double base, double gain, double smoothing) throws IOException {
    if (curve == null) {
      throw new IOException("no motion curve");
    }
    if (band == null) {
      throw new IOException("no band");
    }
    if (timeline == null || timeline.frames == null || timeline.frames.isEmpty()) {
      throw new IOException("empty spectrum timeline");
    }
    if (fps <= 0 || timeline.hopSize <= 0 || timeline.sampleRate <= 0) {
      throw new IOException("bad timing: fps=" + fps + " hop=" + timeline.hopSize
          + " rate=" + timeline.sampleRate);
    }
    double sm = Math.max(0.0, Math.min(0.99, smoothing));
    double b = clamp01(base);

    int n = timeline.frames.size();
    double[] energy = new double[n];
    double max = 0;
    for (int i = 0; i < n; i++) {
      energy[i] = bandEnergy(timeline.frames.get(i), band);
      if (energy[i] > max) {
        max = energy[i];
      }
    }

    // EMA over timeline order, normalize to the track peak, merge per movie
    // frame with the peak winning, clamp to [0,1].
    Map<Integer, Double> merged = new TreeMap<>();
    double prev = 0;
    for (int i = 0; i < n; i++) {
      prev = sm * prev + (1 - sm) * energy[i];
      double rel = max > 0 ? prev / max : 0.0;
      double value = clamp01(b + gain * rel);
      int frame = (int) Math.round(i * (double) timeline.hopSize * fps / timeline.sampleRate);
      Double old = merged.get(frame);
      if (old == null || value > old) {
        merged.put(frame, value);
      }
    }

    curve.clear();
    for (Map.Entry<Integer, Double> entry : merged.entrySet()) {
      curve.addKeyFrame(entry.getKey(), entry.getValue());
    }
    curve.setEnabled(true);
  }

  /**
   * The shared band folding (mirrors AudioCaptureSpectrumSource exactly):
   * bass [1,4%), mid [4,16%), treble [16,48%) of the magnitude bins; the
   * result is the mean of the finite entries in range (0 when none). NaN and
   * infinite magnitudes are ignored rather than poisoning the mean.
   */
  public static double bandEnergy(float[] spectrum, Band band) {
    if (spectrum == null || spectrum.length < 4 || band == null) {
      return 0.0;
    }
    int len = spectrum.length;
    int lo;
    int hi;
    switch (band) {
      case BASS:
        lo = 1;
        hi = Math.max(2, len * 4 / 100);
        break;
      case MID:
        lo = Math.max(1, len * 4 / 100);
        hi = Math.max(2, len * 16 / 100);
        break;
      default:
        lo = Math.max(1, len * 16 / 100);
        hi = Math.max(2, len * 48 / 100);
    }
    hi = Math.min(hi, len);
    double sum = 0;
    int count = 0;
    for (int i = lo; i < hi; i++) {
      float v = spectrum[i];
      if (Float.isFinite(v)) {
        sum += v;
        count++;
      }
    }
    return count == 0 ? 0.0 : Math.max(0.0, sum / count);
  }

  private static double clamp01(double v) {
    if (!Double.isFinite(v)) {
      return 0.0;
    }
    return Math.max(0.0, Math.min(1.0, v));
  }
}
