package org.jwildfire.visualizer;

import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.system.MemoryUtil.NULL;

public class GLFWVisualizerRunner implements Runnable, AudioListener {
    private final Visualizer visualizer;
    private final AudioCapture audioCapture;
    private long window;
    private volatile boolean running = false;

    // Latest audio snapshot from the pub/sub push (AudioCapture notifies on its
    // capture thread). The render loop reads these instead of polling getters,
    // so the legacy GL path and the JavaFX MusicVisualizerController consume
    // audio through the SAME AudioListener contract — backward compatibility
    // during the JavaFX rewrite. The buffers keep stable identity (allocated
    // once in AudioCapture.start()), so caching the refs is sufficient.
    private volatile float[] latestPcm;
    private volatile float[] latestSpectrum;

    public GLFWVisualizerRunner(Visualizer visualizer, AudioCapture audioCapture) {
        this.visualizer = visualizer;
        this.audioCapture = audioCapture;
        // Join the bus at construction so audio flows even before the GL loop
        // starts, and so both consumers can share one AudioCapture instance.
        audioCapture.addListener(this);
    }

    @Override
    public void onAudioData(float[] pcmData, float[] spectrumData) {
        latestPcm = pcmData;
        latestSpectrum = spectrumData;
    }

    /**
     * Deliver the newest audio to the visualizer. Kept out of the GL loop so
     * the dispatch contract is testable headlessly (no GLFW, no audio
     * hardware). Falls back to the legacy getters when no push has arrived
     * yet, and skips entirely before capture starts — null buffers used to
     * reach Visualizer.updateAudio unchecked.
     */
    void deliverAudio() {
        float[] pcm = latestPcm != null ? latestPcm : audioCapture.getPcmData();
        float[] spectrum = latestSpectrum != null ? latestSpectrum : audioCapture.getSpectrumData();
        if (pcm == null || spectrum == null) {
            return;
        }
        visualizer.updateAudio(pcm, spectrum);
    }

    @Override
    public void run() {
        // org.lwjgl.glfw.GLFWErrorCallback.createPrint(System.err).set();

        if (!glfwInit()) {
            throw new IllegalStateException("Unable to initialize GLFW");
        }

        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);

        window = glfwCreateWindow(800, 600, "JWildfire Music Visualizer (OpenGL)", NULL, NULL);
        if (window == NULL) {
            throw new RuntimeException("Failed to create the GLFW window");
        }

        glfwMakeContextCurrent(window);
        glfwSwapInterval(1);
        glfwShowWindow(window);

        // This line is critical for LWJGL's interoperation with GLFW's OpenGL context, or any context that is managed externally.
        // LWJGL detects the context that is current in the current thread,
        // creates the GLCapabilities instance and makes the OpenGL bindings available for use.
        GL.createCapabilities();

        visualizer.init();
        running = true;

        while (!glfwWindowShouldClose(window) && running) {
            // Update audio data (pub/sub snapshot, see deliverAudio)
            deliverAudio();

            // Render
            int[] width = new int[1];
            int[] height = new int[1];
            glfwGetWindowSize(window, width, height);
            visualizer.render(width[0], height[0]);

            glfwSwapBuffers(window);
            glfwPollEvents();
        }

        visualizer.dispose();
        glfwDestroyWindow(window);
        glfwTerminate();
    }

    public void stop() {
        running = false;
    }
}
