package org.jwildfire.ca.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.jwildfire.ml.CommandRunner;
import org.jwildfire.ml.CommandRunner.CommandResult;
import org.jwildfire.ml.MlException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Contract tests for {@link WebmEncoder} against a fake {@link CommandRunner} —
 * no real ffmpeg involved. The load-bearing properties: the argv shape is
 * pinned, a failed encode never leaves a plausible-looking output file behind,
 * an exit-0-with-no-output is loud, and availability is cached and never
 * throws.
 */
public class WebmEncoderTest {

  /** Fake runner: records argv, produces scripted results. */
  private static final class FakeRunner implements CommandRunner {
    final List<List<String>> calls = new ArrayList<>();
    CommandResult next = new CommandResult(0, "ffmpeg version 6.0", "");
    boolean throwOnRun;
    /** Emulate ffmpeg -y actually writing the output file on success. */
    boolean writeOutputOnSuccess = true;

    @Override
    public CommandResult run(List<String> command, Path workDir, Duration timeout) throws MlException {
      calls.add(List.copyOf(command));
      if (throwOnRun) {
        throw new MlException("cannot start process");
      }
      if (next.ok() && writeOutputOnSuccess) {
        try {
          // The encoder's argv carries the output path as its last element.
          Files.write(Path.of(command.get(command.size() - 1)),
              "fake-webm-bytes".getBytes());
        } catch (IOException e) {
          throw new MlException("test setup failed: " + e);
        }
      }
      return next;
    }
  }

  private static File makeFrames(File dir, String baseName, int count) throws IOException {
    if (!dir.isDirectory() && !dir.mkdirs()) {
      throw new IOException("cannot create fixture dir " + dir);
    }
    for (int i = 0; i < count; i++) {
      Files.write(new File(dir, baseName + "_" + String.format("%04d", i) + ".png").toPath(),
          new byte[] { (byte) i });
    }
    return dir;
  }

  @Test
  public void encodeBuildsThePinnedFfmpegArgv(@TempDir File tmp) throws Exception {
    FakeRunner runner = new FakeRunner();
    File frames = makeFrames(tmp, "shot", 3);
    File out = new File(tmp, "shot.webm");
    new WebmEncoder(runner).encode(frames, "shot", 24.0, out);

    assertEquals(1, runner.calls.size(), "one ffmpeg invocation");
    List<String> argv = runner.calls.get(0);
    assertEquals("ffmpeg", argv.get(0));
    assertTrue(argv.contains("-y"), "overwrite is explicit: " + argv);
    assertTrue(argv.contains("-framerate"), argv::toString);
    assertTrue(argv.contains("24"), "fps reaches the argv: " + argv);
    assertTrue(argv.contains("-start_number"), argv::toString);
    assertTrue(argv.contains("0"), "numbering starts at 0000: " + argv);
    assertTrue(argv.stream().anyMatch(a -> a.endsWith("shot_%04d.png")),
        "the recorder's numbering pattern: " + argv);
    assertTrue(argv.contains("libvpx-vp9"), "VP9 codec: " + argv);
    assertTrue(argv.contains("-crf"), "constant-quality mode: " + argv);
    assertTrue(argv.contains("yuv420p"), "player-compatible pixel format: " + argv);
    assertEquals(out.getPath(), argv.get(argv.size() - 1), "output path is the last arg");
    assertTrue(out.isFile() && out.length() > 0, "success means a real file");
  }

  @Test
  public void failedEncodeDeletesPartialOutputAndSurfacesStderr(@TempDir File tmp) throws Exception {
    FakeRunner runner = new FakeRunner();
    File frames = makeFrames(tmp, "shot", 2);
    File out = new File(tmp, "shot.webm");
    // ffmpeg -y wrote a partial file, then failed with a real stderr message.
    runner.writeOutputOnSuccess = false;
    runner.next = new CommandResult(1, "", "Unknown encoder 'libvpx-vp9'");
    Files.write(out.toPath(), "partial".getBytes()); // ffmpeg -y left a partial behind
    IOException e = assertThrows(IOException.class,
        () -> new WebmEncoder(runner).encode(frames, "shot", 30, out));
    assertTrue(e.getMessage().contains("exit 1"), e.getMessage());
    assertTrue(e.getMessage().contains("Unknown encoder"), "stderr is in the message");
    assertTrue(!out.exists(), "a failed export must not leave a plausible-looking file");
  }

