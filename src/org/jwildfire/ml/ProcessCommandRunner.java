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

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Production {@link CommandRunner}: ProcessBuilder with captured output and a hard timeout. */
public final class ProcessCommandRunner implements CommandRunner {

  @Override
  public CommandResult run(List<String> command, Path workDir, Duration timeout) throws MlException {
    ProcessBuilder pb = new ProcessBuilder(command);
    if (workDir != null) {
      pb.directory(workDir.toFile());
    }
    Process process;
    try {
      process = pb.start();
    }
    catch (IOException e) {
      throw new MlException("cannot start '" + command.get(0) + "': " + e.getMessage(), e);
    }
    try {
      // Drain streams before/while waiting to avoid pipe deadlock on large output.
      StreamGobbler outGobbler = new StreamGobbler(process.getInputStream());
      StreamGobbler errGobbler = new StreamGobbler(process.getErrorStream());
      outGobbler.start();
      errGobbler.start();
      if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        process.destroyForcibly();
        throw new MlException("command timed out after " + timeout.toSeconds() + "s: " + String.join(" ", command));
      }
      outGobbler.join(1000);
      errGobbler.join(1000);
      return new CommandResult(process.exitValue(), outGobbler.text(), errGobbler.text());
    }
    catch (InterruptedException e) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new MlException("interrupted while running: " + String.join(" ", command), e);
    }
  }

  private static final class StreamGobbler extends Thread {
    private final java.io.InputStream in;
    private final StringBuilder text = new StringBuilder();

    StreamGobbler(java.io.InputStream in) {
      this.in = in;
      setDaemon(true);
    }

    @Override
    public void run() {
      try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(in))) {
        String line;
        while ((line = reader.readLine()) != null) {
          text.append(line).append('\n');
        }
      }
      catch (IOException ignored) {
        // stream closed on kill; captured-so-far is what we report
      }
    }

    String text() {
      return text.toString();
    }
  }
}
