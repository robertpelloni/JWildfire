/*
  JWildfire - an image and animation processor written in Java 
  Copyright (C) 1995-2011 Andreas Maschke

  This is free software; you can redistribute it and/or modify it under the terms of the GNU Lesser 
  General Public License as published by the Free Software Foundation; either version 2.1 of the 
  License, or (at your option) any later version.
 
  This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without 
  even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU 
  Lesser General Public License for more details.

  You should have received a copy of the GNU Lesser General Public License along with this software; 
  if not, write to the Free Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
  02110-1301 USA, or see the FSF site: http://www.fsf.org.
*/
package org.jwildfire.create.tina.audio;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import org.jtransforms.fft.FloatFFT_1D;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.Obuffer;
import javazoom.jl.decoder.SampleBuffer;

/**
 * Standalone spectrum service — the FFT processing extracted out of
 * {@code org.jwildfire.visualizer.AudioCapture} so the same math serves BOTH
 * live microphone input and recorded audio files (.wav via javax.sound, .mp3
 * via headless JLayer decode). That is the piece the Easy Movie Maker
 * audio-reactivity needs: spectrum frames over a whole file, with timing, not
 * just the live capture loop.
 *
 * Why a service and not a static utility: the FFT plan ({@link FloatFFT_1D})
 * is sized per instance and reused across calls, so the live 44 fps path and a
 * bulk file sweep both avoid re-planning. Everything else is stateless.
 *
 * Scope note: this intentionally does NOT touch {@link RecordedFFT} (the
 * dance pipeline's moving-averaged 64-bin recorder) — different output shape,
 * different consumers. The two now share only the dependency on jtransforms.
 *
 * The magnitude pipeline is byte-identical to the original AudioCapture code:
 * realForward on a 16-bit window, then sqrt(re^2+im^2) per bin with DC as
 * |x[0]|. Scaling stays a caller concern (sensitivity/gain semantics of the
 * live path are preserved by AudioCapture itself).
 */
public class AudioSpectrumService {

  /** Spectrum frames over a PCM stream, with enough timing info for keyframes. */
  public static class SpectrumTimeline {
    public final List<float[]> frames = new ArrayList<>();
    public final int sampleRate;
    public final int hopSize;
    public final int fftSize;

    public SpectrumTimeline(int sampleRate, int hopSize, int fftSize) {
      this.sampleRate = sampleRate;
      this.hopSize = hopSize;
      this.fftSize = fftSize;
    }

    /** Start time of frame i in milliseconds — the Easy Movie Maker keyframe clock. */
    public double frameTimeMs(int i) {
      return 1000.0 * i * hopSize / sampleRate;
    }

    public double durationMs() {
      return frames.isEmpty() ? 0 : frameTimeMs(frames.size() - 1) + 1000.0 * fftSize / sampleRate;
    }
  }

  private final int fftSize;
  private final FloatFFT_1D fft;

  public AudioSpectrumService() {
    this(1024);
  }

  public AudioSpectrumService(int fftSize) {
    if (fftSize < 4 || (fftSize & (fftSize - 1)) != 0) {
      throw new IllegalArgumentException("fftSize must be a power of two >= 4");
    }
    this.fftSize = fftSize;
    this.fft = new FloatFFT_1D(fftSize);
  }

  public int getFftSize() {
    return fftSize;
  }

  /**
   * Magnitude spectrum of one PCM window (fftSize samples). Extracted verbatim
   * from AudioCapture's capture loop, minus the sensitivity multiplication —
   * scaling belongs to the caller (see the scaled overload).
   */
  public float[] computeSpectrum(float[] pcm) {
    return computeSpectrum(pcm, 1.0f);
  }

  public float[] computeSpectrum(float[] pcm, float scale) {
    float[] out = new float[fftSize / 2];
    computeSpectrum(pcm, scale, out);
    return out;
  }

  /** Allocation-free variant for the live capture loop (stable buffer identity). */
  public void computeSpectrum(float[] pcm, float scale, float[] out) {
    if (pcm.length < fftSize) {
      throw new IllegalArgumentException("pcm window too small: " + pcm.length + " < " + fftSize);
    }
    if (out.length < fftSize / 2) {
      throw new IllegalArgumentException("out too small: " + out.length + " < " + (fftSize / 2));
    }
    float[] fftData = new float[fftSize];
    System.arraycopy(pcm, 0, fftData, 0, fftSize);
    fft.realForward(fftData);
    out[0] = Math.abs(fftData[0]) * scale;
    for (int k = 1; k < fftSize / 2; k++) {
      float re = fftData[2 * k];
      float im = fftData[2 * k + 1];
      out[k] = (float) Math.sqrt(re * re + im * im) * scale;
    }
  }

  /**
   * 16-bit PCM bytes -> floats in [-1,1]. Extracted from AudioCapture's
   * capture loop; bigEndian=true reproduces the microphone path exactly
   * (AudioFormat there is signed, big-endian), bigEndian=false covers the
   * little-endian convention of .wav files.
   */
  public static void bytesToPcm(byte[] buffer, int byteCount, boolean bigEndian, float scale, float[] out) {
    int n = Math.min(byteCount / 2, out.length);
    for (int i = 0, j = 0; j < n; i += 2, j++) {
      int sample = bigEndian
          ? ((buffer[i] << 8) | (buffer[i + 1] & 0xFF))
          : (((buffer[i + 1] << 8) | (buffer[i] & 0xFF)));
      out[j] = (sample / 32768.0f) * scale;
    }
  }

  public static float[] bytesToPcm(byte[] buffer, int byteCount, boolean bigEndian, float scale) {
    float[] out = new float[byteCount / 2];
    bytesToPcm(buffer, byteCount, bigEndian, scale, out);
    return out;
  }

