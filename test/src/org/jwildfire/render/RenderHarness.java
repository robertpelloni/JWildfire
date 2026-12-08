package org.jwildfire.render;

import org.jwildfire.base.Prefs;
import org.jwildfire.create.tina.base.Flame;
import org.jwildfire.create.tina.base.XForm;
import org.jwildfire.create.tina.palette.RGBPalette;
import org.jwildfire.create.tina.render.RenderInfo;
import org.jwildfire.create.tina.render.RenderMode;
import org.jwildfire.create.tina.render.RenderedFlame;
import org.jwildfire.create.tina.variation.BilinearFunc;
import org.jwildfire.create.tina.variation.Variation;
import org.jwildfire.image.SimpleImage;

/**
 * Deterministic render harness for golden-image regression tests.
 *
 * Everything is fixed by construction: one hand-built flame (identity affine +
 * a single bilinear variation), a hand-computed 256-color palette, fixed
 * resolution, no random seeds, no wall-clock or thread-count inputs. The same
 * flame must render to the same image on every run and every machine up to
 * float-summation jitter (which the golden comparison tolerates).
 */
public final class RenderHarness {

  private RenderHarness() {
  }

  /** The fixed reference flame: deterministic in every parameter. */
  public static Flame fixedFlame() {
    Flame flame = new Flame();
    flame.setWidth(64);
    flame.setHeight(48);
    flame.setPixelsPerUnit(30.0);
    flame.setPixelsPerUnitScale(1.0);

    // Hand-computed palette: a deterministic two-stop-ish gradient. No RNG,
    // no gradient file, no interpolation service - byte-stable by construction.
    RGBPalette palette = new RGBPalette();
    for (int i = 0; i < 256; i++) {
      palette.setColor(i, (i * 2) & 0xFF, 64 + (i / 2), 255 - ((i * 3 / 2) & 0xFF));
    }
    flame.setPalette(palette);

    // Contractive affine IFS: three 0.5-scaled rotations at 0/120/240 degrees
    // with triangle-vertex offsets - the classic Sierpinski attractor, dense
    // and provably bounded. Variation semantics (learned by looking at the
    // debug render): output = amount * func(affine(p)), so a 0.2 sinusoidal
    // shrank everything into three fixed-point dots; the affine needs the
    // LINEAR passthrough at amount 1.0 to keep its geometry.
    XForm x1 = new XForm();
    x1.setWeight(1.0);
    x1.setCoeff00(0.5);   x1.setCoeff01(0.0);   x1.setCoeff10(0.0);   x1.setCoeff11(0.5);
    x1.setCoeff20(0.0);   x1.setCoeff21(0.6);
    x1.addVariation(new Variation(1.0, new BilinearFunc()));
    flame.getXForms().add(x1);
    XForm x2 = new XForm();
    x2.setWeight(1.0);
    // rotation by 120 degrees, scaled 0.5: cos=-0.5, sin=0.866
    x2.setCoeff00(-0.25); x2.setCoeff01(-0.433); x2.setCoeff10(0.433); x2.setCoeff11(-0.25);
    x2.setCoeff20(-0.55); x2.setCoeff21(-0.45);
    x2.addVariation(new Variation(1.0, new BilinearFunc()));
    flame.getXForms().add(x2);
    XForm x3 = new XForm();
    x3.setWeight(1.0);
    // rotation by 240 degrees, scaled 0.5: cos=-0.5, sin=-0.866
    x3.setCoeff00(-0.25); x3.setCoeff01(0.433); x3.setCoeff10(-0.433); x3.setCoeff11(-0.25);
    x3.setCoeff20(0.55);  x3.setCoeff21(-0.45);
    x3.addVariation(new Variation(1.0, new BilinearFunc()));
    flame.getXForms().add(x3);
    return flame;
  }

  /**
   * Renders the given flame headlessly at the requested size and returns the
   * pixels as one int ARGB array (row-major, width*height).
   */
  public static int[] renderPixels(Flame flame, int width, int height) {
    RenderInfo renderInfo = new RenderInfo(width, height, RenderMode.PRODUCTION);
    renderInfo.setRenderHDR(false);
    renderInfo.setRenderZBuffer(false);
    RenderedFlame result = new org.jwildfire.create.tina.render.FlameRenderer(
        flame, Prefs.getPrefs(), false, false).renderFlame(renderInfo);
    SimpleImage image = result.getImage();
    // Debug aid: dump the actual render to inspect framing/content while
    // tuning the reference flame (RENDER_GOLDEN_DEBUG=true).
    if ("true".equalsIgnoreCase(System.getenv("RENDER_GOLDEN_DEBUG"))) {
      try {
        java.io.File dbg = new java.io.File("build/render-golden-debug.png");
        dbg.getParentFile().mkdirs();
        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(width, height,
            java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
          bi.setRGB(0, y, width, 1, image.getLine(y), 0, width);
        }
        javax.imageio.ImageIO.write(bi, "png", dbg);
      } catch (Exception ex) {
        System.err.println("[render-golden] debug dump failed: " + ex);
      }
    }
    int[] pixels = new int[width * height];
    for (int y = 0; y < height; y++) {
      int[] line = image.getLine(y);
      System.arraycopy(line, 0, pixels, y * width, width);
    }
    return pixels;
  }
}
