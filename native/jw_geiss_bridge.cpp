/*
  jw_geiss_bridge.cpp - headless native endpoints for the JWildfire <-> Geiss
  bridge (TODO: "Expose extern "C" rendering functions for initialization and
  frame capture").

  This is a STUB implementation with a stable C ABI: it owns a framebuffer and
  a deterministic audio-reactive plasma pattern so the Java side
  (org.jwildfire.visualizer.geiss.GeissBinding via Java 21 FFM) can be
  exercised end-to-end today. geiss/main.cpp is a full Win32 screensaver
  (~9.5k lines, window-message driven), not a library — a future integration
  hooks its render core behind these same symbols.

  Build (MinGW/w64devkit):
      g++ -shared -static-libgcc -static-libstdc++ -O2 -o jw_geiss_bridge.dll jw_geiss_bridge.cpp
  Build (MSVC):
      cl /LD /O2 jw_geiss_bridge.cpp /Fe:jw_geiss_bridge.dll
  Build (Linux/macOS):
      g++ -shared -fPIC -O2 -o libjw_geiss_bridge.so jw_geiss_bridge.cpp

  C ABI (extern "C", no STL across the boundary):
      const char* jw_geiss_version(void);
      int  jw_geiss_init(int width, int height, double quality);  // 0 = ok
      int  jw_geiss_step(double dt, const float* audio, int audio_len);
      int  jw_geiss_capture(unsigned char* out_rgba);             // w*h*4 bytes
      void jw_geiss_shutdown(void);
*/

#include <cstdlib>
#include <cstring>
#include <cmath>

namespace {
  const int MAX_DIM = 4096;
  unsigned char* g_framebuffer = nullptr;
  int g_width = 0;
  int g_height = 0;
  double g_quality = 1.0;
  double g_phase = 0.0;
  float g_energy = 0.0f;

  void render_stub() {
    // Deterministic radial plasma modulated by smoothed audio energy.
    if (g_framebuffer == nullptr) {
      return;
    }
    float brightness = 0.30f + 0.70f * g_energy;
    double cx = g_width / 2.0;
    double cy = g_height / 2.0;
    for (int y = 0; y < g_height; y++) {
      for (int x = 0; x < g_width; x++) {
        double dx = x - cx;
        double dy = y - cy;
        double d = std::sqrt(dx * dx + dy * dy);
        double wave = 0.5 + 0.5 * std::sin(d * 0.35 - g_phase);
        unsigned char v = static_cast<unsigned char>(255.0 * wave * brightness);
        size_t off = (static_cast<size_t>(y) * g_width + x) * 4;
        g_framebuffer[off + 0] = v;
        g_framebuffer[off + 1] = static_cast<unsigned char>(255 - v);
        g_framebuffer[off + 2] = static_cast<unsigned char>(v / 2 + 32);
        g_framebuffer[off + 3] = 255;
      }
    }
  }
}

extern "C" {

void jw_geiss_shutdown(void);  // forward decl: jw_geiss_init reuses the teardown path

const char* jw_geiss_version(void) {
  return "jw_geiss_bridge 0.1.0-stub";
}

int jw_geiss_init(int width, int height, double quality) {
  if (width <= 0 || height <= 0 || width > MAX_DIM || height > MAX_DIM) {
    return -1;
  }
  if (!(quality > 0.0 && quality <= 4.0)) {  // also rejects NaN
    return -2;
  }
  jw_geiss_shutdown();
  g_framebuffer = static_cast<unsigned char*>(std::malloc(static_cast<size_t>(width) * height * 4));
  if (g_framebuffer == nullptr) {
    return -3;
  }
  g_width = width;
  g_height = height;
  g_quality = quality;
  g_phase = 0.0;
  g_energy = 0.0f;
  render_stub();
  return 0;
}

int jw_geiss_step(double dt, const float* audio, int audio_len) {
  if (g_framebuffer == nullptr) {
    return -1;
  }
  if (!(dt >= 0.0)) {  // also rejects NaN
    return -2;
  }
  float instant = 0.0f;
  if (audio != nullptr && audio_len > 0) {
    float sum = 0.0f;
    for (int i = 0; i < audio_len; i++) {
      sum += std::fabs(audio[i]);
    }
    instant = sum / audio_len;
  }
  g_energy = 0.85f * g_energy + 0.15f * instant;
  g_phase += dt * 2.0 * g_quality;
  render_stub();
  return 0;
}

int jw_geiss_capture(unsigned char* out_rgba) {
  if (g_framebuffer == nullptr || out_rgba == nullptr) {
    return -1;
  }
  std::memcpy(out_rgba, g_framebuffer, static_cast<size_t>(g_width) * g_height * 4);
  return g_width * g_height * 4;
}

void jw_geiss_shutdown(void) {
  if (g_framebuffer != nullptr) {
    std::free(g_framebuffer);
    g_framebuffer = nullptr;
  }
  g_width = 0;
  g_height = 0;
}

}  // extern "C"
