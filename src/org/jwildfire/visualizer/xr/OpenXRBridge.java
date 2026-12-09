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

package org.jwildfire.visualizer.xr;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import org.jwildfire.ffm.NativeBridgeException;
import org.lwjgl.openxr.XrApplicationInfo;
import org.lwjgl.openxr.XrInstance;
import org.lwjgl.openxr.XrInstanceCreateInfo;
import org.lwjgl.openxr.XrSystemGetInfo;
import org.lwjgl.openxr.XrSystemProperties;
import org.lwjgl.openxr.XrViewConfigurationView;
import org.lwjgl.openxr.XR10;
import org.lwjgl.system.MemoryStack;

/**
 * OpenXR bridge prototype — the TODO's "render 3D elements (Mandelbulbs, 3D
 * CA) natively in VR/XR headsets via LWJGL". Prototype scope: XR instance and
 * system lifecycle (loader probe, instance creation, system + view
 * configuration query) with graceful degradation when no OpenXR
 * loader/runtime is present — the desktop must keep working without a
 * headset, exactly like the FFM bridges.
 *
 * <p><b>Per-eye frame loop (landed in headless form):</b> the loop's
 * orchestration and geometry layers now live in {@link XrFrameLoop}
 * (wait/begin/locate/acquire/render/release/end/submit over seams that map
 * 1:1 to the runtime calls), {@link XrStereoMath} (FOV-angle projections,
 * IPD eye placement) and {@link StereoSbsRenderer} (engine frames &rarr;
 * side-by-side stereo). The remaining runtime-gated piece is the GL graphics
 * binding + swapchain image acquisition ({@code XR_KHR_opengl_enable},
 * {@code xrAcquireSwapchainImage}), which needs both a headset and a GL
 * context and plugs in behind {@code XrFrameLoop.FrameSession} unchanged.</p>
 */
public final class OpenXRBridge implements AutoCloseable {

  /** What the runtime reports about the headset. */
  public record SystemInfo(String runtimeName, long systemId, int viewCount,
      int recommendedWidth, int recommendedHeight) {
  }

  private final String appName;
  private XrInstance instance;
  private long systemId;
  private boolean closed;

  public OpenXRBridge(String appName) {
    if (appName == null || appName.isBlank()) {
      throw new IllegalArgumentException("appName required");
    }
    this.appName = appName;
  }

  /**
   * Probe for a usable OpenXR loader + runtime. Never throws: missing
   * natives (e.g. non-Linux natives on a dev box), a missing runtime, or a
   * loader failure all simply report false.
   */
  public boolean isRuntimeAvailable() {
    try (MemoryStack stack = MemoryStack.stackPush()) {
      XrInstanceCreateInfo info = XrInstanceCreateInfo.malloc(stack)
          .type(XR10.XR_TYPE_INSTANCE_CREATE_INFO)
          .applicationInfo(appInfo(stack))
          .createFlags(0);
      org.lwjgl.PointerBuffer out = stack.mallocPointer(1);
      int result = XR10.xrCreateInstance(info, out);
      if (result < 0 || out.get(0) == 0) {
        return false;
      }
      XR10.xrDestroyInstance(new XrInstance(out.get(0), info));
      return true;
    }
    catch (Throwable t) {
      // No loader, no runtime, or unsupported platform: degrade gracefully.
      return false;
    }
  }

  /**
   * Create the instance and query the system. Strict counterpart of
   * {@link #isRuntimeAvailable()}.
   *
   * @throws NativeBridgeException when no OpenXR runtime is usable
   */
  public SystemInfo init() throws NativeBridgeException {
    if (instance != null) {
      throw new IllegalStateException("already initialized");
    }
    try (MemoryStack stack = MemoryStack.stackPush()) {
      XrInstanceCreateInfo createInfo = XrInstanceCreateInfo.malloc(stack)
          .type(XR10.XR_TYPE_INSTANCE_CREATE_INFO)
          .applicationInfo(appInfo(stack))
          .createFlags(0);
      org.lwjgl.PointerBuffer out = stack.mallocPointer(1);
      int result = XR10.xrCreateInstance(createInfo, out);
      if (result < 0 || out.get(0) == 0) {
        throw new NativeBridgeException("OpenXR runtime unavailable (xrCreateInstance=" + result + ")");
      }
      instance = new XrInstance(out.get(0), createInfo);

      XrSystemGetInfo getSystemInfo = XrSystemGetInfo.malloc(stack)
          .type(XR10.XR_TYPE_SYSTEM_GET_INFO)
          .formFactor(XR10.XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY);
      LongBuffer systemIdBuf = stack.mallocLong(1);
      result = XR10.xrGetSystem(instance, getSystemInfo, systemIdBuf);
      if (result < 0) {
        close();
        throw new NativeBridgeException("no XR system available (xrGetSystem=" + result + ")");
      }
      systemId = systemIdBuf.get(0);

      XrSystemProperties properties = XrSystemProperties.malloc(stack)
          .type(XR10.XR_TYPE_SYSTEM_PROPERTIES);
      result = XR10.xrGetSystemProperties(instance, systemId, properties);
      if (result < 0) {
        close();
        throw new NativeBridgeException("cannot query XR system (xrGetSystemProperties=" + result + ")");
      }
      String runtimeName = fixedCString(properties.systemName());

      IntBuffer countBuf = stack.mallocInt(1);
      result = XR10.xrEnumerateViewConfigurationViews(instance, systemId,
          XR10.XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, countBuf, null);
      if (result < 0 || countBuf.get(0) <= 0) {
        close();
        throw new NativeBridgeException("cannot enumerate views (xrEnumerateViewConfigurationViews=" + result + ")");
      }
      int viewCount = countBuf.get(0);
      XrViewConfigurationView.Buffer views = XrViewConfigurationView.malloc(viewCount, stack);
      for (int i = 0; i < viewCount; i++) {
        views.get(i).type(XR10.XR_TYPE_VIEW_CONFIGURATION_VIEW);
      }
      result = XR10.xrEnumerateViewConfigurationViews(instance, systemId,
          XR10.XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, countBuf, views);
      if (result < 0) {
        close();
        throw new NativeBridgeException("cannot read view configs (xrEnumerateViewConfigurationViews=" + result + ")");
      }
      return new SystemInfo(runtimeName, systemId, viewCount,
          views.get(0).recommendedImageRectWidth(), views.get(0).recommendedImageRectHeight());
    }
    catch (NativeBridgeException e) {
      throw e;
    }
    catch (Throwable t) {
      close();
      throw new NativeBridgeException("OpenXR init failed: " + t, t);
    }
  }

  private XrApplicationInfo appInfo(MemoryStack stack) {
    return XrApplicationInfo.malloc(stack)
        .applicationName(stack.UTF8(appName))
        .applicationVersion(1)
        .engineName(stack.UTF8("JWildfire"))
        .engineVersion(1)
        .apiVersion(XR10.XR_CURRENT_API_VERSION);
  }

  /** Fixed char[] struct field -> String, trimmed at the first NUL. */
  private static String fixedCString(ByteBuffer chars) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < chars.capacity(); i++) {
      byte b = chars.get(i);
      if (b == 0) {
        break;
      }
      sb.append((char) b);
    }
    return sb.toString();
  }

  /** Release the XR instance. Idempotent. */
  @Override
  public void close() {
    if (!closed && instance != null) {
      XR10.xrDestroyInstance(instance);
      instance = null;
    }
    closed = true;
  }
}
