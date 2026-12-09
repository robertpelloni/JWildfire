package org.jwildfire.create.tina.swing;

import java.util.List;

import javax.swing.table.DefaultTableModel;

import org.jwildfire.base.Tools;
import org.jwildfire.create.tina.palette.RGBColor;
import org.jwildfire.create.tina.base.ColorType;
import org.jwildfire.create.tina.base.Layer;
import org.jwildfire.create.tina.base.XForm;
import org.jwildfire.create.tina.palette.RGBPalette;
import org.jwildfire.create.tina.randomgradient.RandomGradientGenerator;

/**
 * The four editor table models extracted from TinaController (staged slice 2
 * of its decomposition): transformations, layers, palette colors and relative
 * weights. Each was an anonymous DefaultTableModel closing over controller
 * state; the closure work now runs through {@link Hooks}, so the row/column
 * logic — the bug-prone index arithmetic across plain/final/background
 * transforms especially — is headless-testable for the first time.
 *
 * <p>Behavior is deliberately identical to the original bodies, quirks
 * included and pinned by tests:
 * <ul>
 * <li>the layers table's setValueAt writes to the CURRENT layer, not the
 *     row's layer (long-standing editor behavior: the table selects which
 *     layer you see, the edit lands on the selected one);</li>
 * <li>the transformations weight column is editable for plain and background
 *     transforms but NOT for final transforms ({@code isValidRowIndexForWeight});</li>
 * <li>reading a transformations cell lazily defaults an UNSET ColorType
 *     (DIFFUSION for plain rows, NONE otherwise) as a side effect of
 *     rendering;</li>
 * <li>palette cell edits rebuild the model mid-edit (via
 *     {@link Hooks#rebuildPaletteColorsTable()}) before the palette
 *     regeneration cascade, exactly as the inline body did.</li>
 * </ul>
 */
public final class TinaTableModels {

  private TinaTableModels() {
    // factory methods only
  }

  /**
   * Controller-side callbacks and state the models need. TinaController
   * implements this once (field {@code fieldTableHooks}); tests implement it
   * as a recording fake.
   */
  public interface Hooks {
    org.jwildfire.create.tina.base.Flame currentFlame();

    Layer currentLayer();

    XForm currentXForm();

    double evaluatedWeight(XForm pXForm);

    Object xFormCaption(XForm pXForm);

    void saveUndoPoint();

    void refreshXFormUI(XForm pXForm);

    /** Short-form refresh: quick render, mouse up, downscale 1, re-render, no cache. */
    void refreshFlameImage();

    void setLayerVisibleButton(boolean pSelected);

    void updateLayerDensityControl(Layer pLayer);

    void updateLayerWeightControl(Layer pLayer);

    List<RGBColor> paletteKeyFrames();

    /** Row count source for the palette table (the random-points field). */
    int paletteRowCount();

    boolean paletteFadeSelected();

    boolean paletteUniformWidthSelected();

    void setLastGradient(RGBPalette pPalette);

    void refreshPaletteUI(RGBPalette pPalette);

    /** Re-install the palette colors model mid-edit, as the original body did. */
    void rebuildPaletteColorsTable();

    void setLayerPalette(Layer pLayer, RGBPalette pPalette);

    int selectedTransformationRow();

    boolean xaosViewAsTo();

    void relWeightsTableClicked();
  }

  // ---- transformations table ----

  private static final int TRAFO_COL_TRANSFORM = 0;
  private static final int TRAFO_COL_VARIATIONS = 1;
  private static final int TRAFO_COL_WEIGHT = 2;

  /** Weight is editable for plain and background transforms, not finals. */
  static boolean isValidRowIndexForWeight(Layer pLayer, int pRow) {
    return (pRow < pLayer.getXForms().size()) ||
        (pRow >= pLayer.getXForms().size() + pLayer.getFinalXForms().size()
            && pRow < pLayer.getXForms().size() + pLayer.getFinalXForms().size() + pLayer.getBGXForms().size());
  }

  /**
   * Row -> transform across the plain/final/background concatenation. The
   * second overload matches the ORIGINAL quirks per call site: getValueAt
   * resolves finals correctly, while setValueAt only ever handles editable
   * rows (plain or background) and maps everything else to background —
   * preserved so edits land where they always did.
   */
  static XForm xFormAt(Layer pLayer, int pRow) {
    int x = pLayer.getXForms().size();
    int f = pLayer.getFinalXForms().size();
    return pRow < x ? pLayer.getXForms().get(pRow) :
        pRow >= x && pRow < x + f ? pLayer.getFinalXForms().get(pRow - x) :
            pLayer.getBGXForms().get(pRow - x - f);
  }

