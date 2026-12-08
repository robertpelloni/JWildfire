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
  02110-1301 USA.
*/

package org.jwildfire.ml;

/**
 * Deterministic mapping from an FFT spectrum (as produced by
 * {@code AudioSpectrumService.computeSpectrum} / {@code AudioCapture}) to
 * generation-parameter perturbations — the "Real-time Latent Space Audio
 * Reactivity" input side.
 *
 * <p>Design rules: the mapping is a pure function of the spectrum (no time
 * state, no randomness), saturating instead of scale-dependent
 * ({@code e = band/(band+1)}), so it behaves the same for quiet and loud
 * input and is exactly reproducible in tests.</p>
 */
public record AudioReactiveParams(double bassEnergy, double midEnergy, double trebleEnergy,
    double cfgDelta, int stepsDelta, long seedJitter) {

  /** Bass pushes guidance strength (cfg), treble buys refinement (steps),
   *  mid jitters the seed so the latent walk visibly reacts. */
  public static AudioReactiveParams fromSpectrum(float[] spectrum) {
    if (spectrum == null) {
      throw new IllegalArgumentException("spectrum == null");
    }
    int n = spectrum.length;
    double bass = bandEnergy(spectrum, 0, n / 3);
    double mid = bandEnergy(spectrum, n / 3, 2 * n / 3);
    double treble = bandEnergy(spectrum, 2 * n / 3, n);
    double cfgDelta = 3.0 * bass;
    int stepsDelta = (int) Math.round(10.0 * treble);
    long seedJitter = (long) (mid * 10000.0);
    return new AudioReactiveParams(bass, mid, treble, cfgDelta, stepsDelta, seedJitter);
  }

  private static double bandEnergy(float[] spectrum, int from, int to) {
    if (to <= from) {
      return 0.0;
    }
    double sum = 0.0;
    for (int i = from; i < to; i++) {
      sum += Math.abs(spectrum[i]);
    }
    double mean = sum / (to - from);
    return mean / (mean + 1.0); // saturating normalize into [0,1)
  }
}
