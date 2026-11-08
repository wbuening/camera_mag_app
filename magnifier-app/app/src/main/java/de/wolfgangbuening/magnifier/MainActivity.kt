package de.wolfgangbuening.magnifier

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.os.Bundle
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import de.wolfgangbuening.magnifier.databinding.ActivityMainBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var analysisUseCase: ImageAnalysis? = null

    @Volatile
    private var isInverted = false
    @Volatile
    private var isLight = false
    @Volatile
    private var currentZoomRatio = 1.0f
    @Volatile
    private var isFrozen = false
    @Volatile
    private var shouldResetZoom = true

    // Letztes Frame – bereits rotiert; Zoom kommt von CameraX.
    @Volatile
    private var lastRawBitmap: Bitmap? = null
    private var frozenBaseBitmap: Bitmap? = null

    private lateinit var scaleGestureDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector

    private val invertMatrix = ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        )
    )

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 10
        private const val MIN_ZOOM = 1.0f
        private const val MAX_ZOOM = 10.0f
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        currentZoomRatio = MIN_ZOOM
        isFrozen = false
        shouldResetZoom = true

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        ViewCompat.setOnApplyWindowInsetsListener(binding.controlsLayout) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(16, 16, 16, 16 + systemBars.bottom)
            insets
        }

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS)
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setupControls()

        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val newZoom = (currentZoomRatio * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
                    applyZoom(newZoom)
                    return true
                }
            })

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                toggleFreeze()
                return true
            }
        })

        setupPinchToZoom()
    }

    private fun setupPinchToZoom() {
        val onTouchListener = View.OnTouchListener { _, event ->
            scaleGestureDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            true
        }
        binding.viewFinder.setOnTouchListener(onTouchListener)
        binding.processedImageView.setOnTouchListener(onTouchListener)
    }

    private fun setupControls() {
        binding.zoomSlider.max = ((MAX_ZOOM - MIN_ZOOM) * 10).toInt()
        updateZoomUI()

        binding.zoomSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    applyZoom(MIN_ZOOM + progress / 10.0f)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.invertToggle.setOnCheckedChangeListener { _, isChecked ->
            isInverted = isChecked
            applyInvertFilter()
            if (isFrozen) {
                // Im Freeze-Modus nur das eingefrorene Bild neu zeigen, Kamera ungebunden lassen.
                showFrozenBitmap()
            } else {
                startCamera()
            }
        }

        binding.lightToggle.setOnCheckedChangeListener { _, isChecked ->
            isLight = isChecked
            enableTorch(isLight)
        }

        applyInvertFilter()
    }

    private fun applyInvertFilter() {
        binding.processedImageView.colorFilter =
            if (isInverted) ColorMatrixColorFilter(invertMatrix) else null
    }

    private fun ActivityMainBinding.updateZoomText(zoom: Float) {
        zoomText.text = String.format("%.1fx", zoom)
    }

    private fun updateZoomUI() {
        val progress = ((currentZoomRatio - MIN_ZOOM) * 10).toInt().coerceIn(0, binding.zoomSlider.max)
        binding.zoomSlider.setProgress(progress, false)
        binding.updateZoomText(currentZoomRatio)
    }

    private fun applyZoom(ratio: Float) {
        currentZoomRatio = ratio
        if (isFrozen) {
            runOnUiThread {
                showFrozenZoom()
                updateZoomUI()
            }
        } else {
            runOnUiThread {
                camera?.let { cam ->
                    val range = cam.cameraInfo.zoomState.value
                    val clamped = if (range != null) {
                        ratio.coerceIn(range.minZoomRatio, range.maxZoomRatio)
                    } else {
                        ratio.coerceIn(MIN_ZOOM, MAX_ZOOM)
                    }
                    currentZoomRatio = clamped
                    cam.cameraControl.setZoomRatio(clamped)
                    updateZoomUI()
                }
            }
        }
    }

    // Digitales Zoom auf dem eingefrorenen Bild – per ImageView-Matrix, ohne Bitmap-Kopien.
    private fun showFrozenZoom() {
        val base = frozenBaseBitmap ?: return
        binding.processedImageView.setImageBitmap(base)
        binding.processedImageView.visibility = View.VISIBLE
        binding.viewFinder.visibility = View.INVISIBLE

        val v = binding.processedImageView
        if (currentZoomRatio <= MIN_ZOOM || v.width == 0 || v.height == 0 || v.drawable == null) {
            v.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        } else {
            v.scaleType = android.widget.ImageView.ScaleType.MATRIX
            val sx = v.width.toFloat() / v.drawable.intrinsicWidth
            val sy = v.height.toFloat() / v.drawable.intrinsicHeight
            val fit = minOf(sx, sy)
            val matrix = Matrix().apply {
                postScale(fit * currentZoomRatio, fit * currentZoomRatio, v.width / 2f, v.height / 2f)
            }
            v.setImageMatrix(matrix)
        }
    }

    private fun showFrozenBitmap() {
        val raw = lastRawBitmap ?: return
        frozenBaseBitmap = raw
        showFrozenZoom()

        binding.zoomSlider.isEnabled = true
        binding.lightToggle.isEnabled = false
        binding.invertToggle.isEnabled = true
    }

    private fun toggleFreeze() {
        if (lastRawBitmap == null) return

        isFrozen = !isFrozen

        if (isFrozen) {
            // Freeze: nur Preview unbinden; Analyzer läuft weiter und hält Frames vor.
            unbindAllCamera()
            bindAnalysisOnly()
            showFrozenBitmap()
            enableTorch(false)
        } else {
            // Kamera wieder anbinden, Zoom- und Licht-Zustand erhalten.
            shouldResetZoom = false
            binding.processedImageView.setImageBitmap(null)
            startCamera()
        }
    }

    private fun unbindAllCamera() {
        cameraProvider?.unbindAll()
        camera = null
    }

    // Freeze: Analyzer bleibt gebunden und hält Frames vor, Preview wird entfernt.
    private fun bindAnalysisOnly() {
        val provider = cameraProvider ?: return
        val analysis = analysisUseCase ?: return
        try {
            camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, analysis
            )
        } catch (e: Exception) {
            Log.e("Magnifier", "Freeze rebind failed", e)
        }
    }

    private fun enableTorch(on: Boolean) {
        val cam = camera ?: return
        if (isFrozen) return
        try {
            if (on && cam.cameraInfo.hasFlashUnit()) {
                cam.cameraControl.enableTorch(true)
            } else {
                cam.cameraControl.enableTorch(false)
            }
        } catch (e: Exception) {
            Log.w("Magnifier", "Torch unavailable", e)
        }
    }

    private fun startCamera() {
        if (isFrozen) return

        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val provider = cameraProviderFuture.get()
            cameraProvider = provider

            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(binding.viewFinder.surfaceProvider)

            // ImageAnalysis liefert Frames für Freeze und Live-Invert.
            val analysis = ImageAnalysis.Builder()
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        try {
                            // Frame für Freeze-Aufnahme vorhalten.
                            val bitmap = imageProxyToBitmap(imageProxy)
                            val rotated = rotateBitmap(bitmap, imageProxy.imageInfo.rotationDegrees)
                            lastRawBitmap = rotated

                            // Live-Invert: Frame direkt ins ImageView, Invertierung als Farbfilter.
                            if (!isFrozen && isInverted) {
                                runOnUiThread {
                                    binding.processedImageView.setImageBitmap(rotated)
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("Magnifier", "Frame processing failed", e)
                        } finally {
                            imageProxy.close()
                        }
                    }
                }

            analysisUseCase = analysis

            try {
                unbindAllCamera()
                camera = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                )

                if (shouldResetZoom) {
                    currentZoomRatio = MIN_ZOOM
                }
                applyZoom(currentZoomRatio)
                enableTorch(isLight)
                shouldResetZoom = false

                runOnUiThread {
                    binding.viewFinder.visibility = View.VISIBLE
                    if (isInverted) {
                        // ImageView zeigt Frames mit Color-Filter (keine Frame-Kopien).
                        binding.processedImageView.visibility = View.VISIBLE
                    } else {
                        binding.processedImageView.setImageBitmap(null)
                        binding.processedImageView.visibility = View.GONE
                    }
                    updateZoomUI()
                }

            } catch (exc: Exception) {
                Toast.makeText(this, R.string.camera_init_failed, Toast.LENGTH_SHORT).show()
                Log.e("Magnifier", "Camera binding failed", exc)
            }

        }, ContextCompat.getMainExecutor(this))
    }

    private fun imageProxyToBitmap(imageProxy: ImageProxy): Bitmap {
        val planes = imageProxy.planes
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * imageProxy.width

        val bitmap = Bitmap.createBitmap(
            imageProxy.width + rowPadding / pixelStride,
            imageProxy.height,
            Bitmap.Config.ARGB_8888
        )
        buffer.rewind()
        bitmap.copyPixelsFromBuffer(buffer)
        return bitmap
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onResume() {
        super.onResume()
        if (isFrozen) return
        applyZoom(currentZoomRatio)
        enableTorch(isLight)
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (allPermissionsGranted()) {
                startCamera()
            } else {
                Toast.makeText(this, R.string.camera_permission_required, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }
}
