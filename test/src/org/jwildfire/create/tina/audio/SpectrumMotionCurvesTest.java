package org.jwildfire.create.tina.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.jwildfire.create.tina.audio.AudioSpectrumService.SpectrumTimeline;
import org.jwildfire.create.tina.base.motion.MotionCurve;
import org.junit.jupiter.api.Test;

/**
 * Contract for {@link SpectrumMotionCurves}: the timeline->movie frame
 * mapping (including sub-frame hop merging with peak-wins), the
 * base+gain*envelope value mapping with peak normalization, silence settling
 * to base, EMA determinism, clear-then-fill semantics, the mirrored band
 * folding (bass [1,4%), mid [4,16%), treble [16,48%) of the bins), and loud
 * failures on bad input. Everything runs on synthetic timelines - no audio
 * files or services needed.
 */
public class SpectrumMotionCurvesTest {

  private static final int RATE = 1000;
  private static final int HOP = 100;

  /** Timeline whose BASS bins carry exactly the given energies (len-100 FFT). */
  private static SpectrumTimeline bassTimeline(double... energies) {
    SpectrumTimeline t = new SpectrumTimeline(RATE, HOP, 256);
    for (double v : energies) {
      float[] spec = new float[100];
      spec[1] = spec[2] = spec[3] = (float) v;
      t.frames.add(spec);
    }
    return t;
  }

  @Test
  public void frameMappingAndPeakMerge() throws IOException {
    // fps=4 -> hop i lands on round(0.4*i): 0,0,1,1,2. Energies make the
    // peak-wins rule observable at each merged frame.
    MotionCurve curve = new MotionCurve();
    SpectrumMotionCurves.fillCurve(curve, bassTimeline(1, 4, 2, 3, 1), 4,
        SpectrumMotionCurves.Band.BASS, 0, 1, 0);
    int[] x = curve.getX();
    double[] y = curve.getY();
    assertEquals(3, x.length, "5 hops at fps=4 merge to 3 movie frames");
    assertEquals(0, x[0]);
    assertEquals(1, x[1]);
    assertEquals(2, x[2]);
    // Normalized by peak (max=4): 1/4, 4/4, 2/4, 3/4, 1/4 -> merges take max.
    assertEquals(1.0, y[0], 1e-9, "frame 0 keeps the peak of hops 0-1");
    assertEquals(0.75, y[1], 1e-9, "frame 1 keeps the peak of hops 2-3");
    assertEquals(0.25, y[2], 1e-9);
    assertTrue(curve.isEnabled(), "a filled curve must be enabled");
  }

  @Test
  public void valueMappingBaseGainAndClamp() throws IOException {
    // fps=10 -> hop i lands exactly on frame i. Energies 1,2,4 -> rel
    // 0.25, 0.5, 1.0; base 0.1 + gain 0.8 -> 0.3, 0.5, 0.9.
    MotionCurve curve = new MotionCurve();
    SpectrumMotionCurves.fillCurve(curve, bassTimeline(1, 2, 4), 10,
        SpectrumMotionCurves.Band.BASS, 0.1, 0.8, 0);
    double[] y = curve.getY();
    assertEquals(3, y.length);
    assertEquals(0.3, y[0], 1e-9);
    assertEquals(0.5, y[1], 1e-9);
    assertEquals(0.9, y[2], 1e-9);
    // Clamping: base+gain beyond 1 must cap at 1.
    MotionCurve hot = new MotionCurve();
    SpectrumMotionCurves.fillCurve(hot, bassTimeline(1, 2, 4), 10,
        SpectrumMotionCurves.Band.BASS, 0.5, 2.0, 0);
    assertEquals(1.0, hot.getY()[2], 1e-9, "value must clamp to [0,1]");
  }

  @Test
  public void silenceSettlesToBase() throws IOException {
    MotionCurve curve = new MotionCurve();
    SpectrumMotionCurves.fillCurve(curve, bassTimeline(0, 0, 0), 10,
        SpectrumMotionCurves.Band.BASS, 0.4, 1.0, 0);
    for (double v : curve.getY()) {
      assertEquals(0.4, v, 1e-9, "silence must settle exactly to base");
    }
  }

