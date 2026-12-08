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

import java.util.Map;
import java.util.Objects;

/**
 * Wrapper over local speech-generation models (F5-TTS, Zonos) reached through
 * the Phase 3 RPC scaffolding — TODO: "Implement SpeechGenerationWrapper.java
 * using PythonEnvironmentManager and PythonRPCBridge to interface with
 * F5-TTS/Zonos."
 *
 * <p>The text prompt and speed travel as {@code params} on the fixed RPC
 * schema; the (empty) input tensor keeps the tensor channel uniform. The
 * Python side returns the synthesized audio as a mono waveform tensor
 * {@code [samples]}.</p>
 */
public final class SpeechGenerationWrapper {

  /** Model ids understood by the Python service. */
  public static final String MODEL_F5_TTS = "f5-tts";
  public static final String MODEL_ZONOS = "zonos";

  private final MlBridge bridge;
  private final String modelId;

  public SpeechGenerationWrapper(MlBridge bridge, String modelId) {
    this.bridge = Objects.requireNonNull(bridge, "bridge == null");
    if (modelId == null || modelId.isBlank()) {
      throw new IllegalArgumentException("modelId required");
    }
    this.modelId = modelId;
  }

  public String modelId() {
    return modelId;
  }

  /** Synthesize speech at speed 1.0. */
  public MlTensor speak(String text) throws MlException {
    return speak(text, 1.0);
  }

  /**
   * Synthesize speech from text.
   *
   * @param text  the prompt to speak (non-blank)
   * @param speed playback rate in (0, 4]
   * @return mono audio waveform tensor, shape [samples]
   */
  public MlTensor speak(String text, double speed) throws MlException {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("text required");
    }
    if (!(speed > 0.0 && speed <= 4.0)) {
      throw new IllegalArgumentException("speed out of (0,4]: " + speed);
    }
    MlTensor empty = new MlTensor(new float[0], new long[] { 0 });
    return bridge.infer(modelId, empty, Map.of("text", text, "speed", speed));
  }
}
