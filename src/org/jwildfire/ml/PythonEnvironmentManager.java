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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Setup and lifecycle of the local Python virtual environments the Phase 3
 * pipeline needs (roadmap: {@code voc_base}, {@code voc_sd}, ...). Idempotent:
 * {@link #ensure} creates the venv only when missing and installs pip
 * requirements only when the recorded stamp differs from the spec.
 *
 * <p>All external work goes through {@link CommandRunner}, so this class is
 * fully testable headlessly. The default runner really shells out
 * ({@code python -m venv} then {@code <env python> -m pip install}).</p>
 */
public final class PythonEnvironmentManager {

  /** Stamp file name inside a venv root recording the installed requirements. */
  static final String STAMP_FILE = ".jwildfire-reqs-stamp";

  private final Path baseDir;
  private final String basePython;
  private final CommandRunner runner;
  private final Duration commandTimeout;

  public PythonEnvironmentManager(Path baseDir) {
    this(baseDir, "python", new ProcessCommandRunner(), Duration.ofSeconds(300));
  }

  public PythonEnvironmentManager(Path baseDir, String basePython, CommandRunner runner, Duration commandTimeout) {
    this.baseDir = Objects.requireNonNull(baseDir, "baseDir == null").toAbsolutePath().normalize();
    this.basePython = Objects.requireNonNull(basePython, "basePython == null");
    this.runner = Objects.requireNonNull(runner, "runner == null");
    this.commandTimeout = Objects.requireNonNull(commandTimeout, "commandTimeout == null");
  }

  public Path baseDir() {
    return baseDir;
  }

  /**
   * Ensure the environment described by {@code spec} exists with its
   * requirements installed. Creates the venv on first use; afterwards only
   * changed requirements trigger a pip run.
   */
  public EnvHandle ensure(EnvSpec spec) throws MlException {
    Objects.requireNonNull(spec, "spec == null");
    Path root = baseDir.resolve(spec.name());
    Path interpreter = interpreterFor(root);
    boolean created = false;
    if (!Files.isRegularFile(interpreter)) {
      List<String> createCmd = new ArrayList<>();
      createCmd.add(basePython);
      createCmd.add("-m");
      createCmd.add("venv");
      createCmd.add(root.toString());
      CommandRunner.CommandResult result = runner.run(createCmd, null, commandTimeout);
      if (!result.ok()) {
        throw new MlException("venv creation failed (exit " + result.exitCode() + "): " + trim(result.stderr()));
      }
      created = true;
      if (!Files.isRegularFile(interpreter)) {
        throw new MlException("venv creation reported success but interpreter missing: " + interpreter);
      }
    }

    Path stamp = root.resolve(STAMP_FILE);
    String wanted = stampContent(spec);
    if (spec.hasRequirements()) {
      String current = readFileOrNull(stamp);
      if (created || !wanted.equals(current)) {
        CommandRunner.CommandResult result = runner.run(spec.pipArgv(interpreter, true), null, commandTimeout);
        if (!result.ok()) {
          throw new MlException("pip install failed (exit " + result.exitCode() + "): " + trim(result.stderr()));
        }
        try {
          Files.writeString(stamp, wanted, StandardCharsets.UTF_8);
        }
        catch (IOException e) {
          throw new MlException("cannot write requirements stamp: " + e.getMessage(), e);
        }
      }
    }
    return new EnvHandle(spec.name(), root, interpreter);
  }

  /** Locate the environment's interpreter cross-platform. */
  public static Path interpreterFor(Path root) {
    boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
    return windows ? root.resolve("Scripts").resolve("python.exe") : root.resolve("bin").resolve("python");
  }

  private String stampContent(EnvSpec spec) throws MlException {
    StringBuilder sb = new StringBuilder();
    for (String pkg : spec.packages()) {
      sb.append(pkg).append('\n');
    }
    if (spec.requirementsFile() != null) {
      if (!Files.isRegularFile(spec.requirementsFile())) {
        throw new MlException("requirements file missing: " + spec.requirementsFile());
      }
      try {
        sb.append("--file--\n").append(Files.readString(spec.requirementsFile(), StandardCharsets.UTF_8));
      }
      catch (IOException e) {
        throw new MlException("cannot read requirements file: " + e.getMessage(), e);
      }
    }
    return sb.toString();
  }

  private static String readFileOrNull(Path path) {
    try {
      return Files.isRegularFile(path) ? Files.readString(path, StandardCharsets.UTF_8) : null;
    }
    catch (IOException e) {
      return null;
    }
  }

  private static String trim(String s) {
    String t = s == null ? "" : s.trim();
    return t.length() > 400 ? t.substring(0, 400) + "..." : t;
  }
}