  private static XForm xFormAtForWrite(Layer pLayer, int pRow) {
    int x = pLayer.getXForms().size();
    int f = pLayer.getFinalXForms().size();
    return pRow < x ? pLayer.getXForms().get(pRow) : pLayer.getBGXForms().get(pRow - x - f);
  }

  static String transformRowCaption(Layer pLayer, int pRow) {
    int x = pLayer.getXForms().size();
    int f = pLayer.getFinalXForms().size();
    return pRow < x ? "Transf" + (pRow + 1) :
        pRow >= x && pRow < x + f ? "Final" + (pRow - x + 1) :
            "Backgr" + (pRow - x - f + 1);
  }

  public static DefaultTableModel transformationsTable(final Hooks h) {
    return new DefaultTableModel() {
      private static final long serialVersionUID = 1L;

      @Override
      public int getRowCount() {
        Layer layer = h.currentLayer();
        return layer != null ? layer.getXForms().size() + layer.getFinalXForms().size() + layer.getBGXForms().size() : 0;
      }

      @Override
      public int getColumnCount() {
        return 3;
      }

      @Override
      public String getColumnName(int columnIndex) {
        switch (columnIndex) {
          case TRAFO_COL_TRANSFORM:
            return "Transf";
          case TRAFO_COL_VARIATIONS:
            return "Variations/Name";
          case TRAFO_COL_WEIGHT:
            return "Weight";
        }
        return null;
      }

      @Override
      public Object getValueAt(int rowIndex, int columnIndex) {
        if (h.currentFlame() != null) {
          XForm xForm = xFormAt(h.currentLayer(), rowIndex);
          if (xForm.getColorType() == ColorType.UNSET) {
            xForm.setColorType(rowIndex < h.currentLayer().getXForms().size() ? ColorType.DIFFUSION : ColorType.NONE);
          }
          switch (columnIndex) {
            case TRAFO_COL_TRANSFORM:
              return transformRowCaption(h.currentLayer(), rowIndex);
            case TRAFO_COL_VARIATIONS:
              return h.xFormCaption(xForm);
            case TRAFO_COL_WEIGHT:
              return isValidRowIndexForWeight(h.currentLayer(), rowIndex) ? h.evaluatedWeight(xForm) : "";
          }
        }
        return null;
      }

      @Override
      public boolean isCellEditable(int row, int column) {
        return column == TRAFO_COL_WEIGHT;
      }

      @Override
      public void setValueAt(Object aValue, int row, int column) {
        Layer layer = h.currentLayer();
        if (layer != null && column == TRAFO_COL_WEIGHT && isValidRowIndexForWeight(layer, row)) {
          XForm xForm = xFormAtForWrite(layer, row);
          String valStr = (String) aValue;
          if (valStr == null || valStr.length() == 0) {
            valStr = "0";
          }
          h.saveUndoPoint();
          xForm.setWeight(Tools.stringToDouble(valStr));
          h.refreshXFormUI(xForm);
          h.refreshFlameImage();
        }
        super.setValueAt(aValue, row, column);
      }
    };
  }

  // ---- layers table ----

  private static final int LAYER_COL_LAYER = 0;
  private static final int LAYER_COL_CAPTION = 1;
  private static final int LAYER_COL_VISIBLE = 2;
  private static final int LAYER_COL_DENSITY = 3;
  private static final int LAYER_COL_WEIGHT = 4;

