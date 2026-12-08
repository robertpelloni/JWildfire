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

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Seam over external process execution so the Python environment lifecycle
 * ({@link PythonEnvironmentManager}) is testable headlessly with a fake
 * runner. The production implementation is {@link ProcessCommandRunner}.
 */
public interface CommandRunner {

  /** Result of a completed process: exit code plus captured streams. */
  record CommandResult(int exitCode, String stdout, String stderr) {
    public boolean ok() {
      return exitCode == 0;
    }
  }

  /**
   * Run a command to completion.
   *
   * @param command argv, element 0 is the executable
   * @param workDir working directory or null for inherited
   * @param timeout hard kill after this duration
   * @throws MlException if the process cannot be started or times out
   */
  CommandResult run(List<String> command, Path workDir, Duration timeout) throws MlException;
}
