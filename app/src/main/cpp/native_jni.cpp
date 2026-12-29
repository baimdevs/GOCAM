#include <android/bitmap.h>
#include <jni.h>
#include "gocam_engine.h"

extern "C" JNIEXPORT jboolean JNICALL
Java_com_gocam_id_NativeBridge_processYuvToBitmap(
    JNIEnv* env,
    jobject /* thiz */,
    jint width,
    jint height,
    jobject y_plane,
    jint y_row_stride,
    jobject u_plane,
    jint u_row_stride,
    jint u_pixel_stride,
    jobject v_plane,
    jint v_row_stride,
    jint v_pixel_stride,
    jobject out_bitmap,
    jboolean natural_mode,
    jfloat denoise_strength,
    jfloat clarity_strength,
    jfloat shift_x,
    jfloat shift_y,
    jfloat crop_ratio
) {
    auto* y_ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(y_plane));
    auto* u_ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(u_plane));
    auto* v_ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(v_plane));
    if (!y_ptr || !u_ptr || !v_ptr) {
        return JNI_FALSE;
    }

    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, out_bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }

    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, out_bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }

    gocam::YuvFrame frame{
        width,
        height,
        y_ptr,
        y_row_stride,
        u_ptr,
        u_row_stride,
        u_pixel_stride,
        v_ptr,
        v_row_stride,
        v_pixel_stride
    };

    gocam::ProcessParams params{
        natural_mode == JNI_TRUE,
        denoise_strength,
        clarity_strength,
        shift_x,
        shift_y,
        crop_ratio
    };

    const bool ok = gocam::ProcessYuvToRgba(
        frame,
        params,
        static_cast<uint8_t*>(pixels),
        static_cast<int>(info.stride)
    );

    AndroidBitmap_unlockPixels(env, out_bitmap);
    return ok ? JNI_TRUE : JNI_FALSE;
}
