package org.jwildfire.visualizer;

import javax.sound.sampled.*;
import java.util.ArrayList;
import java.util.List;
import org.jwildfire.create.tina.audio.AudioSpectrumService;

/**
 * Captures audio from the default input device (microphone/line-in).
 */
public class AudioCapture {
    private TargetDataLine line;
    private volatile boolean running = false;
    private final int sampleRate = 44100;
    private final int bufferSize = 1024;
    private byte[] buffer;
    private float[] pcmData;
    private float[] spectrumData;
    private AudioSpectrumService spectrumService;

    private float sensitivity = 1.0f;
    private float gain = 1.0f; // Not used directly on line gain, but post-processing scaling

    private final List<AudioListener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public void addListener(AudioListener listener) {
        listeners.add(listener);
    }

    public void removeListener(AudioListener listener) {
        listeners.remove(listener);
    }

    /** For tests/diagnostics: how many consumers are on the bus. */
    public int getListenerCount() {
        return listeners.size();
    }

    public List<Mixer.Info> getCaptureDevices() {
        List<Mixer.Info> devices = new ArrayList<>();
        Mixer.Info[] mixerInfos = AudioSystem.getMixerInfo();
        for (Mixer.Info info : mixerInfos) {
            Mixer mixer = AudioSystem.getMixer(info);
            Line.Info[] lines = mixer.getTargetLineInfo();
            if (lines.length > 0) {
                // Check if it supports our format (optional, but good practice)
                // For now, just listing all capture devices
                devices.add(info);
            }
        }
        return devices;
    }

    public void start() throws LineUnavailableException {
        start(null);
    }

    public void start(Mixer.Info mixerInfo) throws LineUnavailableException {
        if (running) return;

        AudioFormat format = new AudioFormat(sampleRate, 16, 1, true, true);
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);

        if (mixerInfo != null) {
            Mixer mixer = AudioSystem.getMixer(mixerInfo);
            if (!mixer.isLineSupported(info)) {
                throw new LineUnavailableException("Line not supported on selected mixer");
            }
            line = (TargetDataLine) mixer.getLine(info);
        } else {
            if (!AudioSystem.isLineSupported(info)) {
                throw new LineUnavailableException("Line not supported");
            }
            line = (TargetDataLine) AudioSystem.getLine(info);
        }

        line.open(format);
        line.start();
        
        buffer = new byte[bufferSize * 2]; // 16-bit samples
        pcmData = new float[bufferSize];
        spectrumData = new float[bufferSize / 2];
        spectrumService = new AudioSpectrumService(bufferSize);
        
        running = true;
        
        Thread captureThread = new Thread(this::captureLoop);
        captureThread.setDaemon(true);
        captureThread.start();
    }

    private void captureLoop() {
        while (running) {
            int bytesRead = line.read(buffer, 0, buffer.length);
            if (bytesRead > 0) {
                // Byte->float conversion and FFT/magnitude are delegated to the
                // shared AudioSpectrumService (extracted so recorded .wav/.mp3
                // files can be analyzed with the exact same math). Behavior is
                // preserved: sensitivity*gain on PCM, sensitivity on magnitudes,
                // stable buffer identities for listeners. One deliberate fix:
                // the DC bin now gets the sensitivity factor too (it was
                // inconsistently unscaled before).
                AudioSpectrumService.bytesToPcm(buffer, bytesRead, true, sensitivity * gain, pcmData);
                spectrumService.computeSpectrum(pcmData, sensitivity, spectrumData);

                // Notify listeners
                for (AudioListener listener : listeners) {
                    listener.onAudioData(pcmData, spectrumData);
                }
            }
        }
    }

    public void stop() {
        running = false;
        if (line != null) {
            line.stop();
            line.close();
        }
    }

    public boolean isCapturing() {
        return running;
    }

    public float[] getPcmData() {
        return pcmData;
    }

    public float[] getSpectrumData() {
        return spectrumData;
    }

    public void setSensitivity(float sensitivity) {
        this.sensitivity = sensitivity;
    }

    public void setGain(float gain) {
        this.gain = gain;
    }
}
