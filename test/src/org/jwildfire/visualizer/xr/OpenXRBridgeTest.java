package org.jwildfire.visualizer.xr;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.jwildfire.ffm.NativeBridgeException;
import org.junit.jupiter.api.Test;

/**
 * OpenXRBridge — headless, hardware-free. The core contract: the desktop
 * must degrade gracefully without an OpenXR loader/runtime/headset. The
 * happy path runs only where a runtime is actually present.
 */
public class OpenXRBridgeTest {

  @Test
  public void testValidation() {
    assertThrows(IllegalArgumentException.class, () -> new OpenXRBridge(null));
    assertThrows(IllegalArgumentException.class, () -> new OpenXRBridge("  "));
  }

  @Test
  public void testProbeNeverThrows() {
    OpenXRBridge bridge = new OpenXRBridge("JWildfire Test");
    // Value depends on the machine (loader/runtime presence); both are legal.
    // What matters is that probing cannot take the desktop down.
    boolean available = bridge.isRuntimeAvailable();
    assertTrue(available || !available);
  }

  @Test
  public void testInitMatchesProbe() throws Exception {
    OpenXRBridge bridge = new OpenXRBridge("JWildfire Test");
    if (bridge.isRuntimeAvailable()) {
      OpenXRBridge.SystemInfo info = bridge.init();
      assertNotNull(info);
      assertNotNull(info.runtimeName());
      assertTrue(info.viewCount() > 0, "stereo view config has views");
      assertTrue(info.recommendedWidth() > 0 && info.recommendedHeight() > 0);
      bridge.close();
    }
    else {
      NativeBridgeException e = assertThrows(NativeBridgeException.class, bridge::init);
      assertTrue(e.getMessage().contains("OpenXR"), e.getMessage());
    }
  }

  @Test
  public void testHappyPathOnlyWithRuntime() throws Exception {
    OpenXRBridge bridge = new OpenXRBridge("JWildfire Test");
    assumeTrue(bridge.isRuntimeAvailable(), "no OpenXR runtime on this machine");
    try (OpenXRBridge live = new OpenXRBridge("JWildfire Test")) {
      OpenXRBridge.SystemInfo info = live.init();
      assertTrue(info.viewCount() >= 2, "HMD stereo: " + info.viewCount());
    }
  }

  @Test
  public void testCloseIsIdempotentWithoutInit() {
    OpenXRBridge bridge = new OpenXRBridge("JWildfire Test");
    bridge.close();
    bridge.close();
  }
}