  public static DefaultTableModel layersTable(final Hooks h) {
    return new DefaultTableModel() {
      private static final long serialVersionUID = 1L;

      @Override
      public int getRowCount() {
        return h.currentFlame() != null ? h.currentFlame().getLayers().size() : 0;
      }

      @Override
      public int getColumnCount() {
        return 5;
      }

      @Override
      public String getColumnName(int columnIndex) {
        switch (columnIndex) {
          case LAYER_COL_LAYER:
            return "Layer";
          case LAYER_COL_CAPTION:
            return "Caption";
          case LAYER_COL_VISIBLE:
            return "Visible";
          case LAYER_COL_DENSITY:
            return "Density";
          case LAYER_COL_WEIGHT:
            return "Weight";
        }
        return null;
      }

      @Override
      public Object getValueAt(int rowIndex, int columnIndex) {
        if (h.currentFlame() != null) {
          Layer layer = h.currentFlame().getLayers().get(rowIndex);
          // NOTE: the null-layer cases deliberately fall through to the next
          // label exactly as the original switch did.
          switch (columnIndex) {
            case LAYER_COL_LAYER:
              return "Layer" + String.valueOf(rowIndex + 1);
            case LAYER_COL_CAPTION:
              if (layer != null) {
                return layer.getName();
              }
            case LAYER_COL_VISIBLE:
              if (layer != null) {
                return layer.isVisible() ? "1" : "0";
              }
            case LAYER_COL_DENSITY:
              if (layer != null) {
                return Tools.doubleToString(layer.getDensity());
              }
            case LAYER_COL_WEIGHT:
              if (layer != null) {
                return Tools.doubleToString(layer.getWeight());
              }
          }
        }
        return null;
      }

      @Override
      public boolean isCellEditable(int row, int column) {
        return column == LAYER_COL_CAPTION || column == LAYER_COL_VISIBLE || column == LAYER_COL_DENSITY || column == LAYER_COL_WEIGHT;
      }

      @Override
      public void setValueAt(Object aValue, int row, int column) {
        // Quirk preserved: edits land on the CURRENT layer, not the row's.
        Layer layer = h.currentLayer();
        if (layer != null) {
          switch (column) {
            case LAYER_COL_CAPTION:
              h.saveUndoPoint();
              layer.setName((String) aValue);
              break;
            case LAYER_COL_VISIBLE:
              h.saveUndoPoint();
              layer.setVisible("1".equals(aValue));
              h.setLayerVisibleButton(layer.isVisible());
              h.refreshFlameImage();
              break;
            case LAYER_COL_DENSITY:
              h.saveUndoPoint();
              layer.setDensity(Tools.limitValue(Tools.stringToDouble((String) aValue), 0.0, 1.0));
              h.updateLayerDensityControl(layer);
              break;
            case LAYER_COL_WEIGHT:
              h.saveUndoPoint();
              layer.setWeight(Tools.stringToDouble((String) aValue));
              h.updateLayerWeightControl(layer);
              break;
            default: // nothing to do
              break;
          }
        }
        super.setValueAt(aValue, row, column);
      }
    };
  }

  // ---- palette colors table ----

  private static final int PAL_COL_COLOR = 0;
  private static final int PAL_COL_RED = 1;
  private static final int PAL_COL_GREEN = 2;
  private static final int PAL_COL_BLUE = 3;

  public static DefaultTableModel paletteColorsTable(final Hooks h) {
    return new DefaultTableModel() {
      private static final long serialVersionUID = 1L;

      @Override
      public int getRowCount() {
        return h.paletteRowCount();
      }

      @Override
      public int getColumnCount() {
        return 4;
      }

      @Override
      public String getColumnName(int columnIndex) {
        switch (columnIndex) {
          case PAL_COL_COLOR:
            return "Color";
          case PAL_COL_RED:
            return "Red";
          case PAL_COL_GREEN:
            return "Green";
          case PAL_COL_BLUE:
            return "Blue";
        }
        return null;
      }

      @Override
      public Object getValueAt(int rowIndex, int columnIndex) {
        List<RGBColor> keyFrames = h.paletteKeyFrames();
        if (keyFrames != null && keyFrames.size() > rowIndex) {
          switch (columnIndex) {
            case PAL_COL_COLOR:
              return String.valueOf(rowIndex + 1);
            case PAL_COL_RED:
              return String.valueOf(keyFrames.get(rowIndex).getRed());
            case PAL_COL_GREEN:
              return String.valueOf(keyFrames.get(rowIndex).getGreen());
            case PAL_COL_BLUE:
              return String.valueOf(keyFrames.get(rowIndex).getBlue());
          }
        }
        return null;
      }

      @Override
      public boolean isCellEditable(int row, int column) {
        return column == PAL_COL_RED || column == PAL_COL_GREEN || column == PAL_COL_BLUE;
      }

      @Override
      public void setValueAt(Object aValue, int row, int column) {
        List<RGBColor> keyFrames = h.paletteKeyFrames();
        if (h.currentFlame() != null && keyFrames != null && keyFrames.size() > row) {
          String valStr = (String) aValue;
          if (valStr == null || valStr.length() == 0) {
            valStr = "0";
          }
          switch (column) {
            case PAL_COL_RED:
              keyFrames.get(row).setRed(Tools.limitColor(Tools.stringToInt(valStr)));
              break;
            case PAL_COL_GREEN:
              keyFrames.get(row).setGreen(Tools.limitColor(Tools.stringToInt(valStr)));
              break;
            case PAL_COL_BLUE:
              keyFrames.get(row).setBlue(Tools.limitColor(Tools.stringToInt(valStr)));
              break;
            default: // nothing to do
              break;
          }
          h.rebuildPaletteColorsTable();
          RGBPalette palette = RandomGradientGenerator.generatePalette(keyFrames, h.paletteFadeSelected(), h.paletteUniformWidthSelected());
          h.saveUndoPoint();
          h.setLayerPalette(h.currentLayer(), palette);
          h.setLastGradient(palette);
          h.refreshPaletteUI(palette);
          h.refreshFlameImage();
        }
        super.setValueAt(aValue, row, column);
      }
    };
  }

