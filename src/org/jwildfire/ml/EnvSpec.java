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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Declaration of a managed Python environment (e.g. the roadmap's
 * {@code voc_base}, {@code voc_sd}): a name plus its pip requirements, either
 * as package names and/or a requirements file.
 */
public record EnvSpec(String name, List<String> packages, Path requirementsFile) {

  public EnvSpec {
    Objects.requireNonNull(name, "name == null");
    if (name.isBlank() || !name.matches("[A-Za-z0-9_\\-]+")) {
      throw new IllegalArgumentException("bad env name: '" + name + "'");
    }
    packages = packages == null ? List.of() : List.copyOf(packages);
    for (String pkg : packages) {
      if (pkg == null || pkg.isBlank()) {
        throw new IllegalArgumentException("blank package in requirements");
      }
    }
    if (requirementsFile != null) {
      requirementsFile = requirementsFile.toAbsolutePath().normalize();
    }
  }

  /** Convenience factory for package-only specs. */
  public static EnvSpec of(String name, String... packages) {
    return new EnvSpec(name, List.of(packages), null);
  }

  public boolean hasRequirements() {
    return !packages.isEmpty() || requirementsFile != null;
  }

  /** argv for the pip install of this spec (caller supplies the interpreter). */
  List<String> pipArgv(Path interpreter, boolean includeFile) {
    List<String> argv = new ArrayList<>();
    argv.add(interpreter.toString());
    argv.add("-m");
    argv.add("pip");
    argv.add("install");
    argv.addAll(packages);
    if (includeFile && requirementsFile != null) {
      argv.add("-r");
      argv.add(requirementsFile.toString());
    }
    return Collections.unmodifiableList(argv);
  }
}
