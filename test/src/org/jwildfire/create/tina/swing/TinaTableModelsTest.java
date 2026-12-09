package org.jwildfire.create.tina.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import javax.swing.table.DefaultTableModel;

import org.jwildfire.create.tina.palette.RGBColor;
import org.jwildfire.create.tina.base.ColorType;
import org.jwildfire.create.tina.base.Flame;
import org.jwildfire.create.tina.base.Layer;
import org.jwildfire.create.tina.base.XForm;
import org.jwildfire.create.tina.palette.RGBPalette;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for {@link TinaTableModels}, the four editor table models
 * extracted from TinaController (decomposition slice 2). The load-bearing
 * properties: the plain/final/background row arithmetic, the weight-edit rule
 * for final transforms, the preserved quirks (layers edits land on the current
 * layer; UNSET color types default as a render side effect), and the edit
 * routing order through the hooks.
 */
public class TinaTableModelsTest {

  /** Recording hooks; all controller callbacks captured as events. */
  private static final class FakeHooks implements TinaTableModels.Hooks {
    Flame flame;
    Layer layer;
    XForm xForm;
    final List<RGBColor> keyFrames = new ArrayList<>();
    int paletteRowCount = 2;
    int selectedRow = -1;
    boolean xaosViewAsTo;
    final List<String> events = new ArrayList<>();

    @Override
    public Flame currentFlame() {
      return flame;
    }

    @Override
    public Layer currentLayer() {
      return layer;
    }

    @Override
    public XForm currentXForm() {
      return xForm;
    }

    @Override
    public double evaluatedWeight(XForm pXForm) {
      return pXForm.getWeight();
    }

    @Override
    public Object xFormCaption(XForm pXForm) {
      return pXForm.getName() != null ? pXForm.getName() : "caption";
    }

    @Override
    public void saveUndoPoint() {
      events.add("saveUndoPoint");
    }

    @Override
    public void refreshXFormUI(XForm pXForm) {
      events.add("refreshXFormUI");
    }

    @Override
    public void refreshFlameImage() {
      events.add("refreshFlameImage");
    }

    @Override
    public void setLayerVisibleButton(boolean pSelected) {
      events.add("setVisibleBtn:" + pSelected);
    }

    @Override
    public void updateLayerDensityControl(Layer pLayer) {
      events.add("updateDensity");
    }

    @Override
    public void updateLayerWeightControl(Layer pLayer) {
      events.add("updateWeight");
    }

    @Override
    public List<RGBColor> paletteKeyFrames() {
      return keyFrames;
    }

    @Override
    public int paletteRowCount() {
      return paletteRowCount;
    }

    @Override
    public boolean paletteFadeSelected() {
      return false;
    }

    @Override
    public boolean paletteUniformWidthSelected() {
      return false;
    }

    @Override
    public void setLastGradient(RGBPalette pPalette) {
      events.add("setLastGradient");
    }

    @Override
    public void refreshPaletteUI(RGBPalette pPalette) {
      events.add("refreshPaletteUI");
    }

    @Override
    public void rebuildPaletteColorsTable() {
      events.add("rebuildPalette");
    }

    @Override
    public void setLayerPalette(Layer pLayer, RGBPalette pPalette) {
      pLayer.setPalette(pPalette);
      events.add("setLayerPalette");
    }

    @Override
    public int selectedTransformationRow() {
      return selectedRow;
    }

    @Override
    public boolean xaosViewAsTo() {
      return xaosViewAsTo;
    }

    @Override
    public void relWeightsTableClicked() {
      events.add("relWeightsClicked");
    }
  }

  private static FakeHooks layerWithXForms(int plain, int fin, int bg) {
    FakeHooks h = new FakeHooks();
    h.flame = new Flame();
    h.layer = h.flame.getFirstLayer();
    for (int i = 0; i < plain; i++) {
      XForm x = new XForm();
      x.setWeight(1.0 + i);
      x.setName("x" + i);
      h.layer.getXForms().add(x);
    }
    for (int i = 0; i < fin; i++) {
      h.layer.getFinalXForms().add(new XForm());
    }
    for (int i = 0; i < bg; i++) {
      h.layer.getBGXForms().add(new XForm());
    }
    return h;
  }

