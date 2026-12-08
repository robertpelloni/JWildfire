package org.jwildfire.ca.ui;

import org.jwildfire.swing.JWildfire;

import javax.swing.JFrame;
import java.awt.BorderLayout;

/**
 * Top-level window hosting the {@link VoCEnginePanel}. Registered in
 * {@link JWildfire}'s main frames list so it appears in the window menu like the
 * other tools (Music Visualizer, MutaGen, ...).
 *
 * Uses plain Swing rather than the JFXPanel hybrid: the engine preview is a
 * BufferedImage render loop where JavaFX would add a scene-graph hop per frame
 * for no visual benefit.
 */
public class VoCEngineFrame extends JFrame {

  @SuppressWarnings("unused") // kept for parity with other frames that call back into the desktop
  private final JWildfire desktop;

  public VoCEngineFrame() {
    super("VoC Engine Lab");
    this.desktop = JWildfire.getInstance();
    setLayout(new BorderLayout());
    add(new VoCEnginePanel(), BorderLayout.CENTER);
    pack();
    setLocationByPlatform(true);
  }
}