  /** Mix interleaved multi-channel samples down to mono by per-frame averaging. */
  public static float[] toMono(float[] interleaved, int channels) {
    if (channels <= 1) {
      return interleaved;
    }
    int frames = interleaved.length / channels;
    float[] mono = new float[frames];
    for (int f = 0; f < frames; f++) {
      float sum = 0;
      for (int c = 0; c < channels; c++) {
        sum += interleaved[f * channels + c];
      }
      mono[f] = sum / channels;
    }
    return mono;
  }

  /** Sliding-window spectra at hopSize offsets. Full windows only — a trailing partial window is dropped. */
  public SpectrumTimeline analyzePcm(float[] pcm, int sampleRate, int hopSize) {
    SpectrumTimeline timeline = new SpectrumTimeline(sampleRate, hopSize, fftSize);
    for (int off = 0; off + fftSize <= pcm.length; off += hopSize) {
      float[] window = new float[fftSize];
      System.arraycopy(pcm, off, window, 0, fftSize);
      timeline.frames.add(computeSpectrum(window));
    }
    return timeline;
  }

  /** Whole-file analysis of a .wav/.aiff (any format javax.sound can decode). */
  public SpectrumTimeline analyzeWav(File file) throws IOException {
    return analyzeWav(file, fftSize / 2);
  }

  public SpectrumTimeline analyzeWav(File file, int hopSize) throws IOException {
    try (AudioInputStream in = AudioSystem.getAudioInputStream(file)) {
      AudioFormat src = in.getFormat();
      // Normalize to 16-bit signed PCM at the source rate/channel count; the
      // stdlib conversion providers handle 8-bit/24-bit/float sources.
      AudioFormat target = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
          src.getSampleRate(), 16, src.getChannels(), src.getChannels() * 2,
          src.getSampleRate(), false);
      byte[] raw;
      try (AudioInputStream pcmIn = AudioSystem.getAudioInputStream(target, in)) {
        raw = pcmIn.readAllBytes();
      }
      float[] interleaved = bytesToPcm(raw, raw.length, target.isBigEndian(), 1.0f);
      float[] mono = toMono(interleaved, target.getChannels());
      return analyzePcm(mono, (int) target.getSampleRate(), hopSize);
    }
    catch (Exception ex) {
      if (ex instanceof IOException) {
        throw (IOException) ex;
      }
      throw new IOException("Could not decode audio file " + file, ex);
    }
  }

  /**
   * Whole-file analysis of an .mp3 via headless JLayer decode. Deliberately NOT
   * the {@code JWFAudioDevice} pipeline: that one opens a real speaker line on
   * first write, which is unacceptable on a render machine. This walks the
   * bitstream directly and collects {@link SampleBuffer} PCM instead.
   */
  public SpectrumTimeline analyzeMp3(File file, int hopSize) throws IOException {
    List<float[]> chunks = new ArrayList<>();
    int sampleRate = 0;
    int channels = 1;
    Decoder decoder = new Decoder();
    try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
      Bitstream bitstream = new Bitstream(in);
      try {
        Header header;
        while ((header = bitstream.readFrame()) != null) {
          Obuffer out = decoder.decodeFrame(header, bitstream);
          if (out instanceof SampleBuffer) {
            SampleBuffer sb = (SampleBuffer) out;
            if (sampleRate == 0) {
              sampleRate = sb.getSampleFrequency();
              channels = Math.max(1, sb.getChannelCount());
            }
            short[] buf = sb.getBuffer();
            int len = sb.getBufferLength();
            float[] chunk = new float[len];
            for (int i = 0; i < len; i++) {
              chunk[i] = buf[i] / 32768.0f;
            }
            chunks.add(chunk);
          }
          bitstream.closeFrame();
        }
      }
      finally {
        bitstream.close();
      }
    }
    catch (IOException ex) {
      throw ex;
    }
    catch (Exception ex) {
      throw new IOException("Could not decode mp3 file " + file, ex);
    }
    if (sampleRate == 0) {
      throw new IOException("No decodable audio frames in " + file);
    }
    int total = 0;
    for (float[] chunk : chunks) {
      total += chunk.length;
    }
    float[] interleaved = new float[total];
    int pos = 0;
    for (float[] chunk : chunks) {
      System.arraycopy(chunk, 0, interleaved, pos, chunk.length);
      pos += chunk.length;
    }
    float[] mono = toMono(interleaved, channels);
    return analyzePcm(mono, sampleRate, hopSize);
  }

  public SpectrumTimeline analyzeMp3(File file) throws IOException {
    return analyzeMp3(file, fftSize / 2);
  }

  /** Convenience for tests/tools: the timeline peak bin of frame 0. */
  public static int peakBin(float[] spectrum) {
    int best = 0;
    for (int k = 1; k < spectrum.length; k++) {
      if (spectrum[k] > spectrum[best]) {
        best = k;
      }
    }
    return best;
  }

  // Kept for symmetry with the old AudioCapture code path: WAV bytes can be
  // round-tripped through AudioSystem for fixtures (used by the test suite).
  public static void writeWav(float[] mono, int sampleRate, File file) throws IOException {
    byte[] raw = new byte[mono.length * 2];
    for (int i = 0; i < mono.length; i++) {
      int s = (int) (mono[i] * 32767.0f);
      raw[2 * i] = (byte) (s & 0xFF);
      raw[2 * i + 1] = (byte) ((s >> 8) & 0xFF);
    }
    AudioFormat fmt = new AudioFormat(sampleRate, 16, 1, true, false);
    try (AudioInputStream ais = new AudioInputStream(
        new ByteArrayInputStream(raw), fmt, mono.length)) {
      AudioSystem.write(ais, AudioFileFormat.Type.WAVE, file);
    }
  }
}
