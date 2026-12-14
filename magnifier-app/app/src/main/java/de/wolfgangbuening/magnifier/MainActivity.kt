package de.wolfgangbuening.magnifier

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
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
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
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
    // Tatsächliche Obergrenze des Geräts; wird aus dem ZoomState aktualisiert.
    @Volatile
    private var maxZoomRatio = MAX_ZOOM
    @Volatile
    private var isFrozen = false
    @Volatile
    private var shouldResetZoom = true

    // Letztes Frame – bereits rotiert; Zoom kommt von CameraX.
    @Volatile
    private var lastRawBitmap: Bitmap? = null
    private var frozenBaseBitmap: Bitmap? = null
    // Kamerazoom zum Zeitpunkt des Freezes; das Standbild enthält diesen Zoom
    // bereits, daher wird im Freeze-Modus nur RELATIV dazu weitergezoomt.
    @Volatile
    private var frozenBaseZoom = MIN_ZOOM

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
                    val newZoom = (currentZoomRatio * detector.scaleFactor).coerceIn(MIN_ZOOM, maxZoomRatio)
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
        updateZoomSliderMax()
        updateZoomUI()

        binding.zoomSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    applyZoom(zoomSliderBase() + progress / 10.0f)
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

    // Basiswert des Zoom-Sliders: im Freeze der eingefrorene Kamerazoom,
    // sonst 1.0x. Der Slider kann im Freeze nicht darunter liegen.
    private fun zoomSliderBase() = if (isFrozen) frozenBaseZoom else MIN_ZOOM

    // Setzt die Slider-Obergrenze entsprechend dem aktuellen Modus.
    private fun updateZoomSliderMax() {
        binding.zoomSlider.max = ((maxZoomRatio - zoomSliderBase()) * 10).toInt().coerceAtLeast(1)
    }

    private fun updateZoomUI() {
        val progress = ((currentZoomRatio - zoomSliderBase()) * 10).toInt().coerceIn(0, binding.zoomSlider.max)
        binding.zoomSlider.setProgress(progress, false)
        binding.updateZoomText(currentZoomRatio)
    }

    private fun applyZoom(ratio: Float) {
        if (isFrozen) {
            // Im Freeze kann nicht unter den eingefrorenen Zoom hinausgezoomt
            // werden – das Standbild enthält diesen Zoom bereits.
            currentZoomRatio = ratio.coerceIn(frozenBaseZoom, maxZoomRatio)
            runOnUiThread {
                showFrozenZoom()
                updateZoomUI()
            }
        } else {
            currentZoomRatio = ratio
            runOnUiThread {
                camera?.let { cam ->
                    val range = cam.cameraInfo.zoomState.value
                    val clamped = if (range != null) {
                        ratio.coerceIn(range.minZoomRatio, range.maxZoomRatio)
                    } else {
                        ratio.coerceIn(MIN_ZOOM, maxZoomRatio)
                    }
                    currentZoomRatio = clamped
                    cam.cameraControl.setZoomRatio(clamped)
                    updateZoomUI()
                }
            }
        }
    }

    // Digitales Zoom auf dem eingefrorenen Bild – per ImageView-Matrix, ohne Bitmap-Kopien.
    // Das Standbild enthält den Kamerazoom vom Freeze-Moment bereits; angewendet wird
    // daher nur der relative Aufschlag currentZoomRatio / frozenBaseZoom.
    private fun showFrozenZoom() {
        val base = frozenBaseBitmap ?: return
        val v = binding.processedImageView
        v.setImageBitmap(base)
        v.visibility = View.VISIBLE
        binding.viewFinder.visibility = View.INVISIBLE

        val factor = currentZoomRatio / frozenBaseZoom
        if (factor <= 1.0f) {
            // Kein Aufschlag ab Freeze-Moment: Bild randlos angezeigt.
            v.scaleType = ImageView.ScaleType.CENTER_CROP
            return
        }

        // Aufschlag > 1x: Matrix so aufbauen, dass die Bildmitte auf die View-Mitte
        // abgebildet wird. Sonst wandert das Bild beim Zoomen komplett vom Screen
        // weg und es wird schwarz.
        v.post {
            if (v.width == 0 || v.height == 0 || base.width == 0 || base.height == 0) return@post
            val sx = v.width.toFloat() / base.width
            val sy = v.height.toFloat() / base.height
            val s = maxOf(sx, sy) * factor
            val matrix = Matrix().apply {
                postScale(s, s)
                postTranslate(
                    v.width / 2f - s * base.width / 2f,
                    v.height / 2f - s * base.height / 2f
                )
            }
            v.scaleType = ImageView.ScaleType.MATRIX
            v.imageMatrix = matrix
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
            // Kamerazoom als Referenz sichern – das Standbild enthält ihn bereits.
            frozenBaseZoom = currentZoomRatio
            updateZoomSliderMax()
            unbindAllCamera()
            bindAnalysisOnly()
            showFrozenBitmap()
            enableTorch(false)
        } else {
            // Kamera wieder anbinden, Zoom- und Licht-Zustand erhalten.
            shouldResetZoom = false
            updateZoomSliderMax()
            binding.lightToggle.isEnabled = true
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
                            // toBitmap() liefert exakte Größe (ohne Row-Padding)
                            // und korrekte Farben; rotiert wird manuell, da
                            // toBitmap() die Rotation NICHT anwendet.
                            val bitmap = imageProxy.toBitmap()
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
                val cam = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                )
                camera = cam
                observeZoomRange(cam)

                if (shouldResetZoom) {
                    currentZoomRatio = MIN_ZOOM
                }
                applyZoom(currentZoomRatio)
                enableTorch(isLight)
                shouldResetZoom = false

                runOnUiThread {
                    if (isInverted) {
                        // ImageView zeigt Frames mit Color-Filter (keine Frame-Kopien).
                        // CENTER_CROP füllt den Bildschirm, damit das invertierte Bild
                        // nicht nur als Streifen in der Mitte erscheint; die Preview
                        // wird ausgeblendet, damit keine Ränder sichtbar sind.
                        binding.processedImageView.scaleType = ImageView.ScaleType.CENTER_CROP
                        binding.processedImageView.visibility = View.VISIBLE
                        binding.viewFinder.visibility = View.INVISIBLE
                    } else {
                        binding.processedImageView.setImageBitmap(null)
                        binding.processedImageView.visibility = View.GONE
                        binding.viewFinder.visibility = View.VISIBLE
                    }
                    updateZoomUI()
                }

            } catch (exc: Exception) {
                Toast.makeText(this, R.string.camera_init_failed, Toast.LENGTH_SHORT).show()
                Log.e("Magnifier", "Camera binding failed", exc)
            }

        }, ContextCompat.getMainExecutor(this))
    }

    // Beobachtet die tatsächliche Zoom-Grenze des Geräts (ZoomState-LiveData)
    // und passt Slider-Max, Clamping und Zoom-Text entsprechend an.
    private fun observeZoomRange(cam: Camera) {
        cam.cameraInfo.getZoomState().observe(this) { state ->
            Log.d("Magnifier", "Zoom range: ${state.minZoomRatio}x - ${state.maxZoomRatio}x")
            maxZoomRatio = state.maxZoomRatio
            if (currentZoomRatio > maxZoomRatio) {
                currentZoomRatio = maxZoomRatio
                try {
                    cam.cameraControl.setZoomRatio(currentZoomRatio)
                } catch (e: Exception) {
                    Log.w("Magnifier", "Zoom clamp failed", e)
                }
            }
            updateZoomSliderMax()
            updateZoomUI()
        }
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val w = bitmap.width
        val h = bitmap.height
        // Bei 90°/270° werden Breite und Höhe vertauscht.
        val swap = degrees == 90 || degrees == 270
        val newW = if (swap) h else w
        val newH = if (swap) w else h

        // Rotation um die Bildmitte: Quellbitmap mittig einzeichnen und dabei
        // um den Mittelpunkt der Ziel-Bitmap rotieren.
        val rotated = Bitmap.createBitmap(newW, newH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(rotated)
        canvas.translate(newW / 2f, newH / 2f)
        canvas.rotate(degrees.toFloat())
        canvas.drawBitmap(bitmap, -w / 2f, -h / 2f, null)
        return rotated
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