  @Test
  public void transformationsRowsSpanPlainFinalAndBackground() {
    FakeHooks h = layerWithXForms(2, 1, 1);
    DefaultTableModel m = TinaTableModels.transformationsTable(h);
    assertEquals(4, m.getRowCount(), "2 plain + 1 final + 1 background");
    assertEquals("Transf1", m.getValueAt(0, 0));
    assertEquals("Transf2", m.getValueAt(1, 0));
    assertEquals("Final1", m.getValueAt(2, 0));
    assertEquals("Backgr1", m.getValueAt(3, 0));
    assertEquals(0, TinaTableModels.transformationsTable(new FakeHooks()).getRowCount(),
        "no layer -> no rows");
  }

  @Test
  public void finalTransformWeightsAreNotEditable() {
    FakeHooks h = layerWithXForms(2, 1, 1);
    DefaultTableModel m = TinaTableModels.transformationsTable(h);
    assertTrue(m.isCellEditable(0, 2), "plain weight editable");
    assertTrue(m.isCellEditable(3, 2), "background weight editable");
    // Original semantics: isCellEditable checks the COLUMN only - final rows
    // LOOK editable and the guard lives in setValueAt (pinned in the edit test).
    assertTrue(m.isCellEditable(2, 2), "final rows look editable (column-only rule)");
    assertEquals("", m.getValueAt(2, 2), "final weight cell renders empty");
    assertEquals(1.0, ((Number) m.getValueAt(0, 2)).doubleValue(), 1e-12);
  }

  @Test
  public void readingATransformCellDefaultsUnsetColorType() {
    FakeHooks h = layerWithXForms(1, 1, 1);
    DefaultTableModel m = TinaTableModels.transformationsTable(h);
    XForm plain = h.layer.getXForms().get(0);
    XForm fin = h.layer.getFinalXForms().get(0);
    assertEquals(ColorType.UNSET, plain.getColorType());
    m.getValueAt(0, 0); // render-time side effect, as the original body had
    assertEquals(ColorType.DIFFUSION, plain.getColorType(), "plain rows default DIFFUSION");
    m.getValueAt(1, 0); // row 1 is the final with (1 plain, 1 final, 1 bg)
    assertEquals(ColorType.NONE, fin.getColorType(), "final/bg rows default NONE");
  }

  @Test
  public void transformWeightEditsRouteThroughUndoAndRefresh() {
    FakeHooks h = layerWithXForms(1, 1, 1); // rows: 0=plain, 1=final, 2=bg
    DefaultTableModel m = TinaTableModels.transformationsTable(h);
    m.setValueAt("5.5", 0, 2);
    assertEquals(5.5, h.layer.getXForms().get(0).getWeight(), 1e-12);
    assertEquals(List.of("saveUndoPoint", "refreshXFormUI", "refreshFlameImage"), h.events);
    h.events.clear();
    m.setValueAt("", 2, 2); // empty input -> "0" (pinned quirk)
    assertEquals(0.0, h.layer.getBGXForms().get(0).getWeight(), 1e-12);
    h.events.clear();
    m.setValueAt("9", 1, 2); // final row: guarded off, no write
    assertTrue(h.events.isEmpty(), "final weight edits are ignored");
  }

  @Test
  public void layersEditsLandOnTheCurrentLayerQuirk() {
    FakeHooks h = layerWithXForms(0, 0, 0);
    h.flame.getLayers().add(new Layer()); // row 2 exists
    DefaultTableModel m = TinaTableModels.layersTable(h);
    assertEquals(2, m.getRowCount());
    // Editing row 1 writes to the CURRENT layer (row 0) - pinned quirk.
    m.setValueAt("renamed", 1, 1);
    assertEquals("renamed", h.layer.getName(), "caption edit lands on the current layer");
    m.setValueAt("0", 1, 2);
    assertFalse(h.layer.isVisible());
    assertEquals(List.of("saveUndoPoint", "saveUndoPoint", "setVisibleBtn:false", "refreshFlameImage"), h.events);
    m.setValueAt("0.7", 1, 3);
    assertEquals(0.7, h.layer.getDensity(), 1e-12, "density clamped write on the current layer");
  }

