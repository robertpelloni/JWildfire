package org.jwildfire.ml;

import java.io.IOException;
import java.util.Arrays;

/**
 * FILM/RIFE-backed {@link MovieFrameInterpolation.FrameInterpolator} over the
 * {@link VideoInterpolationWrapper} model-call layer.
 *
 * Wire convention: frames travel as channel-first {@code [3, H, W]} float
 * tensors with RGB normalized to 0..1 (the ML convention; the wrapper packs
 * the pair into {@code [2, 3, H, W]} and the model returns the same shape).
 * ARGB conversion is exact on the way out (values clamp to 0..255), so round
 * trips through a trivial model are pixel-stable.
 *
 * Degradation contract: any {@link MlException} from the bridge surfaces as
 * an {@link IOException} carrying the backend diagnostic ("frame
 * interpolation unavailable: ...") - the caller writes nothing rather than
 * faking frames.
 */
public final class MlFrameInterpolator implements MovieFrameInterpolation.FrameInterpolator {

  private final VideoInterpolationWrapper wrapper;

  public MlFrameInterpolator(MlBridge bridge, String modelId) {
    this.wrapper = new VideoInterpolationWrapper(bridge, modelId);
  }

  public String modelId() {
    return wrapper.modelId();
  }

  @Override
  public int[] interpolate(int[] frameA, int[] frameB, int width, int height, double alpha)
      throws IOException {
    if (frameA == null || frameB == null
        || frameA.length != width * height || frameB.length != width * height) {
      throw new IOException("frame size mismatch (expected " + (width * height) + " px)");
    }
    try {
      MlTensor out = wrapper.interpolate(
          packArgb(frameA, width, height), packArgb(frameB, width, height), alpha);
      return unpackArgb(out, width, height);
    } catch (MlException ex) {
      throw new IOException("frame interpolation unavailable: " + ex.getMessage(), ex);
    }
  }

  /** ARGB pixels -> [3, H, W] float tensor (R plane, G plane, B plane). */
  static MlTensor packArgb(int[] argb, int width, int height) {
    int plane = width * height;
    float[] data = new float[3 * plane];
    for (int i = 0; i < plane; i++) {
      int p = argb[i];
      data[i] = ((p >> 16) & 0xFF) / 255f;
      data[plane + i] = ((p >> 8) & 0xFF) / 255f;
      data[2 * plane + i] = (p & 0xFF) / 255f;
    }
    return new MlTensor(data, new long[] { 3, height, width });
  }

  /** [3, H, W] float tensor -> opaque ARGB pixels (clamped, finite-safe). */
  static int[] unpackArgb(MlTensor tensor, int width, int height) throws IOException {
    int plane = width * height;
    if (tensor == null || tensor.size() != 3 * plane
        || !Arrays.equals(tensor.shape(), new long[] { 3, height, width })) {
      throw new IOException("model returned "
          + (tensor == null ? "null" : Arrays.toString(tensor.shape()))
          + ", expected [3, " + height + ", " + width + "]");
    }
    float[] d = tensor.data();
    int[] out = new int[plane];
    for (int i = 0; i < plane; i++) {
      int r = clamp255(d[i]);
      int g = clamp255(d[plane + i]);
      int b = clamp255(d[2 * plane + i]);
      out[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
    }
    return out;
  }

  private static int clamp255(float v) {
    if (!Float.isFinite(v)) {
      return 0;
    }
    return Math.max(0, Math.min(255, Math.round(v * 255f)));
  }
}
