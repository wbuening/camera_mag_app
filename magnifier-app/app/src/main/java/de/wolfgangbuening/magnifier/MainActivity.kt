package de.wolfgangbuening.magnifier

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.activity.viewModels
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

    // Zustand (Zoom, Freeze, Filter, Licht) lebt im ViewModel und übersteht
    // damit auch die Activity-Recreation bei Rotation.
    private val viewModel: MainViewModel by viewModels()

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
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        ViewCompat.setOnApplyWindowInsetsListener(binding.controlsLayout) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(16, 16, 16, 16 + systemBars.bottom)
            insets
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Zustände aus dem ViewModel in die UI übernehmen, BEVOR die Listener
        // registriert werden – sonst würde das Setzen der Switch-States
        // direkt Kamera-Logik auslösen.
        binding.lightToggle.isChecked = viewModel.isLight
        binding.invertToggle.isChecked = viewModel.isInverted
        setupControls()

        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val newZoom = ZoomLogic.clamp(
                        viewModel.currentZoomRatio * detector.scaleFactor,
                        ZoomLogic.MIN_ZOOM,
                        viewModel.maxZoomRatio
                    )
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

        initCameraForState()
    }

    // ---------------- Kamera-Setup ----------------

    private fun initCameraForState() {
        if (!allPermissionsGranted()) {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS)
            return
        }
        if (viewModel.isFrozen) {
            // Nach Activity-Recreation im Freeze-Modus: Analyzer neu binden und
            // das im ViewModel überstandene Standbild wieder anzeigen.
            initCameraForFreeze()
        } else {
            startCamera()
        }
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
            viewModel.isInverted = isChecked
            applyInvertFilter()
            if (viewModel.isFrozen) {
                // Im Freeze-Modus nur das eingefrorene Bild neu zeigen, Kamera ungebunden lassen.
                showFrozenBitmap()
            } else {
                startCamera()
            }
        }

        binding.lightToggle.setOnCheckedChangeListener { _, isChecked ->
            viewModel.isLight = isChecked
            enableTorch(viewModel.isLight)
        }

        applyInvertFilter()
    }

    private fun applyInvertFilter() {
        binding.processedImageView.colorFilter =
            if (viewModel.isInverted) ColorMatrixColorFilter(invertMatrix) else null
    }

    private fun ActivityMainBinding.updateZoomText(zoom: Float) {
        zoomText.text = String.format("%.1fx", zoom)
    }

    // Basiswert des Zoom-Sliders: im Freeze der eingefrorene Kamerazoom,
    // sonst 1.0x. Der Slider kann im Freeze nicht darunter liegen.
    private fun zoomSliderBase() =
        if (viewModel.isFrozen) viewModel.frozenBaseZoom else ZoomLogic.MIN_ZOOM

    // Setzt die Slider-Obergrenze entsprechend dem aktuellen Modus.
    private fun updateZoomSliderMax() {
        binding.zoomSlider.max =
            ZoomLogic.sliderMax(viewModel.maxZoomRatio, zoomSliderBase())
    }

    private fun updateZoomUI() {
        val progress = ZoomLogic.sliderProgress(
            viewModel.currentZoomRatio, zoomSliderBase()
        ).coerceIn(0, binding.zoomSlider.max)
        binding.zoomSlider.setProgress(progress, false)
        binding.updateZoomText(viewModel.currentZoomRatio)
    }

    private fun applyZoom(ratio: Float) {
        if (viewModel.isFrozen) {
            // Im Freeze kann nicht unter den eingefrorenen Zoom hinausgezoomt
            // werden – das Standbild enthält diesen Zoom bereits.
            viewModel.currentZoomRatio = ZoomLogic.clamp(
                ratio, viewModel.frozenBaseZoom, viewModel.maxZoomRatio
            )
            runOnUiThread {
                showFrozenZoom()
                updateZoomUI()
            }
        } else {
            viewModel.currentZoomRatio = ratio
            runOnUiThread {
                camera?.let { cam ->
                    val range = cam.cameraInfo.zoomState.value
                    val clamped = if (range != null) {
                        ZoomLogic.clamp(ratio, range.minZoomRatio, range.maxZoomRatio)
                    } else {
                        ZoomLogic.clamp(ratio, ZoomLogic.MIN_ZOOM, viewModel.maxZoomRatio)
                    }
                    viewModel.currentZoomRatio = clamped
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
        val base = viewModel.frozenBaseBitmap ?: return
        val v = binding.processedImageView
        v.setImageBitmap(base)
        v.visibility = View.VISIBLE
        binding.viewFinder.visibility = View.INVISIBLE

        val factor = ZoomLogic.frozenFactor(
            viewModel.currentZoomRatio, viewModel.frozenBaseZoom
        )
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
        val raw = viewModel.lastRawBitmap ?: return
        viewModel.frozenBaseBitmap = raw
        showFrozenZoom()

        binding.zoomSlider.isEnabled = true
        binding.lightToggle.isEnabled = false
        binding.invertToggle.isEnabled = true
    }

    private fun toggleFreeze() {
        if (viewModel.lastRawBitmap == null) return

        viewModel.isFrozen = !viewModel.isFrozen

        if (viewModel.isFrozen) {
            // Freeze: nur Preview unbinden; Analyzer läuft weiter und hält Frames vor.
            // Kamerazoom als Referenz sichern – das Standbild enthält ihn bereits.
            viewModel.frozenBaseZoom = viewModel.currentZoomRatio
            updateZoomSliderMax()
            unbindAllCamera()
            bindAnalysisOnly()
            showFrozenBitmap()
            enableTorch(false)
        } else {
            // Kamera wieder anbinden, Zoom- und Licht-Zustand erhalten.
            viewModel.shouldResetZoom = false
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
        if (viewModel.isFrozen) return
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

    // Kamera + Analyzer neu aufbauen, wenn die Activity im Freeze-Modus
    // recreatet (z. B. Rotation): Standbild kommt aus dem ViewModel.
    private fun initCameraForFreeze() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                analysisUseCase = buildAnalysis()
                unbindAllCamera()
                camera = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, analysisUseCase
                )
                runOnUiThread {
                    updateZoomSliderMax()
                    if (viewModel.frozenBaseBitmap != null) {
                        showFrozenBitmap()
                    }
                    updateZoomUI()
                }
            } catch (e: Exception) {
                Toast.makeText(this, R.string.camera_init_failed, Toast.LENGTH_SHORT).show()
                Log.e("Magnifier", "Freeze re-init failed", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // Baut den ImageAnalysis-UseCase (Frames für Freeze und Live-Invert).
    private fun buildAnalysis(): ImageAnalysis =
        ImageAnalysis.Builder()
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
                        val rotated = BitmapUtils.rotate(bitmap, imageProxy.imageInfo.rotationDegrees)
                        viewModel.lastRawBitmap = rotated

                        // Live-Invert: Frame direkt ins ImageView, Invertierung als Farbfilter.
                        if (!viewModel.isFrozen && viewModel.isInverted) {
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

    private fun startCamera() {
        if (viewModel.isFrozen) return

        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val provider = cameraProviderFuture.get()
            cameraProvider = provider

            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(binding.viewFinder.surfaceProvider)

            val analysis = buildAnalysis()
            analysisUseCase = analysis

            try {
                unbindAllCamera()
                val cam = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                )
                camera = cam
                observeZoomRange(cam)

                if (viewModel.shouldResetZoom) {
                    viewModel.currentZoomRatio = ZoomLogic.MIN_ZOOM
                }
                applyZoom(viewModel.currentZoomRatio)
                enableTorch(viewModel.isLight)
                viewModel.shouldResetZoom = false

                runOnUiThread {
                    if (viewModel.isInverted) {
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
            viewModel.maxZoomRatio = state.maxZoomRatio
            if (viewModel.currentZoomRatio > viewModel.maxZoomRatio) {
                viewModel.currentZoomRatio = viewModel.maxZoomRatio
                try {
                    cam.cameraControl.setZoomRatio(viewModel.currentZoomRatio)
                } catch (e: Exception) {
                    Log.w("Magnifier", "Zoom clamp failed", e)
                }
            }
            updateZoomSliderMax()
            updateZoomUI()
        }
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onResume() {
        super.onResume()
        if (viewModel.isFrozen) return
        applyZoom(viewModel.currentZoomRatio)
        enableTorch(viewModel.isLight)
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
