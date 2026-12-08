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
 * Abstraction over a local ML inference backend. Phase 3 TODO: "use a local
 * Python inference RPC bridge (HTTP/JSON) for heavy ML" — the first
 * implementation is {@link PythonRpcMlBridge}; an ONNX Runtime implementation
 * can slot in behind this same interface later.
 */
public interface MlBridge extends AutoCloseable {

  /** Cheap health check: is the backend up and answering? */
  boolean isAvailable();

  /**
   * Run inference for a named model.
   *
   * @param modelId model registered on the backend (e.g. "rembg", "rife")
   * @param input   validated input tensor
   * @return the model output as a validated tensor
   */
  MlTensor infer(String modelId, MlTensor input) throws MlException;

  @Override
  void close();
}
