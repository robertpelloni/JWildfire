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

package org.jwildfire.ffm;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Java 21 FFM (java.lang.foreign, preview API — the build already runs with
 * --enable-preview) binding to the headless native endpoints in
 * {@code native/jw_md_bridge.cpp}: the TODO's "Create MilkDropBinding.java via
 * Java 21 FFM".
 *
 * <p>The C ABI is stable and minimal ({@code jw_md_*} symbols, see the .cpp
 * header): version / init / frame / step / render / shutdown. The current
 * native side is a stub (deterministic audio-reactive pattern); a real
 * MilkDrop engine can be swapped behind the same symbols later.</p>
 *
 * <p>Construction validates the library eagerly and fails with
 * {@link NativeBridgeException} when the native library is absent or its ABI
 * is incomplete — callers can fall back to the Java visualizers. Instances own
 * a confined arena; close() releases it.</p>
 */
public final class MilkDropBinding implements AutoCloseable {

  private static final ValueLayout.OfFloat F = ValueLayout.JAVA_FLOAT;
  private static final ValueLayout.OfByte B = ValueLayout.JAVA_BYTE;

  private final Arena arena;
  private final MethodHandle versionHandle;
  private final MethodHandle initHandle;
  private final MethodHandle frameHandle;
  private final MethodHandle stepHandle;
  private final MethodHandle renderHandle;
  private final MethodHandle shutdownHandle;
  private int width;
  private int height;
  private boolean open;

  /**
   * Load and bind the native library.
   *
   * @param libPath path to jw_md_bridge (.dll/.so/.dylib)
   * @throws NativeBridgeException when the library is missing or incomplete
   */
  public MilkDropBinding(Path libPath) throws NativeBridgeException {
    Objects.requireNonNull(libPath, "libPath == null");
    if (!Files.isRegularFile(libPath)) {
      throw new NativeBridgeException("native bridge library not built: " + libPath);
    }
    this.arena = Arena.ofConfined();
    SymbolLookup lookup;
    try {
      lookup = SymbolLookup.libraryLookup(libPath.toAbsolutePath(), arena);
    }
    catch (IllegalArgumentException | IllegalStateException e) {
      arena.close();
      throw new NativeBridgeException("cannot load native bridge library: " + e.getMessage(), e);
    }
    try {
      Linker linker = Linker.nativeLinker();
      this.versionHandle = downcall(linker, lookup, "jw_md_version",
          FunctionDescriptor.of(ValueLayout.ADDRESS));
      this.initHandle = downcall(linker, lookup, "jw_md_init",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
      this.frameHandle = downcall(linker, lookup, "jw_md_frame",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
      this.stepHandle = downcall(linker, lookup, "jw_md_step",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_DOUBLE));
      this.renderHandle = downcall(linker, lookup, "jw_md_render",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
      this.shutdownHandle = downcall(linker, lookup, "jw_md_shutdown",
          FunctionDescriptor.ofVoid());
    }
    catch (NativeBridgeException e) {
      arena.close();
      throw e;
    }
    this.open = true;
  }

  private static MethodHandle downcall(Linker linker, SymbolLookup lookup, String name,
      FunctionDescriptor descriptor) throws NativeBridgeException {
    MemorySegment symbol = lookup.find(name)
        .orElseThrow(() -> new NativeBridgeException("native symbol missing: " + name));
    return linker.downcallHandle(symbol, descriptor);
  }

  /** Native library version string (diagnostics). */
  public String version() throws NativeBridgeException {
    try {
      MemorySegment cstr = (MemorySegment) versionHandle.invoke();
      // A downcall ADDRESS return is a zero-length segment; size the native
      // pointer before reading the C string (version strings are short).
      return cstr.reinterpret(256).getUtf8String(0);
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_md_version failed: " + t, t);
    }
  }

  /** Initialize the engine framebuffer; returns the native status (0 = ok). */
  public int init(int width, int height) throws NativeBridgeException {
    try {
      int rc = (int) initHandle.invoke(width, height);
      if (rc == 0) {
        this.width = width;
        this.height = height;
      }
      return rc;
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_md_init failed: " + t, t);
    }
  }

  /** Feed one audio snapshot (either array may be empty). */
  public int frame(float[] pcm, float[] spectrum) throws NativeBridgeException {
    Objects.requireNonNull(pcm, "pcm == null");
    Objects.requireNonNull(spectrum, "spectrum == null");
    MemorySegment pcmSeg = arena.allocate(MemoryLayout.sequenceLayout(Math.max(pcm.length, 1), F));
    MemorySegment specSeg = arena.allocate(MemoryLayout.sequenceLayout(Math.max(spectrum.length, 1), F));
    for (int i = 0; i < pcm.length; i++) {
      pcmSeg.setAtIndex(F, i, pcm[i]);
    }
    for (int i = 0; i < spectrum.length; i++) {
      specSeg.setAtIndex(F, i, spectrum[i]);
    }
    try {
      return (int) frameHandle.invoke(pcmSeg, pcm.length, specSeg, spectrum.length);
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_md_frame failed: " + t, t);
    }
  }

  /** Advance the engine by dt seconds; returns the native status (0 = ok). */
  public int step(double dt) throws NativeBridgeException {
    try {
      return (int) stepHandle.invoke(dt);
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_md_step failed: " + t, t);
    }
  }

  /**
   * Render the current frame.
   *
   * @return RGBA bytes, length width*height*4 as set in {@link #init}
   */
  public byte[] render() throws NativeBridgeException {
    if (width <= 0 || height <= 0) {
      throw new IllegalStateException("init() not called or failed");
    }
    MemorySegment out = arena.allocate(MemoryLayout.sequenceLayout((long) width * height * 4, B));
    int written;
    try {
      written = (int) renderHandle.invoke(out);
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_md_render failed: " + t, t);
    }
    if (written != width * height * 4) {
      throw new NativeBridgeException("jw_md_render wrote " + written + " bytes, expected " + (width * height * 4));
    }
    byte[] rgba = new byte[written];
    for (int i = 0; i < rgba.length; i++) {
      rgba[i] = out.get(B, i);
    }
    return rgba;
  }

  /** Release the native framebuffer. Safe to call repeatedly. */
  public void shutdown() throws NativeBridgeException {
    try {
      shutdownHandle.invoke();
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_md_shutdown failed: " + t, t);
    }
    width = 0;
    height = 0;
  }

  @Override
  public void close() {
    if (open) {
      open = false;
      try {
        shutdown();
      }
      catch (NativeBridgeException ignored) {
        // closing anyway
      }
      arena.close();
    }
  }
}
