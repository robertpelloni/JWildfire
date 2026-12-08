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

package org.jwildfire.ffm;

/**
 * The native bridge library is missing or its ABI does not match — a checked,
 * graceful failure so callers can fall back (e.g. to the Java visualizers)
 * instead of crashing the desktop.
 */
public class NativeBridgeException extends Exception {
  private static final long serialVersionUID = 1L;

  public NativeBridgeException(String message) {
    super(message);
  }

  public NativeBridgeException(String message, Throwable cause) {
    super(message, cause);
  }
}
