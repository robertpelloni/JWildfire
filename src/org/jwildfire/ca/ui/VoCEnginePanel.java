package org.jwildfire.ca.ui;

import org.jwildfire.ca.CyclicCAEngine;
import org.jwildfire.ca.ElementaryCAEngine;
import org.jwildfire.ca.GrayScottEngine;
import org.jwildfire.ca.HodgepodgeEngine;
import org.jwildfire.ca.abm.BoidEngine;
import org.jwildfire.ca.abm.ParticleLifeEngine;
import org.jwildfire.ca.abm.ParticleLifeGpu;
import org.jwildfire.ca.abm.PhysarumEngine;
import org.jwildfire.ca.export.ObjGeometry;
import org.jwildfire.ca.export.VoCObjExporter;
import org.jwildfire.ca.fluid.LatticeBoltzmannEngine;
import org.jwildfire.ca.fluid.LatticeBoltzmann3DEngine;
import org.jwildfire.ca.fluid.LatticeBoltzmann3DGpu;
import org.jwildfire.ca.export.WebmEncoder;
import org.jwildfire.ca.fluid.LatticeBoltzmannGpu;
import org.jwildfire.ca.fluid.SphFluidEngine;
import org.jwildfire.ca.fluid.SphGpu;
import org.jwildfire.ca.ui.VoCEngineAdapters.AttractorAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.BoidsAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.FluidAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.Grid3DSliceAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.GridCAAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.PhysarumAdapter;
import org.jwildfire.ca.ui.VoCEngineAdapters.VoCEngineAdapter;
import org.jwildfire.ca.math.LorenzAttractorEngine;
import org.jwildfire.ca.math.RosslerAttractorEngine;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JToggleButton;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.ActionListener;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * Interactive control surface for every VoC engine in {@code org.jwildfire.ca}.
 *
 * Why this shape: Section 5 of the workspace directive requires every backend
 * feature to have explicit interactive forms with labels, descriptions and
 * tooltips. Rather than hand-authoring 12 bespoke panels (which drift apart the
 * moment an engine gains a knob), each engine declares a list of {@link Param}
 * descriptors and the form is generated uniformly, so every engine gets the same
 * labeled/tooltipped treatment for free and new engines only add data rows.
 */
public class VoCEnginePanel extends JPanel {

  private static final int PREVIEW = 480;
  private static final int DEFAULT_GRID = 120;

  /** One labeled, tooltip-described engine knob bound to a typed apply callback. */
  private static final class Param {
    final String label;
    final String tooltip;
    final int min;
    final int max;
    final int step;
    int value;
    final Consumer<Integer> apply;

    Param(String label, String tooltip, int min, int max, int step, int value, Consumer<Integer> apply) {
      this.label = label;
      this.tooltip = tooltip;
      this.min = min;
      this.max = max;
      this.step = step;
      this.value = value;
      this.apply = apply;
    }
  }

  /** Registry row: engine label, grouped category, and its live parameter set. */
  private static final class EngineEntry {
    final String label;
    final String category;
    final String description;
    final VoCEngineAdapter adapter;
    final List<Param> params = new ArrayList<>();

    EngineEntry(String label, String category, String description, VoCEngineAdapter adapter) {
      this.label = label;
      this.category = category;
      this.description = description;
      this.adapter = adapter;
    }

    @Override
    public String toString() {
      return category + " \u203A " + label;
    }
  }

  private final JComboBox<EngineEntry> engineCmb = new JComboBox<>();
  private final JPanel paramsPanel = new JPanel(new GridBagLayout());
  private final JLabel descriptionLbl = new JLabel();
  private final PreviewPanel preview = new PreviewPanel();
  private final JToggleButton runBtn = new JToggleButton("Run");
  private final Timer timer;

  private int gridSize = DEFAULT_GRID;
  private EngineEntry current;

  private final JToggleButton heatmapBtn = new JToggleButton("False-color field");
  private final JToggleButton metricsBtn = new JToggleButton("Metrics");
  private final JToggleButton audioBtn = new JToggleButton("Audio-reactive");
  private final JToggleButton gpuBtn = new JToggleButton("GPU accel");
  /** Engine currently holding the GPU seam open (null = CPU path). */
  private Object gpuEngine;
  private AudioReactiveBinding audioBinding;
  private AudioCaptureSpectrumSource audioSource;