  // ---- relative weights (xaos) table ----

  private static final int REL_COL_TRANSFORM = 0;
  private static final int REL_COL_WEIGHT = 1;
  private static final int REL_COL_FROM = 2;
  private static final int REL_COL_TO = 3;

  public static DefaultTableModel relWeightsTable(final Hooks h) {
    return new DefaultTableModel() {
      private static final long serialVersionUID = 1L;

      @Override
      public int getRowCount() {
        XForm xForm = h.currentXForm();
        // Quirk preserved: no current-layer null check here (short-circuit on
        // the null xform keeps the historical behavior intact).
        return xForm != null && (h.currentLayer().getFinalXForms().indexOf(xForm) < 0) && (h.currentLayer().getBGXForms().indexOf(xForm) < 0) ? h.currentLayer().getXForms().size() : 0;
      }

      @Override
      public int getColumnCount() {
        return 4;
      }

      @Override
      public String getColumnName(int columnIndex) {
        switch (columnIndex) {
          case REL_COL_TRANSFORM:
            return h.xaosViewAsTo() ? "A to B" : "B from A";
          case REL_COL_WEIGHT:
            return "Weight";
          case REL_COL_FROM:
            return "From";
          case REL_COL_TO:
            return "To";
        }
        return null;
      }

      @Override
      public Object getValueAt(int rowIndex, int columnIndex) {
        int transformIndex = h.selectedTransformationRow();
        Layer layer = h.currentLayer();
        if (layer != null && transformIndex >= 0 && transformIndex < layer.getXForms().size()) {
          if (h.xaosViewAsTo()) {
            switch (columnIndex) {
              case REL_COL_TRANSFORM:
                return String.valueOf(transformIndex + 1) + " to " + String.valueOf(rowIndex + 1);
              case REL_COL_WEIGHT:
                return Tools.doubleToString(layer.getXForms().get(transformIndex).getModifiedWeights()[rowIndex]);
              case REL_COL_FROM:
                return h.xFormCaption(layer.getXForms().get(transformIndex));
              case REL_COL_TO:
                return h.xFormCaption(layer.getXForms().get(rowIndex));
            }
          }
          else {
            switch (columnIndex) {
              case REL_COL_TRANSFORM:
                return String.valueOf(transformIndex + 1) + " from " + String.valueOf(rowIndex + 1);
              case REL_COL_WEIGHT:
                return Tools.doubleToString(layer.getXForms().get(rowIndex).getModifiedWeights()[transformIndex]);
              case REL_COL_FROM:
                return h.xFormCaption(layer.getXForms().get(rowIndex));
              case REL_COL_TO:
                return h.xFormCaption(layer.getXForms().get(transformIndex));
            }
          }
        }
        return null;
      }

      @Override
      public boolean isCellEditable(int row, int column) {
        return column == REL_COL_WEIGHT;
      }

      @Override
      public void setValueAt(Object aValue, int row, int column) {
        XForm xForm = h.currentXForm();
        if (h.currentFlame() != null && column == REL_COL_WEIGHT && xForm != null) {
          String valStr = (String) aValue;
          if (valStr == null || valStr.length() == 0) {
            valStr = "0";
          }
          h.saveUndoPoint();
          xForm.getModifiedWeights()[row] = Tools.stringToDouble(valStr);
          h.relWeightsTableClicked();
          h.refreshFlameImage();
        }
        super.setValueAt(aValue, row, column);
      }
    };
  }
}
