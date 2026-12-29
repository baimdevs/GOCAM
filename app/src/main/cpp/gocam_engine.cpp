#include "gocam_engine.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace gocam {
namespace {

inline uint8_t ClampU8(int v) {
    return static_cast<uint8_t>(std::max(0, std::min(255, v)));
}

inline float ClampF(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}

// Bilateral luma denoise ringan (3x3 edge-preserving) langsung pada buffer Y
void FastBilateralDenoiseY(
    const std::vector<uint8_t>& src,
    std::vector<uint8_t>& dst,
    int w,
    int h,
    float strength
) {
    const float sigma_r = 8.0f + strength * 26.0f;
    const float inv_2_sigma_r2 = 1.0f / (2.0f * sigma_r * sigma_r);
    const float spatial_w[3] = {0.75f, 1.0f, 0.75f};

    for (int y = 0; y < h; ++y) {
        const int y0 = std::max(0, y - 1);
        const int y2 = std::min(h - 1, y + 1);
        for (int x = 0; x < w; ++x) {
            const int x0 = std::max(0, x - 1);
            const int x2 = std::min(w - 1, x + 1);

            const float center = static_cast<float>(src[y * w + x]);
            float sum = 0.0f;
            float wsum = 0.0f;

            const int ys[3] = {y0, y, y2};
            const int xs[3] = {x0, x, x2};
            for (int dy = 0; dy < 3; ++dy) {
                const float sy = spatial_w[dy];
                const int row = ys[dy] * w;
                for (int dx = 0; dx < 3; ++dx) {
                    const float p = static_cast<float>(src[row + xs[dx]]);
                    const float diff = p - center;
                    const float wr = std::exp(-(diff * diff) * inv_2_sigma_r2);
                    const float wt = sy * spatial_w[dx] * wr;
                    sum += p * wt;
                    wsum += wt;
                }
            }
            const float filtered = sum / std::max(wsum, 1e-5f);
            dst[y * w + x] = ClampU8(static_cast<int>(center + (filtered - center) * strength + 0.5f));
        }
    }
}

// Unsharp mask halus dengan coring threshold agar area polos tidak kembali ber-noise
void NaturalClarityY(
    const std::vector<uint8_t>& src,
    std::vector<uint8_t>& dst,
    int w,
    int h,
    float strength
) {
    const float amount = strength * 0.9f;
    const float coring = 3.0f;  // abaikan fluktuasi mikro (noise)

    for (int y = 0; y < h; ++y) {
        const int y0 = std::max(0, y - 1);
        const int y2 = std::min(h - 1, y + 1);
        for (int x = 0; x < w; ++x) {
            const int x0 = std::max(0, x - 1);
            const int x2 = std::min(w - 1, x + 1);

            const float center = static_cast<float>(src[y * w + x]);
            const float blur = (
                src[y0 * w + x0] + 2.0f * src[y0 * w + x] + src[y0 * w + x2] +
                2.0f * src[y * w + x0] + 4.0f * center + 2.0f * src[y * w + x2] +
                src[y2 * w + x0] + 2.0f * src[y2 * w + x] + src[y2 * w + x2]
            ) * (1.0f / 16.0f);

            float detail = center - blur;
            if (std::fabs(detail) < coring) {
                detail = 0.0f;
            }
            dst[y * w + x] = ClampU8(static_cast<int>(center + detail * amount + 0.5f));
        }
    }
}

inline void SmoothChroma3x3(
    const uint8_t* plane,
    int row_stride,
    int pixel_stride,
    int cw,
    int ch,
    int cx,
    int cy,
    int& out_val
) {
    int sum = 0;
    int count = 0;
    for (int dy = -1; dy <= 1; ++dy) {
        const int sy = std::max(0, std::min(ch - 1, cy + dy));
        const int row = sy * row_stride;
        for (int dx = -1; dx <= 1; ++dx) {
            const int sx = std::max(0, std::min(cw - 1, cx + dx));
            sum += plane[row + sx * pixel_stride];
            ++count;
        }
    }
    out_val = sum / count;
}

}  // namespace

