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

package org.jwildfire.visualizer.geiss;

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

import org.jwildfire.ffm.NativeBridgeException;

/**
 * Java 21 FFM binding to the headless Geiss endpoints in
 * {@code native/jw_geiss_bridge.cpp} — the TODO's "Create GeissBinding.java
 * in JWildfire/src/org/jwildfire/visualizer/geiss/" plus its
 * {@code extern "C"} initialization / frame-capture surface.
 *
 * <p>{@code geiss/main.cpp} is a full Win32 screensaver (~9.5k lines, window
 * message driven), not a library; the current native side is a stub with a
 * stable {@code jw_geiss_*} C ABI (version / init / step / capture /
 * shutdown) so the Java side works end-to-end today and a real Geiss render
 * core can be swapped behind the same symbols later.</p>
 *
 * <p>Construction validates the library eagerly and fails with
 * {@link NativeBridgeException} when it is absent or its ABI is incomplete —
 * callers can fall back to the Java visualizers.</p>
 */
public final class GeissBinding implements AutoCloseable {

  private static final ValueLayout.OfFloat F = ValueLayout.JAVA_FLOAT;
  private static final ValueLayout.OfByte B = ValueLayout.JAVA_BYTE;
  private static final long VERSION_MAX = 256;

  private final Arena arena;
  private final MethodHandle versionHandle;
  private final MethodHandle initHandle;
  private final MethodHandle stepHandle;
  private final MethodHandle captureHandle;
  private final MethodHandle shutdownHandle;
  private int width;
  private int height;
  private boolean open;

  /**
   * Load and bind the native library.
   *
   * @param libPath path to jw_geiss_bridge (.dll/.so/.dylib)
   * @throws NativeBridgeException when the library is missing or incomplete
   */
  public GeissBinding(Path libPath) throws NativeBridgeException {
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
      this.versionHandle = downcall(linker, lookup, "jw_geiss_version",
          FunctionDescriptor.of(ValueLayout.ADDRESS));
      this.initHandle = downcall(linker, lookup, "jw_geiss_init",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
              ValueLayout.JAVA_DOUBLE));
      this.stepHandle = downcall(linker, lookup, "jw_geiss_step",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_DOUBLE,
              ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
      this.captureHandle = downcall(linker, lookup, "jw_geiss_capture",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
      this.shutdownHandle = downcall(linker, lookup, "jw_geiss_shutdown",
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
      // pointer before reading the C string.
      return cstr.reinterpret(VERSION_MAX).getUtf8String(0);
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_geiss_version failed: " + t, t);
    }
  }

  /**
   * Initialize the engine. Returns the native status (0 = ok; -2 = quality
   * out of (0, 4]).
   */
  public int init(int width, int height, double quality) throws NativeBridgeException {
    try {
      int rc = (int) initHandle.invoke(width, height, quality);
      if (rc == 0) {
        this.width = width;
        this.height = height;
      }
      return rc;
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_geiss_init failed: " + t, t);
    }
  }

  /** Advance the engine by dt seconds, feeding one audio snapshot (may be empty). */
  public int step(double dt, float[] audio) throws NativeBridgeException {
    Objects.requireNonNull(audio, "audio == null");
    MemorySegment audioSeg = arena.allocate(MemoryLayout.sequenceLayout(Math.max(audio.length, 1), F));
    for (int i = 0; i < audio.length; i++) {
      audioSeg.setAtIndex(F, i, audio[i]);
    }
    try {
      return (int) stepHandle.invoke(dt, audioSeg, audio.length);
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_geiss_step failed: " + t, t);
    }
  }

  /**
   * Capture the current frame.
   *
   * @return RGBA bytes, length width*height*4 as set in {@link #init}
   */
  public byte[] capture() throws NativeBridgeException {
    if (width <= 0 || height <= 0) {
      throw new IllegalStateException("init() not called or failed");
    }
    MemorySegment out = arena.allocate(MemoryLayout.sequenceLayout((long) width * height * 4, B));
    int written;
    try {
      written = (int) captureHandle.invoke(out);
    }
    catch (Throwable t) {
      throw new NativeBridgeException("jw_geiss_capture failed: " + t, t);
    }
    if (written != width * height * 4) {
      throw new NativeBridgeException("jw_geiss_capture wrote " + written + " bytes, expected " + (width * height * 4));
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
      throw new NativeBridgeException("jw_geiss_shutdown failed: " + t, t);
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
