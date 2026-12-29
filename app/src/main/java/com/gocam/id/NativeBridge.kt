package com.gocam.id

import android.graphics.Bitmap
import java.nio.ByteBuffer

object NativeBridge {
    init {
        System.loadLibrary("gocam_engine")
    }

    /**
     * Memproses frame YUV_420_888 langsung di C++ (ringan & cepat, tanpa OpenCV).
     *
     * @param outBitmap       Bitmap ARGB_8888 output
     * @param naturalMode     true = 1:1 true-to-life (warna & kontras natural tanpa over-saturasi)
     * @param denoiseStrength 0.0f (mati) .. 1.0f (maksimal)
     * @param clarityStrength 0.0f (mati) .. 1.0f (penajaman halus anti-halo)
     * @param shiftX          pergeseran horizontal stabilisasi (-1.0f .. 1.0f)
     * @param shiftY          pergeseran vertikal stabilisasi (-1.0f .. 1.0f)
     * @param cropRatio       rasio margin aman crop stabilizer (0.0 .. 0.08)
     */
    external fun processYuvToBitmap(
        width: Int,
        height: Int,
        yPlane: ByteBuffer,
        yRowStride: Int,
        uPlane: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vPlane: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int,
        outBitmap: Bitmap,
        naturalMode: Boolean,
        denoiseStrength: Float,
        clarityStrength: Float,
        shiftX: Float,
        shiftY: Float,
        cropRatio: Float
    ): Boolean
}
