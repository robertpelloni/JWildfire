package org.jwildfire.ca.export;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.jwildfire.ml.CommandRunner;
import org.jwildfire.ml.CommandRunner.CommandResult;
import org.jwildfire.ml.MlException;
import org.jwildfire.ml.ProcessCommandRunner;

/**
 * WebM (VP9) export for numbered PNG frame sequences — the timeline
 * recorder's remaining export gap (PNG frames + pure-Java GIF shipped first;
 * WebM was deliberately deferred to a wrapper rather than a hand-rolled
 * muxer/codec).
 *
 * <p>This is a thin, honest ffmpeg wrapper over the injectable
 * {@link CommandRunner} seam (the same one the Python ML lifecycle uses), so
 * every behavior is contract-tested headlessly with a fake runner:</p>
 * <ul>
 *   <li><b>Availability is probed, not assumed:</b> {@link #availabilityMessage()}
 *       runs {@code ffmpeg -version} once and caches the verdict; a missing or
 *       broken ffmpeg yields a named diagnostic and GIF remains the fallback.
 *       Never throws.</li>
 *   <li><b>No fake files on failure:</b> ffmpeg with {@code -y} can leave a
 *       partial output behind when it errors; any failed encode deletes the
 *       output before surfacing the error, so a broken export can never be
 *       mistaken for a real video.</li>
 *   <li><b>Exit 0 is still verified:</b> a "successful" encode with no output
 *       file is a named IOException, not a silent no-op.</li>
 * </ul>
 *
 * <p>Input contract: a directory of {@code baseName_0000.png},
 * {@code baseName_0001.png}, ... (exactly the {@link EngineTimelineRecorder}
 * numbering). Output is constant-quality VP9 ({@code -crf 30 -b:v 0}) with
 * {@code yuv420p} for broad player compatibility.</p>
 */
public final class WebmEncoder {

  private final CommandRunner runner;

  public WebmEncoder() {
    this(new ProcessCommandRunner());
  }

  public WebmEncoder(CommandRunner runner) {
    if (runner == null) {
      throw new IllegalArgumentException("runner == null");
    }
    this.runner = runner;
  }

  // ------------------------------------------------------------ availability

  private static String availability;
  private static boolean probed;

  /**
   * Diagnostic message when ffmpeg is unavailable, or null when export works.
   * Never throws; cached after the first call.
   */
  public static synchronized String availabilityMessage(CommandRunner runner) {
    if (!probed) {
      probed = true;
      availability = probe(runner);
    }
    return availability;
  }

  /** Convenience for UI callers: probe with the production runner. */
  public static synchronized String availabilityMessage() {
    return availabilityMessage(new ProcessCommandRunner());
  }

  private static String probe(CommandRunner runner) {
    try {
      CommandResult r = runner.run(List.of("ffmpeg", "-version"), null, Duration.ofSeconds(15));
      if (r.ok()) {
        return null;
      }
      return "ffmpeg unavailable (exit " + r.exitCode() + "): " + tail(r.stderr());
    } catch (MlException e) {
      return "ffmpeg unavailable: " + e.getMessage();
    } catch (RuntimeException e) {
      return "ffmpeg unavailable: " + e;
    }
  }

  // ------------------------------------------------------------------ export

  /**
   * Encode the numbered PNG sequence in {@code framesDir} into one WebM.
   *
   * @param framesDir directory holding {@code baseName_%04d.png} starting at 0000
   * @param baseName  frame name prefix (the recorder's baseName)
   * @param fps       frames per second for the output (&gt; 0)
   * @param outFile   target .webm file (overwritten if present)
   * @throws IOException on validation failure, ffmpeg failure (stderr in the
   *                     message), or an encode that produced no file
   */
  public void encode(File framesDir, String baseName, double fps, File outFile) throws IOException {
    if (framesDir == null || !framesDir.isDirectory()) {
      throw new IOException("frames directory missing: " + framesDir);
    }
    if (baseName == null || baseName.isBlank()) {
      throw new IllegalArgumentException("baseName required");
    }
    if (!(fps > 0)) {
      throw new IllegalArgumentException("fps must be > 0: " + fps);
    }
    if (outFile == null) {
      throw new IllegalArgumentException("outFile required");
    }
    if (!hasFrames(framesDir, baseName)) {
      throw new IOException("no frames matching " + baseName + "_NNNN.png in " + framesDir);
    }

    // Exact argv, kept in one place so the contract test can pin the shape.
    List<String> argv = new ArrayList<>(List.of(
        "ffmpeg", "-y",
        "-framerate", formatFps(fps),
        "-start_number", "0",
        "-i", new File(framesDir, baseName + "_%04d.png").getPath(),
        "-c:v", "libvpx-vp9",
        "-crf", "30",       // constant quality mode
        "-b:v", "0",        // ...which requires a zero bitrate target
        "-pix_fmt", "yuv420p",
        outFile.getPath()));

    CommandResult result;
    try {
      result = runner.run(argv, framesDir.toPath(), Duration.ofMinutes(10));
    } catch (MlException e) {
      // ffmpeg never ran: nothing could have been written.
      throw new IOException("ffmpeg could not be started: " + e.getMessage(), e);
    }
    if (!result.ok()) {
      // ffmpeg -y may have left a partial file; a failed export must never
      // look like a real video.
      if (outFile.exists() && !outFile.delete()) {
        throw new IOException("ffmpeg failed (exit " + result.exitCode() + "): "
            + tail(result.stderr()) + " (and the partial output could not be deleted)");
      }
      throw new IOException("ffmpeg failed (exit " + result.exitCode() + "): "
          + tail(result.stderr()));
    }
    if (!outFile.isFile() || outFile.length() == 0) {
      throw new IOException("ffmpeg reported success but wrote no output: " + outFile);
    }
  }

  private static boolean hasFrames(File dir, String baseName) {
    File[] files = dir.listFiles();
    if (files == null) {
      return false;
    }
    for (File f : files) {
      if (f.isFile() && f.getName().startsWith(baseName + "_") && f.getName().endsWith(".png")) {
        return true;
      }
    }
    return false;
  }

  /** fps as a plain decimal (ffmpeg rejects scientific notation). */
  private static String formatFps(double fps) {
    return String.format(java.util.Locale.ROOT, "%.4f", fps).replaceAll("0+$", "")
        .replaceAll("\\.$", "");
  }

  /** Last 500 chars of a stream tail - enough context, bounded message size. */
  private static String tail(String s) {
    if (s == null) {
      return "";
    }
    String t = s.trim();
    return t.length() <= 500 ? t : t.substring(t.length() - 500);
  }
}