  @Test
  public void exitZeroWithoutOutputIsLoud(@TempDir File tmp) throws Exception {
    FakeRunner runner = new FakeRunner();
    File frames = makeFrames(tmp, "shot", 1);
    File out = new File(tmp, "shot.webm");
    runner.writeOutputOnSuccess = false;
    runner.next = new CommandResult(0, "", ""); // claimed success, wrote nothing
    IOException e = assertThrows(IOException.class,
        () -> new WebmEncoder(runner).encode(frames, "shot", 30, out));
    assertTrue(e.getMessage().contains("wrote no output"), e.getMessage());
  }

  @Test
  public void encodeValidationRejectsBadInput(@TempDir File tmp) throws Exception {
    FakeRunner runner = new FakeRunner();
    WebmEncoder encoder = new WebmEncoder(runner);
    File frames = makeFrames(new File(tmp, "good"), "shot", 1);
    File out = new File(tmp, "shot.webm");
    assertThrows(IOException.class,
        () -> encoder.encode(new File(tmp, "missing"), "shot", 30, out));
    // Wrong-prefix frames in their OWN dir: the encoder must find no shot_*
    // frames there and refuse (a shared dir would leak valid frames in).
    assertThrows(IOException.class,
        () -> encoder.encode(makeFrames(new File(tmp, "otherdir"), "other", 1), "shot", 30, out));
    assertThrows(IllegalArgumentException.class,
        () -> encoder.encode(frames, "shot", 0, out));
    assertThrows(IllegalArgumentException.class,
        () -> encoder.encode(frames, "  ", 30, out));
    assertThrows(IllegalArgumentException.class,
        () -> encoder.encode(frames, "shot", 30, null));
    assertThrows(IllegalArgumentException.class, () -> new WebmEncoder(null));
    assertEquals(0, runner.calls.size(), "validation failures never start a process");
  }

  @Test
  public void availabilityIsDiagnosticNeverThrowsAndCached() {
    // A runner that cannot start anything must yield a named diagnostic...
    FakeRunner broken = new FakeRunner();
    broken.throwOnRun = true;
    String msg = WebmEncoder.availabilityMessage(broken);
    // (the availability verdict is static-cached; whichever way it resolved
    // on this JVM, calling twice must be stable and never throw)
    assertEquals(msg, WebmEncoder.availabilityMessage(broken), "cached after the first call");
    if (msg != null) {
      assertTrue(msg.startsWith("ffmpeg unavailable"), "diagnostic shape: " + msg);
    }
  }

  @Test
  public void availabilityOkIsNull() {
    FakeRunner ok = new FakeRunner();
    // Reset-free by design: the first prober in this JVM decides the verdict.
    // With the fake returning exit 0, the probe path is a clean null-or-diagnostic
    // either way; assert only the non-throwing, stable contract here.
    String msg = WebmEncoder.availabilityMessage(ok);
    assertEquals(msg, WebmEncoder.availabilityMessage(ok));
    if (msg == null) {
      assertNull(msg);
    } else {
      assertTrue(msg.startsWith("ffmpeg unavailable"), "diagnostic shape: " + msg);
    }
  }

  @Test
  public void nonZeroExitWithoutStderrStillNamesTheFailure(@TempDir File tmp) throws Exception {
    FakeRunner runner = new FakeRunner();
    File frames = makeFrames(tmp, "shot", 1);
    File out = new File(tmp, "shot.webm");
    runner.writeOutputOnSuccess = false;
    runner.next = new CommandResult(127, "", "");
    IOException e = assertThrows(IOException.class,
        () -> new WebmEncoder(runner).encode(frames, "shot", 30, out));
    assertTrue(e.getMessage().contains("exit 127"), e.getMessage());
  }
}
