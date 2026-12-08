package org.jwildfire.ca.ui;

/**
 * Capability interface for adapters whose engine exposes a scalar field
 * (fluid density, chemical concentration, agent trails) that can render as a
 * false-color heatmap instead of the plain state encoding. The Engine Lab's
 * "False-color field" toggle drives this.
 */
public interface FieldView {

  /** Whether this adapter can render its scalar field as a heatmap. */
  boolean supportsHeatmap();

  /** Toggle heatmap rendering of the scalar field. */
  void setHeatmap(boolean on);

  boolean isHeatmap();
}
