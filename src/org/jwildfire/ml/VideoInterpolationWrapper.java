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
 * Wrapper over local video interpolation models (FILM, RIFE) reached through
 * the Phase 3 RPC scaffolding — TODO: "Integrate local video interpolation
 * tools (FILM, RIFE) ... using the PythonEnvironmentManager and
 * PythonRPCBridge scaffolding to support Easy Movie Maker."
 *
 * <p>Frames are plain {@link MlTensor}s (e.g. CHW float images). Two frames
 * plus an interpolation position are packed into ONE wire tensor
 * {@code [2, ...]} with a {@code params:{alpha}} scalar, so the fixed RPC
 * schema stays intact. The Python side returns the interpolated frame.</p>
 *
 * <p>File-level hookup into Easy Movie Maker (frame extraction, encoding)
 * is a separate task; this class is the model-call layer.</p>
 */
public final class VideoInterpolationWrapper {

  /** Model ids understood by the Python service. */
  public static final String MODEL_FILM = "film";
  public static final String MODEL_RIFE = "rife";

  private final MlBridge bridge;
  private final String modelId;

  public VideoInterpolationWrapper(MlBridge bridge, String modelId) {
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
   * Interpolate between two frames at position {@code alpha} (0 = frameA,
   * 1 = frameB).
   *
   * @param frameA first frame tensor
   * @param frameB second frame tensor, same shape as {@code frameA}
   * @param alpha  interpolation position in [0, 1]
   * @return the interpolated frame (shape of the inputs)
   */
  public MlTensor interpolate(MlTensor frameA, MlTensor frameB, double alpha) throws MlException {
    Objects.requireNonNull(frameA, "frameA == null");
    Objects.requireNonNull(frameB, "frameB == null");
    if (!java.util.Arrays.equals(frameA.shape(), frameB.shape())) {
      throw new IllegalArgumentException("frame shapes differ: "
          + java.util.Arrays.toString(frameA.shape()) + " vs " + java.util.Arrays.toString(frameB.shape()));
    }
    if (!(alpha >= 0.0 && alpha <= 1.0)) {
      throw new IllegalArgumentException("alpha out of [0,1]: " + alpha);
    }
    MlTensor packed = packFrames(frameA, frameB);
    return bridge.infer(modelId, packed, Map.of("alpha", alpha));
  }

  /** Wire layout: data = [frameA..., frameB...], shape = [2] + frameShape. */
  static MlTensor packFrames(MlTensor frameA, MlTensor frameB) {
    long[] frameShape = frameA.shape();
    long[] packedShape = new long[frameShape.length + 1];
    packedShape[0] = 2;
    System.arraycopy(frameShape, 0, packedShape, 1, frameShape.length);
    float[] packedData = new float[frameA.size() * 2];
    System.arraycopy(frameA.data(), 0, packedData, 0, frameA.size());
    System.arraycopy(frameB.data(), 0, packedData, frameA.size(), frameB.size());
    return new MlTensor(packedData, packedShape);
  }
}
