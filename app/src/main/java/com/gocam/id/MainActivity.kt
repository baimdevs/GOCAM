package com.gocam.id

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.widget.Button
import android.widget.Toast
import android.widget.ToggleButton
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var previewView: TextureView
    private lateinit var btnNatural: ToggleButton
    private lateinit var btnDenoise: ToggleButton
    private lateinit var btnClarity: ToggleButton
    private lateinit var btnStabilizer: ToggleButton
    private lateinit var btnCapture: Button
    private lateinit var btnSwitch: Button

    private lateinit var cameraManager: CameraManager
    private lateinit var sensorManager: SensorManager
    private var gyroSensor: Sensor? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var lensFacing = CameraCharacteristics.LENS_FACING_BACK
    private var sensorOrientation = 90
    private var previewSize = Size(1280, 720)
    private var captureSize = Size(1920, 1080)

    // Gyro state untuk kompensasi stabilizer (EMA low-pass)
    @Volatile private var smoothShiftX = 0f
    @Volatile private var smoothShiftY = 0f
    private var lastGyroNs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        btnNatural = findViewById(R.id.btnNatural)
        btnDenoise = findViewById(R.id.btnDenoise)
        btnClarity = findViewById(R.id.btnClarity)
        btnStabilizer = findViewById(R.id.btnStabilizer)
        btnCapture = findViewById(R.id.btnCapture)
        btnSwitch = findViewById(R.id.btnSwitch)

        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        btnCapture.setOnClickListener { takePhoto() }
        btnSwitch.setOnClickListener {
            lensFacing = if (lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            closeCamera()
            openCameraIfReady()
        }

        previewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                openCameraIfReady()
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    override fun onResume() {
        super.onResume()
        startBackgroundThread()
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        if (previewView.isAvailable) {
            openCameraIfReady()
        }
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        closeCamera()
        stopBackgroundThread()
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        if (lastGyroNs == 0L) {
            lastGyroNs = event.timestamp
            return
        }
        val dt = (event.timestamp - lastGyroNs) * 1e-9f
        lastGyroNs = event.timestamp
        if (dt <= 0f || dt > 0.1f) return

        // Integrasi pendek + damping agar hanya meredam getaran tangan kecil
        val rawX = (smoothShiftX + event.values[1] * dt * 3.5f).coerceIn(-1f, 1f)
        val rawY = (smoothShiftY + event.values[0] * dt * 3.5f).coerceIn(-1f, 1f)
        smoothShiftX = rawX * 0.85f
        smoothShiftY = rawY * 0.85f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun openCameraIfReady() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 100)
            return
        }
        openCamera()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            openCamera()
        }
    }

    private fun findCameraId(): String? {
        return cameraManager.cameraIdList.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.LENS_FACING) == lensFacing
        } ?: cameraManager.cameraIdList.firstOrNull()
    }

    private fun pickOptimalSize(choices: Array<Size>, maxW: Int, maxH: Int): Size {
        return choices
            .filter { it.width <= maxW && it.height <= maxH }
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: choices.first()
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        val cameraId = findCameraId() ?: return
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return
        val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888)
        captureSize = pickOptimalSize(yuvSizes, 4096, 3072)
        previewSize = pickOptimalSize(map.getOutputSizes(SurfaceTexture::class.java), 1920, 1080)

        imageReader?.close()
        imageReader = ImageReader.newInstance(
            captureSize.width,
            captureSize.height,
            ImageFormat.YUV_420_888,
            2
        ).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    processAndSaveImage(image)
                } finally {
                    image.close()
                }
            }, backgroundHandler)
        }

        cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                cameraDevice = device
                createSession()
            }
            override fun onDisconnected(device: CameraDevice) {
                device.close()
                cameraDevice = null
            }
            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                cameraDevice = null
            }
        }, backgroundHandler)
    }

    private fun createSession() {
        val device = cameraDevice ?: return
        val reader = imageReader ?: return
        val texture = previewView.surfaceTexture ?: return
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(texture)

        device.createCaptureSession(
            listOf(previewSurface, reader.surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(previewSurface)
                        applyNaturalCameraTuning(this)
                    }
                    session.setRepeatingRequest(req.build(), null, backgroundHandler)
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {}
            },
            backgroundHandler
        )
    }

    private fun applyNaturalCameraTuning(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)

        // Matikan penajaman & denoise bawaan ISP yang terlalu agresif agar C++ engine bekerja natural 1:1
        if (btnNatural.isChecked) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
            builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST)
        }

        // Aktifkan OIS hardware & EIS jika didukung perangkat
        if (btnStabilizer.isChecked) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            )
        }
    }

    private fun takePhoto() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = imageReader ?: return

        val captureReq = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            applyNaturalCameraTuning(this)
        }
        session.capture(captureReq.build(), null, backgroundHandler)
    }

    private fun processAndSaveImage(image: android.media.Image) {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val outBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val useStabilizer = btnStabilizer.isChecked
        val ok = NativeBridge.processYuvToBitmap(
            width = w,
            height = h,
            yPlane = yPlane.buffer,
            yRowStride = yPlane.rowStride,
            uPlane = uPlane.buffer,
            uRowStride = uPlane.rowStride,
            uPixelStride = uPlane.pixelStride,
            vPlane = vPlane.buffer,
            vRowStride = vPlane.rowStride,
            vPixelStride = vPlane.pixelStride,
            outBitmap = outBitmap,
            naturalMode = btnNatural.isChecked,
            denoiseStrength = if (btnDenoise.isChecked) 0.55f else 0.0f,
            clarityStrength = if (btnClarity.isChecked) 0.35f else 0.0f,
            shiftX = if (useStabilizer) smoothShiftX else 0f,
            shiftY = if (useStabilizer) smoothShiftY else 0f,
            cropRatio = if (useStabilizer) 0.04f else 0f
        )

        if (!ok) {
            outBitmap.recycle()
            return
        }

        val matrix = Matrix().apply {
            postRotate(sensorOrientation.toFloat())
            if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
                postScale(-1f, 1f)
            }
        }
        val finalBitmap = Bitmap.createBitmap(outBitmap, 0, 0, outBitmap.width, outBitmap.height, matrix, true)
        if (finalBitmap !== outBitmap) outBitmap.recycle()

        saveBitmapToGallery(finalBitmap)
        finalBitmap.recycle()
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        val time = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val filename = "GOCAM_$time.jpg"

        val saved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/GOCAM")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            uri?.let {
                contentResolver.openOutputStream(it)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
                }
                true
            } ?: false
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "GOCAM"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, filename)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            true
        }

        runOnUiThread {
            val msg = if (saved) "Foto tersimpan: $filename" else "Gagal menyimpan foto"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun closeCamera() {
        captureSession?.close()
        captureSession = null
        cameraDevice?.close()
        cameraDevice = null
        imageReader?.close()
        imageReader = null
    }

    private fun startBackgroundThread() {
        backgroundThread = HandlerThread("GocamWorker").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        backgroundThread?.join()
        backgroundThread = null
        backgroundHandler = null
    }
}
