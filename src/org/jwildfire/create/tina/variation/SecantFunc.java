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

package org.jwildfire.create.tina.variation;

import org.jwildfire.create.tina.base.XForm;
import org.jwildfire.create.tina.base.XYZPoint;

/**
 * The original Apophysis "secant" variation, ported faithfully from the
 * apophysis-j plugin (SecantVariation.compute):
 *
 * <pre>
 *   x' += weight * x
 *   y' += 1 / cos(weight * |z| + 1e-300)
 * </pre>
 *
 * JWildfire already ships {@link Secant2Func}, whose own comment calls it a
 * "fixed version of secant": secant2 rescales y by the amount and shifts it
 * by +-1 to remove the discontinuity. That is a different formula — this
 * class closes the mapping gap (see APOPHYSIS_MAPPING.md) with the original
 * math, so flame presets from the Apophysis ecosystem round-trip exactly.
 */
public class SecantFunc extends SimpleVariationFunc {
  private static final long serialVersionUID = 1L;

  private static final double EPS = 1.0E-300;

  @Override
  public void transform(FlameTransformationContext pContext, XForm pXForm, XYZPoint pAffineTP, XYZPoint pVarTP,
      double pAmount) {
    double d = pAmount * Math.sqrt(pAffineTP.x * pAffineTP.x + pAffineTP.y * pAffineTP.y) + EPS;
    pVarTP.x += pAmount * pAffineTP.x;
    pVarTP.y += 1.0 / Math.cos(d);
  }

  @Override
  public String getName() {
    return "secant";
  }

  @Override
  public VariationFuncType[] getVariationTypes() {
    return new VariationFuncType[] { VariationFuncType.VARTYPE_2D };
  }
}
