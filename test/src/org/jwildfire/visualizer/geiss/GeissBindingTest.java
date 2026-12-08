package org.jwildfire.visualizer.geiss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.jwildfire.ffm.NativeBridgeException;
import org.junit.jupiter.api.Test;

/**
 * GeissBinding against the native stub (native/jw_geiss_bridge.cpp). The
 * graceful missing-library path always runs; the ABI smoke test compiles the
 * stub with g++ when a toolchain is available and is skipped otherwise.
 */
public class GeissBindingTest {

  @Test
  public void testMissingLibraryFailsGracefully() {
    NativeBridgeException e = assertThrows(NativeBridgeException.class,
        () -> new GeissBinding(Path.of("nonexistent_jw_geiss_bridge.dll")));
    assertTrue(e.getMessage().contains("not built"), e.getMessage());
  }

  @Test
  public void testCaptureBeforeInitRejected() throws Exception {
    Path lib = compileStub();
    assumeTrue(lib != null, "no C++ toolchain available");
    try (GeissBinding binding = new GeissBinding(lib)) {
      assertThrows(IllegalStateException.class, binding::capture);
    }
  }

  @Test
  public void testStubAbiEndToEnd() throws Exception {
    Path lib = compileStub();
    assumeTrue(lib != null, "no C++ toolchain available");

    try (GeissBinding binding = new GeissBinding(lib)) {
      assertTrue(binding.version().contains("0.1.0"), "version: " + binding.version());

      assertEquals(0, binding.init(4, 4, 1.0));
      assertEquals(-2, binding.init(4, 4, 0.0), "quality must be in (0,4]");
      assertEquals(0, binding.init(4, 4, 1.0), "re-init after rejection works");

      assertEquals(0, binding.step(0.0, new float[0]));
      byte[] dark = binding.capture();
      assertEquals(4 * 4 * 4, dark.length, "RGBA buffer size");

      // Feed real energy: the plasma must brighten (stub contract).
      float[] audio = new float[] { 1f, 1f, 1f, 1f };
      assertEquals(0, binding.step(0.0, audio));
      byte[] bright = binding.capture();

      long darkSum = 0, brightSum = 0;
      for (int i = 0; i < dark.length; i++) {
        darkSum += dark[i] & 0xFF;
        brightSum += bright[i] & 0xFF;
      }
      assertTrue(brightSum > darkSum,
          "audio energy must brighten the plasma: dark=" + darkSum + " bright=" + brightSum);

      // Phase animation observable: advancing time changes the frame.
      assertEquals(0, binding.step(1.0, new float[0]));
      byte[] moved = binding.capture();
      boolean changed = false;
      for (int i = 0; i < moved.length; i++) {
        if (moved[i] != bright[i]) {
          changed = true;
          break;
        }
      }
      assertTrue(changed, "step(dt) must advance the pattern");

      binding.shutdown();
    }
  }

  /** Compile the C-ABI stub; returns the library path, or null when no toolchain. */
  private static Path compileStub() {
    Path src = Path.of("native", "jw_geiss_bridge.cpp");
    if (!Files.isRegularFile(src)) {
      return null;
    }
    boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
    String compiler = findCompiler(windows);
    if (compiler == null) {
      return null;
    }
    try {
      Path outDir = Files.createTempDirectory("jw_geiss_bridge_test");
      Path out = outDir.resolve(windows ? "jw_geiss_bridge.dll" : "libjw_geiss_bridge.so");
      // Static-link the GCC runtime so the DLL is self-contained.
      Process process = new ProcessBuilder(compiler, "-shared", "-static-libgcc", "-static-libstdc++",
          "-O2", "-o", out.toString(), src.toString())
          .redirectErrorStream(true)
          .start();
      process.getInputStream().readAllBytes();
      if (!process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) {
        process.destroyForcibly();
        return null;
      }
      return process.exitValue() == 0 && Files.isRegularFile(out) ? out : null;
    }
    catch (Exception e) {
      return null;
    }
  }

  /** PATH lookup first, then common toolchain locations. */
  private static String findCompiler(boolean windows) {
    for (String candidate : windows
        ? new String[] { "g++", "C:\\w64devkit\\bin\\g++.exe", "C:\\msys64\\ucrt64\\bin\\g++.exe" }
        : new String[] { "g++", "/usr/bin/g++", "/usr/local/bin/g++" }) {
      try {
        Process probe = new ProcessBuilder(candidate, "--version").redirectErrorStream(true).start();
        probe.getInputStream().readAllBytes();
        if (probe.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && probe.exitValue() == 0) {
          return candidate;
        }
      }
      catch (Exception ignored) {
        // try next candidate
      }
    }
    return null;
  }
}
