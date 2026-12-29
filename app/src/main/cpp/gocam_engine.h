#pragma once

#include <cstdint>

namespace gocam {

struct YuvFrame {
    int width;
    int height;
    const uint8_t* y;
    int y_row_stride;
    const uint8_t* u;
    int u_row_stride;
    int u_pixel_stride;
    const uint8_t* v;
    int v_row_stride;
    int v_pixel_stride;
};

struct ProcessParams {
    bool natural_mode;       // 1:1 true-to-life tone curve (tanpa over-saturasi)
    float denoise_strength;  // 0.0f .. 1.0f
    float clarity_strength;  // 0.0f .. 1.0f
    float shift_x;           // -1.0f .. 1.0f (dari gyro)
    float shift_y;           // -1.0f .. 1.0f (dari gyro)
    float crop_ratio;        // 0.0f .. 0.08f (margin aman stabilizer)
};

// Memproses YUV_420_888 menjadi buffer RGBA_8888 (stride = width * 4).
bool ProcessYuvToRgba(
    const YuvFrame& frame,
    const ProcessParams& params,
    uint8_t* out_rgba,
    int out_stride_bytes
);

}  // namespace gocam
