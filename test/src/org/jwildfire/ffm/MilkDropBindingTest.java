package org.jwildfire.ffm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

/**
 * MilkDropBinding against the native stub (native/jw_md_bridge.cpp). The
 * graceful missing-library path always runs; the ABI smoke test compiles the
 * stub with g++ when a toolchain is available and is skipped otherwise.
 */
public class MilkDropBindingTest {

  @Test
  public void testMissingLibraryFailsGracefully() {
    NativeBridgeException e = assertThrows(NativeBridgeException.class,
        () -> new MilkDropBinding(Path.of("nonexistent_jw_md_bridge.dll")));
    assertTrue(e.getMessage().contains("not built"), e.getMessage());
  }

  @Test
  public void testRenderBeforeInitRejected() throws Exception {
    Path lib = compileStub();
    assumeTrue(lib != null, "no C++ toolchain available");
    try (MilkDropBinding binding = new MilkDropBinding(lib)) {
      assertThrows(IllegalStateException.class, binding::render);
    }
  }

  @Test
  public void testStubAbiEndToEnd() throws Exception {
    Path lib = compileStub();
    assumeTrue(lib != null, "no C++ toolchain available");

    try (MilkDropBinding binding = new MilkDropBinding(lib)) {
      assertTrue(binding.version().contains("0.1.0"), "version: " + binding.version());

      assertEquals(0, binding.init(4, 4));
      assertEquals(0, binding.frame(new float[0], new float[0]));
      assertEquals(0, binding.step(0.0));

      byte[] dark = binding.render();
      assertEquals(4 * 4 * 4, dark.length, "RGBA buffer size");

      // Feed real energy: the pattern must brighten (stub contract).
      float[] spectrum = new float[] { 1f, 1f, 1f, 1f };
      assertEquals(0, binding.frame(new float[0], spectrum));
      assertEquals(0, binding.step(0.0));
      byte[] bright = binding.render();

      long darkSum = 0, brightSum = 0;
      for (int i = 0; i < dark.length; i++) {
        darkSum += dark[i] & 0xFF;
        brightSum += bright[i] & 0xFF;
      }
      assertTrue(brightSum > darkSum,
          "audio energy must brighten the pattern: dark=" + darkSum + " bright=" + brightSum);

      binding.shutdown();
    }
  }

  /** Compile the C-ABI stub; returns the library path, or null when no toolchain. */
  private static Path compileStub() {
    Path src = Path.of("native", "jw_md_bridge.cpp");
    if (!Files.isRegularFile(src)) {
      return null;
    }
    boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
    String compiler = findCompiler(windows);
    if (compiler == null) {
      return null;
    }
    try {
      Path outDir = Files.createTempDirectory("jw_md_bridge_test");
      Path out = outDir.resolve(windows ? "jw_md_bridge.dll" : "libjw_md_bridge.so");
      // Static-link the GCC runtime so the DLL is self-contained (a plain
      // MinGW -shared DLL depends on libgcc/libstdc++ DLLs the loader may
      // not find when the toolchain is not on PATH).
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

  /** PATH lookup first, then common toolchain locations (test JVM PATH often
   *  differs from the shell's — the Gradle daemon may not see w64devkit). */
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
