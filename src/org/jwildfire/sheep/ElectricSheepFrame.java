package org.jwildfire.sheep;

import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import org.jwildfire.create.tina.swing.TinaController;
import org.jwildfire.swing.JWildfire;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.net.URL;

public class ElectricSheepFrame extends JFrame {
    private final JWildfire desktop;
    private TinaController tinaController;
    private ElectricSheepController controller;

    public ElectricSheepFrame() {
        super("Electric Sheep");
        this.desktop = JWildfire.getInstance();
        initUI();
    }

    public void setTinaController(TinaController tinaController) {
        this.tinaController = tinaController;
        if (controller != null) {
            controller.setTinaController(tinaController);
        }
    }

    private void initUI() {
        setSize(900, 600);
        setLayout(new BorderLayout());

        JFXPanel jfxPanel = new JFXPanel();
        add(jfxPanel, BorderLayout.CENTER);

        // IPFS genome mirror (phase 1 of the tracker->IPFS migration): fetch a
        // genome XML by content ID and save it locally. Deliberately a Swing
        // toolbar beside the JavaFX UI - the render client is untouched.
        JButton fetchGenomeBtn = new JButton("Fetch genome (IPFS)...");
        fetchGenomeBtn.setToolTipText("Download a fractal genome XML from an IPFS mirror by its content ID (CID). The download is verified against the CID, so a poisoned mirror can never substitute a different genome. Requires a local IPFS daemon (http://127.0.0.1:5001).");
        fetchGenomeBtn.addActionListener(e -> fetchGenomeByCid());
        JPanel ipfsBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        ipfsBar.add(fetchGenomeBtn);
        add(ipfsBar, BorderLayout.SOUTH);

        Platform.runLater(() -> {
            try {
                URL fxmlUrl = getClass().getResource("electric_sheep.fxml");
                if (fxmlUrl == null) {
                    throw new IOException("Cannot find electric_sheep.fxml");
                }
                FXMLLoader loader = new FXMLLoader(fxmlUrl);
                Parent root = loader.load();

                controller = loader.getController();
                if (tinaController != null) {
                    controller.setTinaController(tinaController);
                }

                Scene scene = new Scene(root);
                jfxPanel.setScene(scene);
            } catch (Exception e) {
                e.printStackTrace();
                SwingUtilities.invokeLater(() -> {
                    JOptionPane.showMessageDialog(this, "Error initializing JavaFX UI: " + e.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
                });
            }
        });
    }

    /**
     * Read-only IPFS mirror flow: ask for a CID, fetch + verify the genome
     * block, save it to a user-chosen .xml/.flame file. Every failure mode
     * (bad CID, daemon down, content mismatch) lands in one honest dialog.
     */
    private void fetchGenomeByCid() {
        String cid = JOptionPane.showInputDialog(this,
            "Genome CID (base32, bafkrei...):", "Fetch genome (IPFS)",
            JOptionPane.QUESTION_MESSAGE);
        if (cid == null || cid.isBlank()) {
            return;
        }
        org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror mirror =
            new org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror(
                new org.jwildfire.electricsheep.ipfs.HttpIpfsTransport());
        byte[] genome;
        try {
            genome = mirror.fetchGenome(cid.trim());
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not fetch genome: " + ex.getMessage(),
                "Fetch genome (IPFS)", JOptionPane.WARNING_MESSAGE);
            return;
        }
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Save fetched genome XML");
        fc.setSelectedFile(new java.io.File("genome.xml"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            java.nio.file.Files.write(fc.getSelectedFile().toPath(), genome);
            JOptionPane.showMessageDialog(this,
                "Saved verified genome (" + genome.length + " bytes) to " + fc.getSelectedFile().getName(),
                "Fetch genome (IPFS)", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not save genome: " + ex.getMessage(),
                "Fetch genome (IPFS)", JOptionPane.ERROR_MESSAGE);
        }
    }
}
