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

        // IPFS genome exchange (phases 1-2 of the tracker->IPFS migration):
        // fetch a genome XML by content ID (verified download) or publish one
        // (verified upload whose CID round-trips). Deliberately a Swing
        // toolbar beside the JavaFX UI - the render protocol itself is opted
        // into IPFS separately via DecentralizedClient.withIpfsMirror().
        JButton fetchGenomeBtn = new JButton("Fetch genome (IPFS)...");
        fetchGenomeBtn.setToolTipText("Download a fractal genome XML from an IPFS mirror by its content ID (CID). The download is verified against the CID, so a poisoned mirror can never substitute a different genome. Requires a local IPFS daemon (http://127.0.0.1:5001).");
        fetchGenomeBtn.addActionListener(e -> fetchGenomeByCid());
        JButton publishGenomeBtn = new JButton("Publish genome (IPFS)...");
        publishGenomeBtn.setToolTipText("Publish a fractal genome XML to IPFS and get its content ID (CID) to share. The upload is verified both ways: the returned CID must match the locally computed one, and a round-trip fetch must return byte-identical content. Requires a local IPFS daemon (http://127.0.0.1:5001).");
        publishGenomeBtn.addActionListener(e -> publishGenomeToIpfs());
        JPanel ipfsBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        ipfsBar.add(fetchGenomeBtn);
        ipfsBar.add(publishGenomeBtn);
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

    /**
     * Verified-publish flow (phase 2): pick a local genome XML, publish it to
     * IPFS under its content address (the mirror verifies the daemon's naming
     * and a round-trip before trusting it), then show the shareable CID. All
     * failure modes land in one honest dialog - a wrong CID is never shown.
     */
    private void publishGenomeToIpfs() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Choose genome XML to publish");
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        byte[] genome;
        try {
            genome = java.nio.file.Files.readAllBytes(fc.getSelectedFile().toPath());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not read genome: " + ex.getMessage(),
                "Publish genome (IPFS)", JOptionPane.ERROR_MESSAGE);
            return;
        }
        org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror mirror =
            new org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror(
                new org.jwildfire.electricsheep.ipfs.HttpIpfsTransport());
        String cid;
        try {
            cid = mirror.publish(genome).toString();
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not publish genome: " + ex.getMessage(),
                "Publish genome (IPFS)", JOptionPane.WARNING_MESSAGE);
            return;
        }
        JOptionPane.showMessageDialog(this,
            "Published verified genome (" + genome.length + " bytes).\nCID (share this):\n" + cid,
            "Publish genome (IPFS)", JOptionPane.INFORMATION_MESSAGE);
    }
}