  public VoCEnginePanel() {
    setLayout(new BorderLayout(8, 8));
    setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

    // ~30 fps sim loop; each tick is one engine generation so speed is resolution
    // independent and the Step button stays meaningful while running. Built before
    // the buttons because their listeners reference the timer (blank-final DA rules).
    timer = new Timer(33, e -> {
      if (current != null) {
        // Audio-reactive: push band-driven param values before the sim step.
        if (audioBtn.isSelected() && audioBinding != null && audioSource != null) {
          int[] vals = audioBinding.update(audioSource);
          for (int i = 0; i < vals.length && i < current.params.size(); i++) {
            Param p = current.params.get(i);
            p.value = vals[i];
            p.apply.accept(vals[i]);
          }
        }
        current.adapter.tick();
        preview.repaint();
      }
    });

    for (EngineEntry e : buildRegistry()) {
      engineCmb.addItem(e);
    }
    engineCmb.setRenderer(new DefaultListCellRenderer() {
      @Override
      public java.awt.Component getListCellRendererComponent(JList<?> list, Object value, int index,
          boolean isSelected, boolean cellHasFocus) {
        // Category prefix in the popup; bare label once selected keeps the form compact.
        super.getListCellRendererComponent(list,
            index >= 0 ? value : (value instanceof EngineEntry ? ((EngineEntry) value).label : value),
            index, isSelected, cellHasFocus);
        return this;
      }
    });
    engineCmb.setToolTipText("Pick a VoC engine to simulate. Entries are grouped by family: cellular automata, agents, fluid, attractors.");
    engineCmb.addActionListener(e -> selectEngine((EngineEntry) engineCmb.getSelectedItem()));

    descriptionLbl.setVerticalAlignment(JLabel.TOP);

    JPanel left = new JPanel();
    left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
    left.setPreferredSize(new Dimension(300, PREVIEW));
    JPanel picker = new JPanel(new BorderLayout(4, 4));
    picker.add(new JLabel("Engine:"), BorderLayout.WEST);
    picker.add(engineCmb, BorderLayout.CENTER);
    picker.setAlignmentX(LEFT_ALIGNMENT);
    left.add(picker);
    left.add(Box.createVerticalStrut(6));
    descriptionLbl.setAlignmentX(LEFT_ALIGNMENT);
    left.add(descriptionLbl);
    left.add(Box.createVerticalStrut(6));
    paramsPanel.setAlignmentX(LEFT_ALIGNMENT);
    left.add(paramsPanel);
    left.add(Box.createVerticalGlue());

    JPanel controls = new JPanel();
    controls.setAlignmentX(LEFT_ALIGNMENT);
    runBtn.setToolTipText("Start/stop the simulation loop. When stopped, Step advances a single generation.");
    runBtn.addActionListener(e -> {
      if (runBtn.isSelected()) {
        timer.start();
      }
      else {
        timer.stop();
      }
    });
    JButton stepBtn = new JButton("Step");
    stepBtn.setToolTipText("Advance exactly one generation and repaint the preview.");
    stepBtn.addActionListener(e -> {
      current.adapter.tick();
      preview.repaint();
    });
    JButton randomBtn = new JButton("Randomize");
    randomBtn.setToolTipText("Re-seed the engine state in place (no parameter changes).");
    randomBtn.addActionListener(e -> {
      current.adapter.randomize();
      preview.repaint();
    });
    controls.add(runBtn);
    controls.add(stepBtn);
    controls.add(randomBtn);
    heatmapBtn.setToolTipText("Render the engine's scalar field (fluid density, chemical concentration, agent trails) as a false-color heatmap instead of the plain state encoding.");
    heatmapBtn.addActionListener(e -> {
      if (current != null && current.adapter instanceof FieldView) {
        ((FieldView) current.adapter).setHeatmap(heatmapBtn.isSelected());
        preview.repaint();
      }
      else {
        heatmapBtn.setSelected(false);
      }
    });
    controls.add(heatmapBtn);
    metricsBtn.setToolTipText("Overlay live fluid metrics (mean/max speed, mid-channel throughput) on the preview. Fluid engines only.");
    metricsBtn.addActionListener(e -> preview.repaint());
    controls.add(metricsBtn);
    audioBtn.setToolTipText("Drive the first three parameters from live audio (bass/mid/treble bands). Starts microphone capture when enabled.");
    audioBtn.addActionListener(e -> {
      if (audioBtn.isSelected()) {
        if (current == null || current.params.isEmpty()) {
          audioBtn.setSelected(false);
          return;
        }
        try {
          audioSource = new AudioCaptureSpectrumSource();
          audioSource.start();
          audioBinding = buildAudioBinding(current);
        } catch (Exception ex) {
          audioSource = null;
          audioBinding = null;
          audioBtn.setSelected(false);
          JOptionPane.showMessageDialog(this, "Audio capture unavailable: " + ex.getMessage(),
              "Audio-reactive", JOptionPane.WARNING_MESSAGE);
        }
      } else {
        if (audioSource != null) {
          audioSource.stop();
          audioSource = null;
        }
        audioBinding = null;
      }
    });
    controls.add(audioBtn);
    gpuBtn.setToolTipText("Offload the heavy per-step compute to the GPU via OpenCL (Particle Life pairwise forces, Lattice Boltzmann stream+collide (2D and 3D D3Q19), or SPH density/force/integrate, opt-in). Availability is probed in an isolated process - without working OpenCL it stays off and the CPU path runs unchanged. Resets when you switch engines.");
    gpuBtn.addActionListener(e -> {
      Object backend = current == null ? null : current.adapter.backend();
      if (!(backend instanceof ParticleLifeEngine) && !(backend instanceof LatticeBoltzmannEngine)
          && !(backend instanceof LatticeBoltzmann3DEngine)
          && !(backend instanceof SphFluidEngine)) {
        gpuBtn.setSelected(false);
        return;
      }
      if (gpuBtn.isSelected()) {
        String failure = enableGpu(backend);
        if (failure != null) {
          // Request was not granted: flip back and explain, same contract
          // as the audio-reactive toggle on capture failure.
          gpuBtn.setSelected(false);
          JOptionPane.showMessageDialog(this, failure,
              "GPU accel", JOptionPane.WARNING_MESSAGE);
        }
      } else {
        releaseGpu();
      }
    });
    controls.add(gpuBtn);

    // Timeline recorder: N engine steps -> numbered PNGs + animated GIF.
    // Runs on a worker thread with the preview timer paused (same rule as
    // Param search: two threads stepping one engine is soup), and leaves the
    // engine on the final recorded state by design.
    JButton recordBtn = new JButton("Record frames...");
    recordBtn.setToolTipText("Render the engine's evolution to numbered PNG frames plus an animated GIF (steps and frame stride configurable). The PNGs drop straight into ffmpeg/video tools for WebM; the GIF is the instant playable preview.");
    recordBtn.addActionListener(e -> {
      if (current == null) {
        return;
      }
      JSpinner stepsSp = new JSpinner(new SpinnerNumberModel(300, 1, 100000, 10));
      JSpinner strideSp = new JSpinner(new SpinnerNumberModel(5, 1, 10000, 1));
      JCheckBox gifChk = new JCheckBox("Also write animated GIF", true);
      JPanel form = new JPanel(new GridLayout(0, 2, 6, 6));
      form.add(new JLabel("Steps:"));
      form.add(stepsSp);
      form.add(new JLabel("Frame stride (1 = every step):"));
      form.add(strideSp);
      form.add(new JLabel(""));
      form.add(gifChk);
      if (JOptionPane.showConfirmDialog(this, form, "Record engine timeline",
          JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
        return;
      }
      JFileChooser chooser = new JFileChooser();
      chooser.setDialogTitle("Choose the frame output folder");
      chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
      if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      final File outDir = chooser.getSelectedFile();
      final int steps = (Integer) stepsSp.getValue();
      final int stride = (Integer) strideSp.getValue();
      final boolean gif = gifChk.isSelected();
      final EngineEntry entry = current;
      final int side = (int) Math.sqrt(entry.adapter.getArgb().length);
      final String base = currentEngineLabel().replaceAll("[^A-Za-z0-9_-]", "_");
      final boolean wasRunning = timer.isRunning();
      timer.stop();
      recordBtn.setEnabled(false);
      new Thread(() -> {
        try {
          int frames = EngineTimelineRecorder.record(
              entry.adapter, side, side, steps, stride, outDir, base, gif);
          SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
              "Wrote " + frames + " frames to " + outDir.getAbsolutePath(),
              "Record engine timeline", JOptionPane.INFORMATION_MESSAGE));
        } catch (IOException ex) {
          SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
              "Recording failed: " + ex.getMessage(),
              "Record engine timeline", JOptionPane.WARNING_MESSAGE));
        } finally {
          SwingUtilities.invokeLater(() -> {
            recordBtn.setEnabled(true);
            if (wasRunning) {
              timer.start();
            }
          });
        }
      }, "voc-timeline-recorder").start();
    });
    controls.add(recordBtn);

    // WebM export: encode a recorded numbered frame sequence to one VP9
    // video via the ffmpeg wrapper. Availability is probed first (honest
    // denial dialog; GIF remains the no-dependency fallback), and the encode
    // runs on a worker thread - ffmpeg on a large sequence is not a UI-thread
    // job. A failed encode never leaves a plausible-looking .webm behind.
    JButton exportWebmBtn = new JButton("Export WebM...");
    exportWebmBtn.setToolTipText("Encode numbered PNG frames (as written by Record frames...) into one WebM (VP9) video using ffmpeg. Requires ffmpeg on PATH - checked on use; without it you get a named diagnostic instead of a broken file. The GIF written at record time stays the no-dependency fallback.");
    exportWebmBtn.addActionListener(e -> {
      String denial = WebmEncoder.availabilityMessage();
      if (denial != null) {
        JOptionPane.showMessageDialog(this, denial, "Export WebM", JOptionPane.WARNING_MESSAGE);
        return;
      }
      JFileChooser dirChooser = new JFileChooser();
      dirChooser.setDialogTitle("Choose folder with numbered frames (name_0000.png, name_0001.png, ...)");
      dirChooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
      if (dirChooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      final File framesDir = dirChooser.getSelectedFile();
      String baseInput = JOptionPane.showInputDialog(this,
          "Frame name prefix (the part before _0000.png):", "Export WebM",
          JOptionPane.QUESTION_MESSAGE);
      if (baseInput == null || baseInput.isBlank()) {
        return;
      }
      String fpsInput = JOptionPane.showInputDialog(this,
          "Frames per second:", "30", JOptionPane.QUESTION_MESSAGE);
      if (fpsInput == null || fpsInput.isBlank()) {
        return;
      }
      final double fps;
      try {
        fps = Double.parseDouble(fpsInput.trim());
        if (!(fps > 0)) {
          throw new NumberFormatException("not positive");
        }
      } catch (NumberFormatException ex) {
        JOptionPane.showMessageDialog(this, "fps must be a positive number.",
            "Export WebM", JOptionPane.WARNING_MESSAGE);
        return;
      }
      JFileChooser outChooser = new JFileChooser();
      outChooser.setDialogTitle("Choose output .webm file");
      outChooser.setSelectedFile(new File(framesDir, baseInput.trim() + ".webm"));
      if (outChooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      final String base = baseInput.trim();
      final File outFile = outChooser.getSelectedFile();
      exportWebmBtn.setEnabled(false);
      new Thread(() -> {
        try {
          new WebmEncoder().encode(framesDir, base, fps, outFile);
          SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
              "Wrote " + outFile.getName() + " (" + outFile.length() + " bytes).",
              "Export WebM", JOptionPane.INFORMATION_MESSAGE));
        } catch (IOException | RuntimeException ex) {
          SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
              "WebM export failed: " + ex.getMessage(),
              "Export WebM", JOptionPane.WARNING_MESSAGE));
        } finally {
          SwingUtilities.invokeLater(() -> exportWebmBtn.setEnabled(true));
        }
      }, "voc-webm-export").start();
    });
    controls.add(exportWebmBtn);

    // Param search: random-restart sweeps ranking engine states by edge
    // density (the ParamSearch core is headless; this button drives it).
    JButton paramSearchBtn = new JButton("Param search");
    paramSearchBtn.setToolTipText("Sweep random parameter sets and show the top-N most interesting states (edge-density fitness). Apply one to keep it.");
    paramSearchBtn.addActionListener(e -> {
      if (current == null || current.params.isEmpty()) {
        JOptionPane.showMessageDialog(this, "This engine has no parameters to search.",
            "Param search", JOptionPane.INFORMATION_MESSAGE);
        return;
      }
      int n = current.params.size();
      int[] min = new int[n];
      int[] max = new int[n];
      for (int i = 0; i < n; i++) {
        min[i] = current.params.get(i).min;
        max[i] = current.params.get(i).max;
      }
      EngineEntry entry = current;
      final int side = (int) Math.sqrt(entry.adapter.getArgb().length);
      // Pause the preview timer while searching: the sweep mutates the same
      // engine the timer ticks, and two threads stepping one engine is soup.
      final boolean wasRunning = timer.isRunning();
      timer.stop();
      paramSearchBtn.setEnabled(false);
      new Thread(() -> {
        List<ParamSearch.Candidate> results;
        try {
          ParamSearch.Probe probe = new ParamSearch.Probe() {
            @Override public void setParams(int[] values) {
              for (int i = 0; i < values.length; i++) {
                entry.params.get(i).value = values[i];
              }
              for (int i = 0; i < values.length; i++) {
                entry.params.get(i).apply.accept(values[i]);
              }
            }
            @Override public void reseed() {
              entry.adapter.randomize();
            }
            @Override public void step(int steps) {
              for (int s = 0; s < steps; s++) {
                entry.adapter.tick();
              }
            }
            @Override public int[] getArgb() {
              return entry.adapter.getArgb();
            }
            @Override public int width() {
              return side;
            }
            @Override public int height() {
              return side;
            }
          };
          results = ParamSearch.search(probe, min, max, 16, 40, 6, System.nanoTime());
        } catch (RuntimeException ex) {
          results = new ArrayList<>();
        }
        final List<ParamSearch.Candidate> done = results;
        javax.swing.SwingUtilities.invokeLater(() -> {
          paramSearchBtn.setEnabled(true);
          if (wasRunning) {
            timer.start();
          }
          if (done.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Search produced no results.",
                "Param search", JOptionPane.WARNING_MESSAGE);
            return;
          }
          javax.swing.JDialog dlg = new javax.swing.JDialog((java.awt.Frame) null, "Param search results", true);
          javax.swing.JPanel rows = new javax.swing.JPanel();
          rows.setLayout(new javax.swing.BoxLayout(rows, javax.swing.BoxLayout.Y_AXIS));
          for (ParamSearch.Candidate c : done) {
            javax.swing.JPanel row = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT));
            javax.swing.JPanel thumb = new javax.swing.JPanel() {
              @Override
              protected void paintComponent(java.awt.Graphics g) {
                super.paintComponent(g);
                java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(
                    c.width, c.height, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                bi.setRGB(0, 0, c.width, c.height, c.argb, 0, c.width);
                g.drawImage(bi, 0, 0, 96, 72, null);
              }
            };
            thumb.setPreferredSize(new java.awt.Dimension(96, 72));
            row.add(thumb);
            row.add(new JLabel(String.format("score %.1f", c.score)));
            JButton applyBtn = new JButton("Apply");
            applyBtn.setToolTipText("Push this candidate's parameter values into the engine.");
            applyBtn.addActionListener(ev -> {
              for (int i = 0; i < c.params.length; i++) {
                Param p = entry.params.get(i);
                p.value = Math.max(p.min, Math.min(p.max, c.params[i]));
                p.apply.accept(p.value);
              }
              dlg.dispose();
            });
            row.add(applyBtn);
            rows.add(row);
          }
          dlg.setContentPane(new javax.swing.JScrollPane(rows));
          dlg.setSize(360, 120 + done.size() * 84);
          dlg.setLocationRelativeTo(this);
          dlg.setVisible(true);
        });
      }, "param-search").start();
    });
    controls.add(paramSearchBtn);

    // Share code: compact URL-safe serialization of engine + params (ParamShare
    // core is headless; these two buttons drive it).
    JButton shareCodeBtn = new JButton("Share code");
    shareCodeBtn.setToolTipText("Serialize the current engine and parameter values into a compact URL-safe code (copyable).");
    shareCodeBtn.addActionListener(e -> {
      if (current == null) {
        return;
      }
      int[] values = new int[current.params.size()];
      for (int i = 0; i < values.length; i++) {
        values[i] = current.params.get(i).value;
      }
      String code = ParamShare.encode(current.label, values);
      javax.swing.JTextField codeField = new javax.swing.JTextField(code);
      codeField.setEditable(false);
      codeField.selectAll();
      int choice = JOptionPane.showConfirmDialog(this, codeField, "Share code",
          JOptionPane.OK_CANCEL_OPTION, JOptionPane.INFORMATION_MESSAGE);
      if (choice == JOptionPane.OK_OPTION) {
        try {
          java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
              .setContents(new java.awt.datatransfer.StringSelection(code), null);
        } catch (RuntimeException ex) {
          // clipboard unavailable (headless/remote) - the dialog text is selectable
        }
      }
    });
    JButton loadCodeBtn = new JButton("Load code");
    loadCodeBtn.setToolTipText("Apply a share code: switches to its engine and applies its parameter values (clamped).");
    loadCodeBtn.addActionListener(e -> {
      String code = JOptionPane.showInputDialog(this, "Paste a share code:", "Load code",
          JOptionPane.QUESTION_MESSAGE);
      if (code == null || code.trim().isEmpty()) {
        return;
      }
      ParamShare.Decoded decoded;
      try {
        decoded = ParamShare.decode(code);
      } catch (IllegalArgumentException ex) {
        JOptionPane.showMessageDialog(this, ex.getMessage(), "Load code", JOptionPane.WARNING_MESSAGE);
        return;
      }
      EngineEntry target = null;
      for (int i = 0; i < engineCmb.getItemCount(); i++) {
        if (engineCmb.getItemAt(i).label.equals(decoded.engineLabel)) {
          target = engineCmb.getItemAt(i);
          break;
        }
      }
      if (target == null) {
        JOptionPane.showMessageDialog(this, "Code does not name a known engine.",
            "Load code", JOptionPane.WARNING_MESSAGE);
        return;
      }
      // Same grace as presets: missing values keep defaults, extras ignored,
      // every value clamped into its row's legal range before applying.
      for (int i = 0; i < target.params.size(); i++) {
        if (i >= decoded.values.length) {
          break;
        }
        Param p = target.params.get(i);
        p.value = Math.max(p.min, Math.min(p.max, decoded.values[i]));
        p.apply.accept(p.value);
      }
      engineCmb.setSelectedItem(target);
      selectEngine(target);
      preview.repaint();
    });
    controls.add(shareCodeBtn);
    controls.add(loadCodeBtn);

    // Presets persist engine + knob values as .properties: plain-text, diffable,
    // and loadable without any schema migration (unknown keys are simply ignored).
    JButton savePresetBtn = new JButton("Save preset");
    savePresetBtn.setToolTipText("Save the current engine and all parameter values to a preset file.");
    savePresetBtn.addActionListener(e -> {
      JFileChooser fc = new JFileChooser();
      fc.setDialogTitle("Save VoC Engine Lab preset");
      if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      try (FileOutputStream out = new FileOutputStream(fc.getSelectedFile())) {
        exportCurrentPreset().store(out, "VoC Engine Lab preset");
      } catch (IOException ex) {
        JOptionPane.showMessageDialog(this, "Could not save preset: " + ex.getMessage(),
            "Save preset", JOptionPane.ERROR_MESSAGE);
      }
    });
    JButton loadPresetBtn = new JButton("Load preset");
    loadPresetBtn.setToolTipText("Load a preset file: switches to its engine and applies its parameter values.");
    loadPresetBtn.addActionListener(e -> {
      JFileChooser fc = new JFileChooser();
      fc.setDialogTitle("Load VoC Engine Lab preset");
      // Open at the shipped curated presets/ when it exists (working-dir
      // relative — the repo root when launched normally), else the home dir.
      java.io.File presetsDir = new java.io.File("presets");
      if (presetsDir.isDirectory()) {
        fc.setCurrentDirectory(presetsDir);
      }
      if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      Properties props = new Properties();
      try (FileInputStream in = new FileInputStream(fc.getSelectedFile())) {
        props.load(in);
      } catch (IOException ex) {
        JOptionPane.showMessageDialog(this, "Could not read preset: " + ex.getMessage(),
            "Load preset", JOptionPane.ERROR_MESSAGE);
        return;
      }
      if (!applyPreset(props)) {
        JOptionPane.showMessageDialog(this, "Preset does not name a known engine.",
            "Load preset", JOptionPane.WARNING_MESSAGE);
      }
    });
    JButton exportObjBtn = new JButton("Export OBJ");
    exportObjBtn.setToolTipText("Export the current engine's state as a Wavefront OBJ + MTL pair (3D CA voxels as colored points, attractor traces as polylines).");
    exportObjBtn.addActionListener(e -> {
      ObjGeometry geo = current.adapter.exportGeometry();
      if (geo.isEmpty()) {
        JOptionPane.showMessageDialog(this, "This engine has no exportable geometry yet.",
            "Export OBJ", JOptionPane.INFORMATION_MESSAGE);
        return;
      }
      JFileChooser fc = new JFileChooser();
      fc.setDialogTitle("Export engine state as OBJ + MTL");
      if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      String path = fc.getSelectedFile().getAbsolutePath();
      String lower = path.toLowerCase(Locale.US);
      if (lower.endsWith(".obj") || lower.endsWith(".mtl")) {
        path = path.substring(0, path.lastIndexOf('.'));
      }
      try {
        VoCObjExporter.write(geo, path);
      } catch (RuntimeException ex) {
        JOptionPane.showMessageDialog(this, "Could not export OBJ: " + ex.getMessage(),
            "Export OBJ", JOptionPane.ERROR_MESSAGE);
      }
    });
    controls.add(savePresetBtn);
    controls.add(loadPresetBtn);

    // VoC-format presets (Examples/Data/*.HPM, *.BOI): the "fields that map
    // cleanly" bridge - Hodgepodge K1/K2/G and the Boids flocking knobs come
    // across with their documented integer scaling; unmapped VoC fields are
    // dropped rather than invented (see VoCPresetBridge).
    JButton vocImportBtn = new JButton("VoC import...");
    vocImportBtn.setToolTipText("Import a VoC preset file (.HPM Hodgepodge, .BOI Boids): switches engine and applies the cleanly-mapped fields.");
    vocImportBtn.addActionListener(e -> {
      JFileChooser fc = new JFileChooser();
      fc.setDialogTitle("Import VoC preset (.HPM, .BOI)");
      if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      java.io.File vocFile = fc.getSelectedFile();
      try {
        String text = new String(java.nio.file.Files.readAllBytes(vocFile.toPath()),
            java.nio.charset.StandardCharsets.UTF_8);
        java.util.Map<String, String> settings = VoCPresetBridge.parseSettings(text);
        Properties props = VoCPresetBridge.toEnginePreset(
            VoCPresetBridge.engineForFile(vocFile.getName()),
            VoCPresetBridge.fieldsForFile(vocFile.getName()), settings);
        if (!applyPreset(props)) {
          JOptionPane.showMessageDialog(this, "Preset does not name a known engine.",
              "VoC import", JOptionPane.WARNING_MESSAGE);
        }
      } catch (IOException | RuntimeException ex) {
        JOptionPane.showMessageDialog(this, "Could not import VoC preset: " + ex.getMessage(),
            "VoC import", JOptionPane.ERROR_MESSAGE);
      }
    });
    JButton vocExportBtn = new JButton("VoC export...");
    vocExportBtn.setToolTipText("Export the current engine and parameter values as a VoC preset (.HPM/.BOI - mapped fields only). Name the file with the matching extension.");
    vocExportBtn.addActionListener(e -> {
      JFileChooser fc = new JFileChooser();
      fc.setDialogTitle("Export as VoC preset (name it .HPM or .BOI)");
      if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      java.io.File vocFile = fc.getSelectedFile();
      try {
        String text = VoCPresetBridge.toVocSettings(
            exportCurrentPreset(), VoCPresetBridge.fieldsForFile(vocFile.getName()));
        java.nio.file.Files.write(vocFile.toPath(),
            text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      } catch (IOException | RuntimeException ex) {
        JOptionPane.showMessageDialog(this, "Could not export VoC preset: " + ex.getMessage(),
            "VoC export", JOptionPane.ERROR_MESSAGE);
      }
    });
    controls.add(vocImportBtn);
    controls.add(vocExportBtn);
    controls.add(exportObjBtn);

    // Stereo SBS: the headless form of the OpenXR per-eye frame loop. Renders
    // the current engine geometry twice (left/right eye via XrStereoMath FOV
    // projections) into one side-by-side PNG any VR photo viewer shows in 3D.
    JButton stereoSbsBtn = new JButton("Stereo SBS...");
    stereoSbsBtn.setToolTipText("Render the current engine's geometry as a side-by-side stereoscopic PNG (left/right eye views from the OpenXR per-eye projections, gentle 2.5% stereo separation). Load it into any VR photo viewer or SBS player for real depth.");
    stereoSbsBtn.addActionListener(e -> {
      if (current == null) {
        return;
      }
      ObjGeometry geo = current.adapter.exportGeometry();
      if (geo == null || geo.isEmpty()) {
        JOptionPane.showMessageDialog(this, "This engine has no exportable geometry yet.",
            "Stereo SBS", JOptionPane.INFORMATION_MESSAGE);
        return;
      }
      JFileChooser fc = new JFileChooser();
      fc.setDialogTitle("Save side-by-side stereo preview");
      if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
        return;
      }
      String path = fc.getSelectedFile().getAbsolutePath();
      if (!path.toLowerCase(Locale.US).endsWith(".png")) {
        path += ".png";
      }
      try {
        int[] argb = org.jwildfire.visualizer.xr.StereoSbsRenderer.renderSbs(geo, 640, 480);
        BufferedImage img = new BufferedImage(1280, 480, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 1280, 480, argb, 0, 1280);
        javax.imageio.ImageIO.write(img, "png", new File(path));
      } catch (RuntimeException | IOException ex) {
        JOptionPane.showMessageDialog(this, "Could not write stereo preview: " + ex.getMessage(),
            "Stereo SBS", JOptionPane.ERROR_MESSAGE);
      }
    });
    controls.add(stereoSbsBtn);
    left.add(controls);

    add(left, BorderLayout.WEST);
    add(preview, BorderLayout.CENTER);

    selectEngine(engineCmb.getItemAt(0));
  }

  /** Builds the engine registry with real parameter bindings for each tunable engine. */
  private List<EngineEntry> buildRegistry() {
    List<EngineEntry> reg = new ArrayList<>();

    // --- 2D cellular automata -------------------------------------------------
    GridCAAdapter conway = new GridCAAdapter(new org.jwildfire.ca.ConwayLifeEngine(),
        VoCEngineAdapters::conwayPalette);
    reg.add(new EngineEntry("Conway's Game of Life", "Cellular automata",
        "Classic 2-state 2D automaton on a toroidal grid. Live cells survive with 2-3 neighbors and are born with exactly 3.",
        conway));

    ElementaryCAEngine elem = new ElementaryCAEngine();
    GridCAAdapter elemAdapter = new GridCAAdapter(elem, VoCEngineAdapters::grayPalette);
    EngineEntry elemEntry = new EngineEntry("Elementary CA (1D)", "Cellular automata",
        "Wolfram 1D elementary rules. Each row is one generation; 30 = chaos, 90 = Sierpinski, 110 = class 4.",
        elemAdapter);
    elemEntry.params.add(new Param("Rule", "Wolfram rule number 0-255. Try 30 (chaos), 90 (Sierpinski triangle), 110 (Turing-complete).",
        0, 255, 1, 30, v -> elem.setRule(v)));
    reg.add(elemEntry);

    CyclicCAEngine cyclic = new CyclicCAEngine();
    GridCAAdapter cyclicAdapter = new GridCAAdapter(cyclic, VoCEngineAdapters.huePalette(16));
    EngineEntry cyclicEntry = new EngineEntry("Cyclic CA", "Cellular automata",
        "Multi-state cyclic automaton: a cell advances when enough neighbors are in its next state. Spirals and waves emerge.",
        cyclicAdapter);
    // CyclicCA takes all three knobs in one call, so every row funnels into the
    // same combined setter; the closure re-reads the entry's live values.
    Consumer<Integer> reapplyCyclic = v -> cyclic.setParams(
        paramValue(cyclicEntry, 0), paramValue(cyclicEntry, 1), paramValue(cyclicEntry, 2) != 0);
    cyclicEntry.params.add(new Param("States", "Number of distinct cell states (colors) in the cycle. 2-32.",
        2, 32, 1, 16, reapplyCyclic));
    cyclicEntry.params.add(new Param("Threshold", "How many neighbors in the next state trigger a flip. Higher = slower, blobbier.",
        1, 8, 1, 3, reapplyCyclic));
    cyclicEntry.params.add(new Param("Moore nbhd", "1 = 8 neighbors (Moore), 0 = 4 neighbors (von Neumann).",
        0, 1, 1, 1, reapplyCyclic));
    reg.add(cyclicEntry);

    GrayScottEngine gs = new GrayScottEngine();
    GridCAAdapter gsAdapter = new GridCAAdapter(gs, VoCEngineAdapters::grayPalette);
    EngineEntry gsEntry = new EngineEntry("Gray-Scott reaction-diffusion", "Cellular automata",
        "Two-chemical reaction-diffusion producing spots, stripes and mazes. The signature VoC pattern family.",
        gsAdapter);
    gsEntry.params.add(new Param("Feed x1000", "Feed rate f of chemical U, in thousandths (35 = 0.035, the \"coral\" preset).",
        1, 100, 1, 35, v -> gs.setFeedRate(v / 1000.0f)));
    gsEntry.params.add(new Param("Kill x1000", "Kill rate k of chemical V, in thousandths (60 = 0.060, the \"coral\" preset).",
        1, 120, 1, 60, v -> gs.setKillRate(v / 1000.0f)));
    reg.add(gsEntry);

    HodgepodgeEngine hod = new HodgepodgeEngine();
    GridCAAdapter hodAdapter = new GridCAAdapter(hod, VoCEngineAdapters::grayPalette);
    EngineEntry hodEntry = new EngineEntry("Hodgepodge machine", "Cellular automata",
        "Chemical-reaction automaton (Siraffe). Infected/ill cell constants produce spiral waves like a BZ reaction.",
        hodAdapter);
    Consumer<Integer> reapplyHod = v -> hod.setParams(
        paramValue(hodEntry, 0), paramValue(hodEntry, 1), paramValue(hodEntry, 2));
    hodEntry.params.add(new Param("k1", "Infected-cell increment constant. Default 2.", 1, 20, 1, 2, reapplyHod));
    hodEntry.params.add(new Param("k2", "Ill-cell increment constant. Default 3.", 1, 20, 1, 3, reapplyHod));
    hodEntry.params.add(new Param("g", "Growth constant for healthy cells. Default 5.", 1, 50, 1, 5, reapplyHod));
    reg.add(hodEntry);

    reg.add(new EngineEntry("Multi-scale Turing patterns", "Cellular automata",
        "Multi-scale symmetry-breaking Turing pattern (spots to stripes to labyrinths as activator range changes).",
        new GridCAAdapter(new org.jwildfire.ca.TuringPatternEngine(), VoCEngineAdapters::grayPalette)));

    // --- 3D cellular automata -------------------------------------------------
    org.jwildfire.ca.Life3DEngine life3dEngine = new org.jwildfire.ca.Life3DEngine();
    Grid3DSliceAdapter life3dAdapter = new Grid3DSliceAdapter(life3dEngine, VoCEngineAdapters::conwayPalette);
    EngineEntry life3dEntry = new EngineEntry("Life 3D (B56/S45)", "3D automata",
        "3D Moore-neighborhood Life on a voxel grid; the preview shows the middle Z slice.",
        life3dAdapter);
    // Birth/survival are range pairs (low, high) in one setter each, so every
    // row funnels into the combined setter via the entry's live values.
    Consumer<Integer> reapplyLife3dBirth = v -> life3dEngine.setBirthRange(
        paramValue(life3dEntry, 0), paramValue(life3dEntry, 1));
    Consumer<Integer> reapplyLife3dSurv = v -> life3dEngine.setSurvivalRange(
        paramValue(life3dEntry, 2), paramValue(life3dEntry, 3));
    life3dEntry.params.add(new Param("Birth low", "Low end of the birth range: dead cells with at least this many neighbors are born. 0-26.",
        0, 26, 1, 5, reapplyLife3dBirth));
    life3dEntry.params.add(new Param("Birth high", "High end of the birth range. B56 = 5-6 (classic). Try 1-1 for instant crystallization.",
        0, 26, 1, 6, reapplyLife3dBirth));
    life3dEntry.params.add(new Param("Survival low", "Low end of the survival range: live cells in this neighbor band persist. 0-26.",
        0, 26, 1, 4, reapplyLife3dSurv));
    life3dEntry.params.add(new Param("Survival high", "High end of the survival range. S45 = 4-5 (classic).",
        0, 26, 1, 5, reapplyLife3dSurv));
    reg.add(life3dEntry);

    // --- agent-based models ---------------------------------------------------
    BoidsAdapter boids = new BoidsAdapter();
    EngineEntry boidsEntry = new EngineEntry("Boids (flocking)", "Agents",
        "Reynolds flocking: separation, alignment and cohesion produce emergent flock motion.",
        boids);
    boidsEntry.params.add(new Param("Boids", "Number of simulated agents. More agents = denser flock, heavier per-frame cost.",
        1, 2000, 10, 200, v -> {
          boids.setNumBoids(v);
          boids.init(gridSize, gridSize);
        }));
    // Flocking knobs are live-tunable (no re-init): applied on the next step.
    boidsEntry.params.add(new Param("Perception", "Neighbor sense radius in pixels. Small = tight cliques, large = one big flock.",
        2, 200, 1, 50, v -> ((BoidEngine) boids.backend()).setPerceptionRadius(v)));
    boidsEntry.params.add(new Param("Max speed x10", "Velocity cap in tenths of a px/step. High = frantic darts, low = drifting cloud.",
        1, 80, 1, 20, v -> ((BoidEngine) boids.backend()).setMaxSpeed(v / 10.0f)));
    boidsEntry.params.add(new Param("Max force x1000", "Steering force cap in thousandths per step. Low = lazy turns, high = snappy.",
        10, 2000, 10, 50, v -> ((BoidEngine) boids.backend()).setMaxForce(v / 1000.0f)));
    boidsEntry.params.add(new Param("Separation x100", "Separation weight in hundredths. High = loners that refuse to crowd.",
        0, 500, 5, 150, v -> ((BoidEngine) boids.backend()).setSeparationWeight(v / 100.0f)));
    boidsEntry.params.add(new Param("Alignment x100", "Alignment weight in hundredths. High = tight directional school.",
        0, 500, 5, 100, v -> ((BoidEngine) boids.backend()).setAlignmentWeight(v / 100.0f)));
    boidsEntry.params.add(new Param("Cohesion x100", "Cohesion weight in hundredths. High = dense clumping.",
        0, 500, 5, 100, v -> ((BoidEngine) boids.backend()).setCohesionWeight(v / 100.0f)));
    reg.add(boidsEntry);

    PhysarumAdapter phys = new PhysarumAdapter();
    EngineEntry physEntry = new EngineEntry("Physarum (slime mold)", "Agents",
        "Agents sense and deposit chemoattractant trails; the network is a living transport graph.",
        phys);
    physEntry.params.add(new Param("Agents", "Number of Physarum agents. 200-800 shows networks well.",
        1, 4000, 25, 400, v -> {
          phys.setNumAgents(v);
          phys.init(gridSize, gridSize);
        }));
    // Sensor/motion knobs are live-tunable (no re-init): applied on the next step.
    physEntry.params.add(new Param("Sensor angle", "Sensor offset angle in degrees. Low = straight-line highways, high = wide fuzzy fans.",
        0, 180, 1, 45, v -> ((PhysarumEngine) phys.backend()).setSensorAngle((float) Math.toRadians(v))));
    physEntry.params.add(new Param("Turn speed", "Max turn per step in degrees. Low = gentle arcs, high = jittery.",
        0, 180, 1, 45, v -> ((PhysarumEngine) phys.backend()).setTurnSpeed((float) Math.toRadians(v))));
    physEntry.params.add(new Param("Sensor dist", "Sensor look-ahead distance in pixels. Short = local weaving, long = long-range foraging.",
        1, 30, 1, 9, v -> ((PhysarumEngine) phys.backend()).setSensorDist(v)));
    physEntry.params.add(new Param("Decay x1000", "Trail decay per step in thousandths. 900 = moderate memory; 999 = long-lived highways.",
        500, 999, 5, 900, v -> ((PhysarumEngine) phys.backend()).setDecayRate(v / 1000.0f)));
    physEntry.params.add(new Param("Diffuse x1000", "Trail blur as thousandths. 0 = crisp lines, 500 = soft glow.",
        0, 1000, 25, 500, v -> ((PhysarumEngine) phys.backend()).setDiffuseRate(v / 1000.0f)));
    reg.add(physEntry);

    // --- particle life ---------------------------------------------------------
    VoCEngineAdapters.ParticleLifeAdapter plife = new VoCEngineAdapters.ParticleLifeAdapter();
    EngineEntry plifeEntry = new EngineEntry("Particle Life", "Agents",
        "Typed particles with an asymmetric attraction matrix (Tom Mohr style): self-organizing cells, chasers and rotors emerge from the matrix alone.",
        plife);
    plifeEntry.params.add(new Param("Particles", "Number of simulated particles. 400-1000 balances pattern richness against per-frame cost.",
        10, 4000, 50, 600, v -> {
          plife.setNumParticles(v);
          plife.init(gridSize, gridSize);
        }));
    plifeEntry.params.add(new Param("Types", "Number of particle types = matrix dimension. More types = richer chemistry, denser matrix.",
        2, 12, 1, 4, v -> {
          plife.setNumTypes(v);
          plife.init(gridSize, gridSize);
        }));
    // Radius/beta/friction are live-tunable (no re-init): the engine applies
    // them on the next step, so the form can bind them directly.
    plifeEntry.params.add(new Param("Radius", "Interaction radius in pixels. Below ~8 particles freeze; above ~30 the field homogenizes.",
        2, 60, 1, 12, v -> ((org.jwildfire.ca.abm.ParticleLifeEngine) plife.backend()).setRadius(v)));
    plifeEntry.params.add(new Param("Beta x100", "Repulsive-core width as % of radius. Low = tight clusters, high = loose swarms.",
        5, 50, 1, 25, v -> ((org.jwildfire.ca.abm.ParticleLifeEngine) plife.backend()).setBeta(v / 100.0f)));
    plifeEntry.params.add(new Param("Friction x100", "Velocity damping per step, as %. 0 = frantic, 50 = syrupy.",
        0, 90, 1, 15, v -> ((org.jwildfire.ca.abm.ParticleLifeEngine) plife.backend()).setFriction(v / 100.0f)));
    reg.add(plifeEntry);

    VoCEngineAdapters.ParticleLife3DAdapter plife3d = new VoCEngineAdapters.ParticleLife3DAdapter();
    EngineEntry plife3dEntry = new EngineEntry("Particle Life 3D", "Agents",
        "Particle Life in a toroidal volume: the same asymmetric-matrix chemistry in 3D. Preview is a volume MIP; export gives the full particle cloud.",
        plife3d);
    plife3dEntry.params.add(new Param("Particles", "Number of simulated particles. 400-1000 balances pattern richness against per-frame cost (O(n^2) forces).",
        10, 4000, 50, 600, v -> {
          plife3d.setNumParticles(v);
          plife3d.init(gridSize, gridSize);
        }));
    plife3dEntry.params.add(new Param("Types", "Number of particle types = matrix dimension. More types = richer chemistry, denser matrix.",
        2, 12, 1, 4, v -> {
          plife3d.setNumTypes(v);
          plife3d.init(gridSize, gridSize);
        }));
    // Radius/beta/friction are live-tunable (no re-init), same as the 2D entry.
    plife3dEntry.params.add(new Param("Radius", "Interaction radius in world units. Below ~8 particles freeze; above ~30 the volume homogenizes.",
        2, 60, 1, 12, v -> ((org.jwildfire.ca.abm.ParticleLife3DEngine) plife3d.backend()).setRadius(v)));
    plife3dEntry.params.add(new Param("Beta x100", "Repulsive-core width as % of radius. Low = tight clusters, high = loose swarms.",
        5, 50, 1, 25, v -> ((org.jwildfire.ca.abm.ParticleLife3DEngine) plife3d.backend()).setBeta(v / 100.0f)));
    plife3dEntry.params.add(new Param("Friction x100", "Velocity damping per step, as %. 0 = frantic, 50 = syrupy.",
        0, 90, 1, 15, v -> ((org.jwildfire.ca.abm.ParticleLife3DEngine) plife3d.backend()).setFriction(v / 100.0f)));
    reg.add(plife3dEntry);

    // --- fluid ----------------------------------------------------------------
    reg.add(new EngineEntry("Lattice Boltzmann fluid (D2Q9)", "Fluid",
        "Grid-based fluid with a central obstacle; density deviations render blue-white. Click Randomize to drop a new obstacle.",
        new FluidAdapter()));

    VoCEngineAdapters.SphFluidAdapter sph = new VoCEngineAdapters.SphFluidAdapter();
    EngineEntry sphEntry = new EngineEntry("SPH fluid (two miscible phases)", "Fluid",
        "Smoothed-particle hydrodynamics: density/pressure/viscosity forces over a spatial hash. Two miscible fluids (blue + amber) of different weight blend via the Mixing knob.",
        sph);
    sphEntry.params.add(new Param("Particles", "Number of fluid particles. 400-1200 keeps the preview interactive.",
        20, 3000, 50, 800, v -> {
          sph.setNumParticles(v);
          sph.init(gridSize, gridSize);
        }));
    // Radius/viscosity/gravity are live-tunable (no re-init): the engine
    // applies them on the next step, so the form binds them directly.
    sphEntry.params.add(new Param("Radius", "Smoothing radius in pixels (kernel support). Below ~8 the fluid crumbles, above ~24 it smears.",
        4, 40, 1, 12, v -> ((org.jwildfire.ca.fluid.SphFluidEngine) sph.backend()).setRadius(v)));
    sphEntry.params.add(new Param("Viscosity x100", "Velocity diffusion as %. 0 = inviscid splash, 50 = honey.",
        0, 50, 1, 12, v -> ((org.jwildfire.ca.fluid.SphFluidEngine) sph.backend()).setViscosity(v / 100.0f)));
    sphEntry.params.add(new Param("Gravity", "Downward acceleration in px/step^2. 0 = free-floating cloud, 120 = heavy pour.",
        0, 200, 5, 40, v -> ((org.jwildfire.ca.fluid.SphFluidEngine) sph.backend()).setGravity(v)));
    sphEntry.params.add(new Param("Mixing x100", "Unlike-phase cohesion as %. 0 = two fluids pass through each other, 100 = heavy blending.",
        0, 100, 5, 15, v -> ((org.jwildfire.ca.fluid.SphFluidEngine) sph.backend()).setMixing(v / 100.0f)));
    reg.add(sphEntry);

    // --- 3D LBM ---------------------------------------------------------------
    VoCEngineAdapters.LatticeBoltzmann3DAdapter lbm3d = new VoCEngineAdapters.LatticeBoltzmann3DAdapter();
    EngineEntry lbm3dEntry = new EngineEntry("Lattice Boltzmann 3D (D3Q19)", "Fluid",
        "3D D3Q19 lattice fluid with a spherical obstacle; density renders as a volume MIP with the obstacle as a dark silhouette.",
        lbm3d);
    // Tau/force are live-tunable: applied on the next step, no re-init.
    lbm3dEntry.params.add(new Param("Tau x100", "LBM relaxation x100. nu=(tau-0.5)/3: low = thin fast fluid, high = thick slow fluid.",
        51, 200, 1, 100, v -> ((org.jwildfire.ca.fluid.LatticeBoltzmann3DEngine) lbm3d.backend()).setTau(v / 100.0f)));
    lbm3dEntry.params.add(new Param("Force x1000", "Body force driving the flow. 0 = static fluid, higher = stronger stream past the obstacle.",
        0, 50, 1, 8, v -> ((org.jwildfire.ca.fluid.LatticeBoltzmann3DEngine) lbm3d.backend()).setForce(v / 1000.0f)));
    reg.add(lbm3dEntry);

    // --- strange attractors ---------------------------------------------------
    reg.add(new EngineEntry("Lorenz attractor", "Attractors",
        "The classic butterfly: chaotic trajectory on a strange attractor (sigma=10, rho=28, beta=8/3).",
        new AttractorAdapter(new LorenzAttractorEngine())));
    reg.add(new EngineEntry("R\u00f6ssler attractor", "Attractors",
        "Single-spiral chaotic attractor; the trace accumulates as a fading point cloud.",
        new AttractorAdapter(new RosslerAttractorEngine())));

    return reg;
  }

  /** Read back a live parameter value for combined multi-knob setters. */
  private static int paramValue(EngineEntry entry, int index) {
    return entry.params.get(index).value;
  }

  /**
   * Requests the GPU seam for a supported backend. Returns null on success or
   * a user-facing message when the request was not granted (probe said no, or
   * the seam refused to open) - mirroring the audio-reactive failure contract.
   */
  private String enableGpu(Object backend) {
    if (backend instanceof ParticleLifeEngine) {
      ParticleLifeEngine engine = (ParticleLifeEngine) backend;
      engine.setGpuAcceleration(true);
      if (engine.isGpuAccelerationActive()) {
        gpuEngine = engine;
        return null;
      }
      return "GPU acceleration unavailable. " + ParticleLifeGpu.availabilityMessage();
    }
    if (backend instanceof LatticeBoltzmann3DEngine) {
      // 3D (D3Q19) seam: same contract as the 2D engines - the crash-isolated
      // probe decides, denial is reported honestly and the CPU path runs on.
      LatticeBoltzmann3DEngine engine = (LatticeBoltzmann3DEngine) backend;
      engine.setGpuAcceleration(true);
      if (engine.isGpuAccelerationActive()) {
        gpuEngine = engine;
        return null;
      }
      return "GPU acceleration unavailable. " + LatticeBoltzmann3DGpu.availabilityMessage();
    }
    if (backend instanceof SphFluidEngine) {
      // SPH seam: same contract - the crash-isolated probe decides, denial is
      // reported honestly and the CPU path runs on.
      SphFluidEngine engine = (SphFluidEngine) backend;
      engine.setGpuAcceleration(true);
      if (engine.isGpuAccelerationActive()) {
        gpuEngine = engine;
        return null;
      }
      return "GPU acceleration unavailable. " + SphGpu.availabilityMessage();
    }
    LatticeBoltzmannEngine engine = (LatticeBoltzmannEngine) backend;
    engine.setGpuAcceleration(true);
    if (engine.isGpuAccelerationActive()) {
      gpuEngine = engine;
      return null;
    }
    return "GPU acceleration unavailable. " + LatticeBoltzmannGpu.availabilityMessage();
  }

  /** Releases whichever engine holds the GPU seam (idempotent, never throws). */
  private void releaseGpu() {
    Object engine = gpuEngine;
    gpuEngine = null;
    if (engine instanceof ParticleLifeEngine) {
      ((ParticleLifeEngine) engine).setGpuAcceleration(false);
    }
    else if (engine instanceof LatticeBoltzmann3DEngine) {
      ((LatticeBoltzmann3DEngine) engine).setGpuAcceleration(false);
    }
    else if (engine instanceof SphFluidEngine) {
      ((SphFluidEngine) engine).setGpuAcceleration(false);
    }
    else if (engine instanceof LatticeBoltzmannEngine) {
      ((LatticeBoltzmannEngine) engine).setGpuAcceleration(false);
    }
  }

  private AudioReactiveBinding buildAudioBinding(EngineEntry entry) {
    int n = entry.params.size();
    int[] base = new int[n];
    int[] min = new int[n];
    int[] max = new int[n];
    double[] sens = new double[n];
    for (int i = 0; i < n; i++) {
      Param p = entry.params.get(i);
      base[i] = p.value;
      min[i] = p.min;
      max[i] = p.max;
      sens[i] = i == 0 ? 0.6 : (i == 1 ? 0.4 : 0.3);
    }
    return new AudioReactiveBinding(base, min, max, 3, sens, 0.35);
  }

  private void selectEngine(EngineEntry entry) {
    if (entry == null) {
      return;
    }
    current = entry;
    entry.adapter.init(gridSize, gridSize);
    for (Param p : entry.params) {
      p.apply.accept(p.value);
    }
    // Keep the heatmap toggle honest across engine switches: only enabled
    // when the incoming adapter exposes a scalar field (FieldView).
    boolean fieldCapable = entry.adapter instanceof FieldView;
    heatmapBtn.setEnabled(fieldCapable);
    heatmapBtn.setSelected(fieldCapable && ((FieldView) entry.adapter).isHeatmap());
    // Metrics overlay is fluid-only (LBM velocity field or SPH particles).
    Object be = entry.adapter.backend();
    boolean fluid = be instanceof org.jwildfire.ca.fluid.LatticeBoltzmannEngine
        || be instanceof org.jwildfire.ca.fluid.SphFluidEngine;
    metricsBtn.setEnabled(fluid);
    if (!fluid) {
      metricsBtn.setSelected(false);
    }
    // Audio-reactive binding follows the engine: rebuild from its rows.
    if (audioBtn.isSelected()) {
      audioBinding = buildAudioBinding(entry);
    }
    audioBtn.setEnabled(!entry.params.isEmpty());
    // GPU acceleration is Particle Life (2D) and Lattice Boltzmann (2D) only,
    // and it resets on every engine switch so the button can never disagree
    // with the engine state.
    releaseGpu();
    gpuBtn.setSelected(false);
    gpuBtn.setEnabled(be instanceof ParticleLifeEngine || be instanceof LatticeBoltzmannEngine);

    descriptionLbl.setText("<html><b>" + entry.label + "</b><br>" + entry.description + "</html>");
    descriptionLbl.setToolTipText(entry.description);

    // Regenerate the parameter form: uniform labels + tooltips for every engine.
    paramsPanel.removeAll();
    GridBagConstraints gc = new GridBagConstraints();
    gc.gridx = 0;
    gc.gridy = 0;
    gc.anchor = GridBagConstraints.WEST;
    gc.insets = new Insets(2, 2, 2, 6);
    for (Param p : entry.params) {
      JLabel lbl = new JLabel(p.label + ":");
      lbl.setToolTipText(p.tooltip);
      paramsPanel.add(lbl, gc);
      gc.gridx = 1;
      JSpinner sp = new JSpinner(new SpinnerNumberModel(p.value, p.min, p.max, p.step));
      sp.setToolTipText(p.tooltip);
      sp.setPreferredSize(new Dimension(90, 24));
      sp.addChangeListener(e -> {
        p.value = (Integer) sp.getValue();
        p.apply.accept(p.value);
        preview.repaint();
      });
      paramsPanel.add(sp, gc);
      gc.gridx = 0;
      gc.gridy++;
    }
    if (entry.params.isEmpty()) {
      JLabel none = new JLabel("No tunable parameters.");
      none.setToolTipText("This engine runs with fixed internal constants.");
      paramsPanel.add(none, gc);
    }
    paramsPanel.revalidate();
    paramsPanel.repaint();
    preview.repaint();
  }

  /**
   * Serializes the current engine selection and parameter values to properties.
   * Kept UI-free (no file dialogs) so tests and future preset libraries can
   * round-trip presets headlessly.
   */
  /** Current engine label (for gallery/tooling). */
  String currentEngineLabel() {
    return current == null ? "" : current.label;
  }

  /** Ticks the current engine N times and returns its ARGB buffer. */
  int[] tickAndGetArgb(int steps) {
    for (int i = 0; i < steps; i++) {
      current.adapter.tick();
    }
    return current.adapter.getArgb();
  }

  Properties exportCurrentPreset() {
    Properties props = new Properties();
    props.setProperty("engine", current.label);
    for (Param p : current.params) {
      props.setProperty("param." + p.label, String.valueOf(p.value));
    }
    return props;
  }

  /**
   * Applies a preset: switches to its engine (by label) and clamps each stored
   * value into the parameter's legal range — a hand-edited preset must not push
   * an engine past the bounds its setter accepts. Unparseable values leave the
   * previous value in place rather than aborting the whole load.
   *
   * @return true if the preset named a known engine and was applied
   */
  boolean applyPreset(Properties props) {
    String label = props.getProperty("engine");
    if (label == null) {
      return false;
    }
    EngineEntry target = null;
    for (int i = 0; i < engineCmb.getItemCount(); i++) {
      if (engineCmb.getItemAt(i).label.equals(label)) {
        target = engineCmb.getItemAt(i);
        break;
      }
    }
    if (target == null) {
      return false;
    }
    for (Param p : target.params) {
      String raw = props.getProperty("param." + p.label);
      if (raw == null) {
        continue;
      }
      try {
        int v = Integer.parseInt(raw.trim());
        p.value = Math.max(p.min, Math.min(p.max, v));
      } catch (NumberFormatException ex) {
        // keep the previous value: one corrupt line must not break the load
      }
    }
    engineCmb.setSelectedItem(target);
    // Explicit re-select: when the combo already showed this engine no action
    // event fires, so the freshly loaded values would never reach the engine.
    selectEngine(target);
    return true;
  }

  /** Buffered preview canvas; scales the engine's pixel grid to the panel size. */
  private final class PreviewPanel extends JPanel {
    PreviewPanel() {
      setPreferredSize(new Dimension(PREVIEW, PREVIEW));
      setBackground(new Color(0x10, 0x18, 0x28));
      setToolTipText("Live engine output. Colors are the engine's own state encoding (grayscale magnitude, hue-per-state, or agent positions).");
    }

    @Override
    protected void paintComponent(Graphics g) {
      super.paintComponent(g);
      if (current == null) {
        return;
      }
      int[] argb = current.adapter.getArgb();
      int side = (int) Math.sqrt(argb.length);
      if (side * side != argb.length) {
        return;
      }
      BufferedImage img = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
      img.setRGB(0, 0, side, side, argb, 0, side);
      g.drawImage(img, 0, 0, getWidth(), getHeight(), null);
      if (metricsBtn.isSelected()) {
        Object backend = current.adapter.backend();
        org.jwildfire.ca.fluid.FluidMetrics metrics = null;
        if (backend instanceof org.jwildfire.ca.fluid.LatticeBoltzmannEngine) {
          org.jwildfire.ca.fluid.LatticeBoltzmannEngine lbm =
              (org.jwildfire.ca.fluid.LatticeBoltzmannEngine) backend;
          metrics = org.jwildfire.ca.fluid.FluidMetrics.fromVelocityField(lbm.getVelocity(), side, side);
        }
        else if (backend instanceof org.jwildfire.ca.fluid.SphFluidEngine) {
          metrics = org.jwildfire.ca.fluid.FluidMetrics.fromParticles(
              ((org.jwildfire.ca.fluid.SphFluidEngine) backend).getParticles(), side);
        }
        if (metrics != null) {
          String line = String.format("mean %.2f  max %.2f  flux %.2f",
              metrics.meanSpeed, metrics.maxSpeed, metrics.throughput);
          g.setColor(new Color(0x10, 0x18, 0x28));
          g.fillRect(4, getHeight() - 22, 250, 18);
          g.setColor(new Color(0x7F, 0xD8, 0xFF));
          g.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 11));
          g.drawString(line, 8, getHeight() - 9);
        }
      }
    }
  }
}
