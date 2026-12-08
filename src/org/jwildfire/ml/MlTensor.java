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

import java.util.Arrays;

/**
 * A dense float tensor (row-major data) plus its shape. Immutable; inputs are
 * validated so a tensor is always finite and shape-consistent — the wire
 * format to a Python inference service stays a flat float array plus dims.
 * Zero-size dims are allowed (empty tensors are legitimate for text-only
 * models); negative dims are not.
 */
public final class MlTensor {
  private final float[] data;
  private final long[] shape;

  public MlTensor(float[] data, long[] shape) {
    if (data == null) {
      throw new IllegalArgumentException("data == null");
    }
    if (shape == null) {
      throw new IllegalArgumentException("shape == null");
    }
    long numel = 1L;
    for (long dim : shape) {
      if (dim < 0) {
        throw new IllegalArgumentException("negative shape dim: " + dim);
      }
      numel *= dim;
    }
    if (numel != data.length) {
      throw new IllegalArgumentException("shape numel " + numel + " != data.length " + data.length);
    }
    for (float v : data) {
      if (!Float.isFinite(v)) {
        throw new IllegalArgumentException("non-finite tensor value");
      }
    }
    this.data = data.clone();
    this.shape = shape.clone();
  }

  /** Convenience 1-D tensor. */
  public static MlTensor vector(float... values) {
    return new MlTensor(values, new long[] { values.length });
  }

  public float[] data() {
    return data.clone();
  }

  public long[] shape() {
    return shape.clone();
  }

  public int size() {
    return data.length;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof MlTensor)) {
      return false;
    }
    MlTensor other = (MlTensor) o;
    return Arrays.equals(data, other.data) && Arrays.equals(shape, other.shape);
  }

  @Override
  public int hashCode() {
    return Arrays.hashCode(data) * 31 + Arrays.hashCode(shape);
  }

  @Override
  public String toString() {
    return "MlTensor{size=" + data.length + ", shape=" + Arrays.toString(shape) + "}";
  }
}
