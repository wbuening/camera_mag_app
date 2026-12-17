package de.wolfgangbuening.magnifier

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel

/**
 * Hält den App-Zustand (Zoom, Freeze, Filter, Licht) über die
 * Activity-Recreation hinweg – insbesondere übersteht damit auch die
 * Rotation das eingefrorene Standbild und den Zoom-Zustand.
 */
class MainViewModel : ViewModel() {

    var currentZoomRatio = ZoomLogic.MIN_ZOOM
    var maxZoomRatio = ZoomLogic.DEFAULT_MAX_ZOOM

    /** Kamerazoom zum Zeitpunkt des Freezes; Referenz für den Digital-Zoom. */
    var frozenBaseZoom = ZoomLogic.MIN_ZOOM

    var isInverted = false
    var isLight = false
    var isFrozen = false
    var shouldResetZoom = true

    /** Letztes analysiertes Frame (bereits rotiert); wird vom Analyzer-Thread geschrieben. */
    @Volatile
    var lastRawBitmap: Bitmap? = null

    /** Eingefrorenes Standbild. */
    var frozenBaseBitmap: Bitmap? = null

    override fun onCleared() {
        super.onCleared()
        lastRawBitmap = null
        frozenBaseBitmap = null
    }
}