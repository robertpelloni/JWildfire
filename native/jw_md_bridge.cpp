/*
  jw_md_bridge.cpp - headless native endpoints for the JWildfire <-> MilkDrop
  bridge (TODO: "Create native C++ stub jw_md_bridge.cpp to expose headless
  endpoints").

  This is a STUB implementation with a stable C ABI: it owns a framebuffer and
  a minimal audio-reactive pattern so the Java side (MilkDropBinding via Java
  21 FFM) can be exercised end-to-end today. A real MilkDrop engine can later
  be swapped behind the same symbols.

  Build (MinGW/w64devkit):
      g++ -shared -O2 -o jw_md_bridge.dll jw_md_bridge.cpp
  Build (MSVC):
      cl /LD /O2 jw_md_bridge.cpp /Fe:jw_md_bridge.dll
  Build (Linux/macOS):
      g++ -shared -fPIC -O2 -o libjw_md_bridge.so jw_md_bridge.cpp

  C ABI (extern "C", no STL across the boundary):
      const char* jw_md_version(void);
      int  jw_md_init(int width, int height);                 // 0 = ok
      int  jw_md_frame(const float* pcm, int pcm_len,
                       const float* spectrum, int spectrum_len);
      int  jw_md_step(double dt);
      int  jw_md_render(unsigned char* out_rgba);             // w*h*4 bytes
      void jw_md_shutdown(void);
*/

#include <cstdlib>
#include <cstring>
#include <cmath>

namespace {
  const int MAX_DIM = 4096;
  unsigned char* g_framebuffer = nullptr;
  int g_width = 0;
  int g_height = 0;
  double g_phase = 0.0;
  float g_energy = 0.0f;

  void render_stub() {
    // Deterministic animated pattern modulated by smoothed audio energy:
    // bright enough to observe, cheap enough for a stub.
    if (g_framebuffer == nullptr) {
      return;
    }
    int iphase = static_cast<int>(g_phase) & 0xFF;
    float brightness = 0.35f + 0.65f * g_energy;
    for (int y = 0; y < g_height; y++) {
      for (int x = 0; x < g_width; x++) {
        unsigned char base = static_cast<unsigned char>((x * 16 + y * 16 + iphase) & 0xFF);
        unsigned char v = static_cast<unsigned char>(base * brightness);
        size_t off = (static_cast<size_t>(y) * g_width + x) * 4;
        g_framebuffer[off + 0] = v;
        g_framebuffer[off + 1] = static_cast<unsigned char>(v / 2);
        g_framebuffer[off + 2] = static_cast<unsigned char>(255 - v);
        g_framebuffer[off + 3] = 255;
      }
    }
  }
}

extern "C" {

void jw_md_shutdown(void);  // forward decl: jw_md_init reuses the teardown path

const char* jw_md_version(void) {
  return "jw_md_bridge 0.1.0-stub";
}

int jw_md_init(int width, int height) {
  if (width <= 0 || height <= 0 || width > MAX_DIM || height > MAX_DIM) {
    return -1;
  }
  jw_md_shutdown();
  g_framebuffer = static_cast<unsigned char*>(std::malloc(static_cast<size_t>(width) * height * 4));
  if (g_framebuffer == nullptr) {
    return -2;
  }
  g_width = width;
  g_height = height;
  g_phase = 0.0;
  g_energy = 0.0f;
  render_stub();
  return 0;
}

int jw_md_frame(const float* pcm, int pcm_len,
                const float* spectrum, int spectrum_len) {
  if (g_framebuffer == nullptr) {
    return -1;
  }
  float sum = 0.0f;
  int n = 0;
  if (spectrum != nullptr && spectrum_len > 0) {
    for (int i = 0; i < spectrum_len; i++) {
      sum += std::fabs(spectrum[i]);
    }
    n = spectrum_len;
  } else if (pcm != nullptr && pcm_len > 0) {
    for (int i = 0; i < pcm_len; i++) {
      sum += std::fabs(pcm[i]);
    }
    n = pcm_len;
  }
  float instant = n > 0 ? sum / n : 0.0f;
  // Smooth so the pattern doesn't flicker between frames.
  g_energy = 0.85f * g_energy + 0.15f * instant;
  return 0;
}

int jw_md_step(double dt) {
  if (g_framebuffer == nullptr) {
    return -1;
  }
  if (!(dt >= 0.0)) {  // also rejects NaN
    return -2;
  }
  g_phase += dt * 60.0;
  render_stub();
  return 0;
}

int jw_md_render(unsigned char* out_rgba) {
  if (g_framebuffer == nullptr || out_rgba == nullptr) {
    return -1;
  }
  std::memcpy(out_rgba, g_framebuffer, static_cast<size_t>(g_width) * g_height * 4);
  return g_width * g_height * 4;
}

void jw_md_shutdown(void) {
  if (g_framebuffer != nullptr) {
    std::free(g_framebuffer);
    g_framebuffer = nullptr;
  }
  g_width = 0;
  g_height = 0;
}

}  // extern "C"