  @Test
  public void smoothingIsDeterministic() throws IOException {
    double[] expected = { 0.125, 0.3125, 0.65625 }; // EMA 0.5 over 1,2,4 / peak 4
    for (int run = 0; run < 2; run++) {
      MotionCurve curve = new MotionCurve();
      SpectrumMotionCurves.fillCurve(curve, bassTimeline(1, 2, 4), 10,
          SpectrumMotionCurves.Band.BASS, 0, 1, 0.5);
      double[] y = curve.getY();
      assertEquals(3, y.length);
      for (int i = 0; i < 3; i++) {
        assertEquals(expected[i], y[i], 1e-9, "run " + run + " frame " + i);
      }
    }
  }

  @Test
  public void fillReplacesStaleKeys() throws IOException {
    MotionCurve curve = new MotionCurve();
    curve.addKeyFrame(0, 0.9);
    curve.addKeyFrame(5, 0.7);
    curve.addKeyFrame(99, 0.1);
    SpectrumMotionCurves.fillCurve(curve, bassTimeline(1, 2, 4), 10,
        SpectrumMotionCurves.Band.BASS, 0, 1, 0);
    assertEquals(3, curve.getX().length, "fill must clear then write exactly the produced keys");
    assertEquals(0, curve.getX()[0]);
    assertEquals(2, curve.getX()[2]);
  }

  @Test
  public void bandFoldingMatchesLiveConvention() {
    // Ramp spectrum: bin i has value i. Mirrors AudioCaptureSpectrumSource:
    // bass [1,4) -> mean(1,2,3) = 2; mid [4,16) -> mean(4..15) = 9.5;
    // treble [16,48) -> mean(16..47) = 31.5.
    float[] ramp = new float[100];
    for (int i = 0; i < 100; i++) {
      ramp[i] = i;
    }
    assertEquals(2.0, SpectrumMotionCurves.bandEnergy(ramp, SpectrumMotionCurves.Band.BASS), 1e-9);
    assertEquals(9.5, SpectrumMotionCurves.bandEnergy(ramp, SpectrumMotionCurves.Band.MID), 1e-9);
    assertEquals(31.5, SpectrumMotionCurves.bandEnergy(ramp, SpectrumMotionCurves.Band.TREBLE), 1e-9);
    // NaN/Inf entries are ignored, not averaged into the mean.
    ramp[5] = Float.NaN;
    assertEquals(109.0 / 11.0, SpectrumMotionCurves.bandEnergy(ramp, SpectrumMotionCurves.Band.MID), 1e-9,
        "mid bins 4..15 with bin 5 NaN -> mean of the 11 finite values (109/11)");
    // Degenerate spectra fold to 0, never NaN.
    assertEquals(0.0, SpectrumMotionCurves.bandEnergy(new float[] { 1, 2, 3 }, SpectrumMotionCurves.Band.BASS), 1e-9);
  }

  @Test
  public void badInputsFailLoudly() {
    MotionCurve curve = new MotionCurve();
    SpectrumTimeline t = bassTimeline(1, 2, 4);
    assertThrows(IOException.class,
        () -> SpectrumMotionCurves.fillCurve(null, t, 10, SpectrumMotionCurves.Band.BASS, 0, 1, 0));
    assertThrows(IOException.class,
        () -> SpectrumMotionCurves.fillCurve(curve, null, 10, SpectrumMotionCurves.Band.BASS, 0, 1, 0));
    assertThrows(IOException.class,
        () -> SpectrumMotionCurves.fillCurve(curve, new SpectrumTimeline(RATE, HOP, 256), 10,
            SpectrumMotionCurves.Band.BASS, 0, 1, 0));
    assertThrows(IOException.class,
        () -> SpectrumMotionCurves.fillCurve(curve, t, 10, null, 0, 1, 0));
    assertThrows(IOException.class,
        () -> SpectrumMotionCurves.fillCurve(curve, t, 0, SpectrumMotionCurves.Band.BASS, 0, 1, 0));
    assertThrows(IOException.class,
        () -> SpectrumMotionCurves.fillCurve(curve, new SpectrumTimeline(RATE, 0, 256) {
          {
            frames.add(new float[100]);
          }
        }, 10, SpectrumMotionCurves.Band.BASS, 0, 1, 0));
    assertThrows(IOException.class,
        () -> SpectrumMotionCurves.fillCurve(curve, new SpectrumTimeline(0, HOP, 256) {
          {
            frames.add(new float[100]);
          }
        }, 10, SpectrumMotionCurves.Band.BASS, 0, 1, 0));
  }
}
