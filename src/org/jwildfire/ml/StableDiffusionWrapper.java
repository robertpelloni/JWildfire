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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Text-to-image wrapper over the Phase 3 RPC scaffolding (Stable Diffusion /
 * Flux family), with the TODO's "Real-time Latent Space Audio Reactivity":
 * FFT spectrum arrays perturb generation parameters via
 * {@link AudioReactiveParams} before each call.
 *
 * <p>Note (truth pass): the TODO says "extend StableDiffusionWrapper" but the
 * class was verified absent from the codebase — this file creates it AND the
 * audio-reactive extension together.</p>
 */
public final class StableDiffusionWrapper {

  /** Model ids understood by the Python service. */
  public static final String MODEL_SDXL = "sdxl";
  public static final String MODEL_FLUX = "flux";

  private final MlBridge bridge;
  private final String modelId;

  public StableDiffusionWrapper(MlBridge bridge, String modelId) {
    this.bridge = Objects.requireNonNull(bridge, "bridge == null");
    if (modelId == null || modelId.isBlank()) {
      throw new IllegalArgumentException("modelId required");
    }
    this.modelId = modelId;
  }

  public String modelId() {
    return modelId;
  }

  /**
   * Generate an image (returned as an image tensor, e.g. [C,H,W]).
   *
   * @param prompt         positive prompt (non-blank)
   * @param negativePrompt negative prompt or null/blank
   * @param seed           RNG seed, &gt;= 0
   * @param steps          refinement steps in [1, 150]
   * @param cfg            guidance scale in [0, 40]
   */
  public MlTensor generate(String prompt, String negativePrompt, long seed, int steps, double cfg)
      throws MlException {
    validate(prompt, seed, steps, cfg);
    Map<String, Object> params = baseParams(prompt, negativePrompt, seed, steps, cfg);
    return bridge.infer(modelId, emptyInput(), params);
  }

  /**
   * Audio-reactive generation: the FFT spectrum perturbs cfg (bass), steps
   * (treble) and seed (mid) deterministically before the call — real-time
   * latent space audio reactivity on the parameter side.
   */
  public MlTensor generateReactive(String prompt, String negativePrompt, long seed, int steps, double cfg,
      float[] spectrum) throws MlException {
    AudioReactiveParams reactive = AudioReactiveParams.fromSpectrum(spectrum);
    validate(prompt, seed, steps, cfg);
    double reactiveCfg = Math.max(1.0, cfg + reactive.cfgDelta());
    int reactiveSteps = (int) Math.min(150, Math.max(1, steps + reactive.stepsDelta()));
    long reactiveSeed = seed + reactive.seedJitter();
    Map<String, Object> params = baseParams(prompt, negativePrompt, reactiveSeed, reactiveSteps, reactiveCfg);
    params.put("audio_bass", reactive.bassEnergy());
    params.put("audio_mid", reactive.midEnergy());
    params.put("audio_treble", reactive.trebleEnergy());
    return bridge.infer(modelId, emptyInput(), params);
  }

  private static Map<String, Object> baseParams(String prompt, String negativePrompt, long seed,
      int steps, double cfg) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("text", prompt);
    if (negativePrompt != null && !negativePrompt.isBlank()) {
      params.put("negative", negativePrompt);
    }
    params.put("seed", (double) seed);
    params.put("steps", (double) steps);
    params.put("cfg", cfg);
    return params;
  }

  private static MlTensor emptyInput() {
    return new MlTensor(new float[0], new long[] { 0 });
  }

  private static void validate(String prompt, long seed, int steps, double cfg) {
    if (prompt == null || prompt.isBlank()) {
      throw new IllegalArgumentException("prompt required");
    }
    if (seed < 0) {
      throw new IllegalArgumentException("seed must be >= 0: " + seed);
    }
    if (steps < 1 || steps > 150) {
      throw new IllegalArgumentException("steps out of [1,150]: " + steps);
    }
    if (!(cfg >= 0.0 && cfg <= 40.0)) {
      throw new IllegalArgumentException("cfg out of [0,40]: " + cfg);
    }
  }
}