bool ProcessYuvToRgba(
    const YuvFrame& frame,
    const ProcessParams& params,
    uint8_t* out_rgba,
    int out_stride_bytes
) {
    if (!frame.y || !frame.u || !frame.v || !out_rgba) return false;
    const int w = frame.width;
    const int h = frame.height;
    if (w <= 2 || h <= 2) return false;

    const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<uint8_t> luma(n);

    // 1) Salin Y plane ke buffer rapat (kontigu) untuk akses cache-friendly
    for (int y = 0; y < h; ++y) {
        const uint8_t* src_row = frame.y + y * frame.y_row_stride;
        uint8_t* dst_row = luma.data() + y * w;
        std::copy_n(src_row, w, dst_row);
    }

    // 2) Denoise ringan (bilateral edge-preserving)
    const float denoise = ClampF(params.denoise_strength, 0.0f, 1.0f);
    std::vector<uint8_t> work(n);
    if (denoise > 0.01f) {
        FastBilateralDenoiseY(luma, work, w, h, denoise);
        luma.swap(work);
    }

    // 3) Menjernihkan (natural clarity / unsharp mask dengan coring)
    const float clarity = ClampF(params.clarity_strength, 0.0f, 1.0f);
    if (clarity > 0.01f) {
        NaturalClarityY(luma, work, w, h, clarity);
        luma.swap(work);
    }

    // 4) Parameter Stabilizer (crop aman + kompensasi shift gyro)
    const float crop = ClampF(params.crop_ratio, 0.0f, 0.08f);
    const int max_shift_x = static_cast<int>(w * crop);
    const int max_shift_y = static_cast<int>(h * crop);
    const int offset_x = static_cast<int>(ClampF(params.shift_x, -1.0f, 1.0f) * max_shift_x);
    const int offset_y = static_cast<int>(ClampF(params.shift_y, -1.0f, 1.0f) * max_shift_y);

    const float scale = 1.0f - 2.0f * crop;
    const int cw = w / 2;
    const int ch = h / 2;
    const bool smooth_chroma = denoise > 0.15f;

    // 5) Konversi BT.601/BT.709-safe YUV -> RGBA dengan mode 1:1 natural (tanpa over-saturasi)
    for (int y = 0; y < h; ++y) {
        const float src_yf = (h * crop) + y * scale + offset_y;
        const int sy = std::max(0, std::min(h - 1, static_cast<int>(src_yf + 0.5f)));
        const int cy = sy / 2;

        uint8_t* dst = out_rgba + y * out_stride_bytes;
        const uint8_t* y_row = luma.data() + sy * w;

        for (int x = 0; x < w; ++x) {
            const float src_xf = (w * crop) + x * scale + offset_x;
            const int sx = std::max(0, std::min(w - 1, static_cast<int>(src_xf + 0.5f)));
            const int cx = sx / 2;

            const int Y = static_cast<int>(y_row[sx]);
            int U = 128;
            int V = 128;
            if (smooth_chroma) {
                SmoothChroma3x3(frame.u, frame.u_row_stride, frame.u_pixel_stride, cw, ch, cx, cy, U);
                SmoothChroma3x3(frame.v, frame.v_row_stride, frame.v_pixel_stride, cw, ch, cx, cy, V);
            } else {
                U = frame.u[cy * frame.u_row_stride + cx * frame.u_pixel_stride];
                V = frame.v[cy * frame.v_row_stride + cx * frame.v_pixel_stride];
            }

            const float c = static_cast<float>(Y - 16);
            const float d = static_cast<float>(U - 128);
            const float e = static_cast<float>(V - 128);

            // Matriks BT.709 netral untuk warna 1:1 akurat dunia nyata
            float rf = 1.164f * c + 1.793f * e;
            float gf = 1.164f * c - 0.213f * d - 0.533f * e;
            float bf = 1.164f * c + 2.112f * d;

            // Mode 1:1 mempertahankan warna & kontras asli sensor.
            // Mode non-natural memberi sedikit micro-contrast boost.
            if (!params.natural_mode) {
                rf = (rf - 128.0f) * 1.06f + 128.0f;
                gf = (gf - 128.0f) * 1.06f + 128.0f;
                bf = (bf - 128.0f) * 1.06f + 128.0f;
            }

            const int idx = x * 4;
            dst[idx + 0] = ClampU8(static_cast<int>(rf + 0.5f));
            dst[idx + 1] = ClampU8(static_cast<int>(gf + 0.5f));
            dst[idx + 2] = ClampU8(static_cast<int>(bf + 0.5f));
            dst[idx + 3] = 255;
        }
    }

    return true;
}

}  // namespace gocam
