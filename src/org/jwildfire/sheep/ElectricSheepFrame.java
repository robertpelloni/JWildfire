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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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
        JButton publishFramesBtn = new JButton("Publish frames (IPFS)...");
        publishFramesBtn.setToolTipText("Publish a directory of rendered frames (PNG) as a verified IPFS archive: every frame is stored under its content address and one manifest CID names the whole ordered sequence. Frames over 1 MiB are refused (single-block contract). Requires a local IPFS daemon (http://127.0.0.1:5001).");
        publishFramesBtn.addActionListener(e -> publishFramesToIpfs());
        JButton fetchFramesBtn = new JButton("Fetch frames (IPFS)...");
        fetchFramesBtn.setToolTipText("Fetch a frame archive by its manifest CID: the manifest and every frame are verified against their content addresses before anything is written to disk, so a poisoned mirror can never substitute or reorder frames. Requires a local IPFS daemon (http://127.0.0.1:5001).");
        fetchFramesBtn.addActionListener(e -> fetchFramesFromIpfs());
        JPanel ipfsBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        ipfsBar.add(fetchGenomeBtn);
        ipfsBar.add(publishGenomeBtn);
        ipfsBar.add(publishFramesBtn);
        ipfsBar.add(fetchFramesBtn);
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
    /**
     * Verified frame-archive publish (IPFS phase 3): pick a directory of
     * rendered frames (sorted by filename = sequence order), publish them as
     * content-addressed blocks plus a manifest, show the shareable manifest
     * CID. Every failure (oversized frame, daemon down, verification failure)
     * lands in one honest dialog - a wrong CID is never shown.
     */
    private void publishFramesToIpfs() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Choose directory of frame images (sequence order = filename order)");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        java.io.File[] files = fc.getSelectedFile().listFiles();
        if (files == null || files.length == 0) {
            JOptionPane.showMessageDialog(this,
                "No files in the chosen directory.",
                "Publish frames (IPFS)", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Arrays.sort(files); // filename order = sequence order
        List<byte[]> frames = new ArrayList<>();
        try {
            for (java.io.File f : files) {
                if (f.isFile()) {
                    frames.add(java.nio.file.Files.readAllBytes(f.toPath()));
                }
            }
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not read frames: " + ex.getMessage(),
                "Publish frames (IPFS)", JOptionPane.ERROR_MESSAGE);
            return;
        }
        org.jwildfire.electricsheep.ipfs.IpfsFrameArchive archive =
            new org.jwildfire.electricsheep.ipfs.IpfsFrameArchive(
                new org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror(
                    new org.jwildfire.electricsheep.ipfs.HttpIpfsTransport()));
        String manifestCid;
        try {
            manifestCid = archive.publish(fc.getSelectedFile().getName(), frames);
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not publish frames: " + ex.getMessage(),
                "Publish frames (IPFS)", JOptionPane.WARNING_MESSAGE);
            return;
        }
        JOptionPane.showMessageDialog(this,
            "Published verified frame archive (" + frames.size() + " frames).\nManifest CID (share this):\n" + manifestCid,
            "Publish frames (IPFS)", JOptionPane.INFORMATION_MESSAGE);
    }

    /**
     * Verified frame-archive fetch (IPFS phase 3): manifest CID in, frames
     * out to a chosen directory as frame-0001.png, frame-0002.png, ... The
     * manifest and every frame are verified before anything touches disk.
     */
    private void fetchFramesFromIpfs() {
        String cid = JOptionPane.showInputDialog(this,
            "Frame archive manifest CID (base32, bafkrei...):", "Fetch frames (IPFS)",
            JOptionPane.QUESTION_MESSAGE);
        if (cid == null || cid.isBlank()) {
            return;
        }
        org.jwildfire.electricsheep.ipfs.IpfsFrameArchive archive =
            new org.jwildfire.electricsheep.ipfs.IpfsFrameArchive(
                new org.jwildfire.electricsheep.ipfs.IpfsGenomeMirror(
                    new org.jwildfire.electricsheep.ipfs.HttpIpfsTransport()));
        List<byte[]> frames;
        try {
            frames = archive.fetch(cid.trim());
        } catch (IOException | RuntimeException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not fetch frames: " + ex.getMessage(),
                "Fetch frames (IPFS)", JOptionPane.WARNING_MESSAGE);
            return;
        }
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Choose directory to save the " + frames.size() + " frames");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            for (int i = 0; i < frames.size(); i++) {
                String name = String.format("frame-%04d.png", i + 1);
                java.nio.file.Files.write(new java.io.File(fc.getSelectedFile(), name).toPath(), frames.get(i));
            }
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                "Could not save frames: " + ex.getMessage(),
                "Fetch frames (IPFS)", JOptionPane.ERROR_MESSAGE);
            return;
        }
        JOptionPane.showMessageDialog(this,
            "Saved " + frames.size() + " verified frames to " + fc.getSelectedFile().getName() + ".",
            "Fetch frames (IPFS)", JOptionPane.INFORMATION_MESSAGE);
    }
}
