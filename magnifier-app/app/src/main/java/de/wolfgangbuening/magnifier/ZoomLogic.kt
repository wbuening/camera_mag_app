package de.wolfgangbuening.magnifier

/**
 * Reine Zoom-Logik, extrahiert aus MainActivity, um sie Unit-Testen zu können.
 *
 * Der Zoom-Slider arbeitet in Zehntel-Schritten (progress 0.1x).
 */
object ZoomLogic {
    const val MIN_ZOOM = 1.0f
    const val DEFAULT_MAX_ZOOM = 10.0f
    private const val STEPS_PER_FACTOR = 10

    /** Begrenzt [ratio] auf den gültigen Bereich [min] bis [max]. */
    fun clamp(ratio: Float, min: Float, max: Float): Float = ratio.coerceIn(min, max)

    /**
     * Slider-Obergrenze in Progress-Schritten. Im Freeze-Modus beginnt der
     * Slider bei [base] (dem eingefrorenen Zoom) statt bei 1.0x.
     */
    fun sliderMax(maxRatio: Float, base: Float): Int =
        ((maxRatio - base) * STEPS_PER_FACTOR).toInt().coerceAtLeast(1)

    /** Slider-Position (Progress) für einen given Zoom-Wrelativ zu [base]. */
    fun sliderProgress(zoom: Float, base: Float): Int =
        ((zoom - base) * STEPS_PER_FACTOR).toInt().coerceAtLeast(0)

    /**
     * Digital-Zoom-Faktor auf dem eingefrorenen Standbild. Das Standbild
     * enthält den Kamerazoom vom Freeze-Moment bereits; angewendet wird nur
     * der relative Aufschlag.
     */
    fun frozenFactor(currentZoom: Float, frozenBase: Float): Float =
        if (frozenBase <= 0f) 1.0f else currentZoom / frozenBase
}