  @Test
  public void paletteEditsRebuildThenRegenerate() {
    FakeHooks h = layerWithXForms(0, 0, 0);
    h.keyFrames.add(new RGBColor(10, 20, 30));
    DefaultTableModel m = TinaTableModels.paletteColorsTable(h);
    assertEquals(2, m.getRowCount(), "row count comes from the random-points field");
    assertEquals("1", m.getValueAt(0, 0));
    assertEquals("10", m.getValueAt(0, 1));
    m.setValueAt("200", 0, 1); // red edit: clamped, then rebuild, then cascade
    assertEquals(200, h.keyFrames.get(0).getRed(), "value clamped into color range");
    assertEquals(List.of("rebuildPalette", "saveUndoPoint", "setLayerPalette", "setLastGradient", "refreshPaletteUI", "refreshFlameImage"),
        h.events, "model rebuild precedes the palette regeneration cascade");
  }

  @Test
  public void relWeightsReflectTheXaosDirection() {
    FakeHooks h = layerWithXForms(3, 0, 0);
    // Distinct values so the transpose is observable:
    // A-to-B reads selected(1).weights[row=2]; B-from-A reads row(2).weights[selected=1].
    h.layer.getXForms().get(1).getModifiedWeights()[2] = 0.25;
    h.layer.getXForms().get(2).getModifiedWeights()[1] = 0.75;
    h.xForm = h.layer.getXForms().get(0); // current transform: not a final/bg -> rows shown
    DefaultTableModel m = TinaTableModels.relWeightsTable(h);
    assertEquals(3, m.getRowCount(), "rows = plain xform count for a plain current xform");
    h.selectedRow = 1;
    h.xaosViewAsTo = true;
    assertEquals("2 to 1", m.getValueAt(0, 0));
    assertEquals(0.25, Double.parseDouble((String) m.getValueAt(2, 1)), 1e-12,
        "A-to-B reads weights[row] of the selected transform");
    h.xaosViewAsTo = false;
    assertEquals("2 from 1", m.getValueAt(0, 0));
    assertEquals(0.75, Double.parseDouble((String) m.getValueAt(2, 1)), 1e-12,
        "B-from-A transposes: reads the row transform's weight toward the selected one");
  }

  @Test
  public void relWeightsHideForFinalAndBackgroundTransforms() {
    FakeHooks h = layerWithXForms(2, 1, 1);
    h.xForm = h.layer.getFinalXForms().get(0);
    assertEquals(0, TinaTableModels.relWeightsTable(h).getRowCount(), "final xform -> no rel weights");
    h.xForm = h.layer.getBGXForms().get(0);
    assertEquals(0, TinaTableModels.relWeightsTable(h).getRowCount(), "background xform -> no rel weights");
  }

  @Test
  public void relWeightEditsWriteThroughTheCurrentXForm() {
    FakeHooks h = layerWithXForms(2, 0, 0);
    h.xForm = h.layer.getXForms().get(0);
    DefaultTableModel m = TinaTableModels.relWeightsTable(h);
    m.setValueAt("0.9", 1, 1);
    assertEquals(0.9, h.xForm.getModifiedWeights()[1], 1e-12);
    assertEquals(List.of("saveUndoPoint", "relWeightsClicked", "refreshFlameImage"), h.events);
    h.events.clear();
    m.setValueAt("3", 0, 0); // non-weight column: ignored
    assertTrue(h.events.isEmpty());
  }

  @Test
  public void allTableShapesAndNamesArePinned() {
    FakeHooks h = layerWithXForms(1, 0, 0);
    DefaultTableModel t = TinaTableModels.transformationsTable(h);
    assertEquals(3, t.getColumnCount());
    assertEquals("Transf", t.getColumnName(0));
    assertEquals("Variations/Name", t.getColumnName(1));
    assertEquals("Weight", t.getColumnName(2));
    assertNull(t.getColumnName(3));
    DefaultTableModel l = TinaTableModels.layersTable(h);
    assertEquals(5, l.getColumnCount());
    assertEquals("Layer", l.getColumnName(0));
    DefaultTableModel p = TinaTableModels.paletteColorsTable(h);
    assertEquals(4, p.getColumnCount());
    assertEquals("Color", p.getColumnName(0));
    DefaultTableModel r = TinaTableModels.relWeightsTable(h);
    assertEquals(4, r.getColumnCount());
    assertEquals("B from A", r.getColumnName(0), "column header flips with the xaos direction");
  }
}
