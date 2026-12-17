package de.wolfgangbuening.magnifier

import android.graphics.Bitmap
import android.graphics.Canvas

/**
 * Bitmap-Hilfsfunktionen, extrahiert aus MainActivity.
 */
object BitmapUtils {

    /**
     * Rotiert das Bitmap um seinen Mittelpunkt. Bei 90°/270° werden
     * Breite und Höhe vertauscht. (Rotation um den Ursprung – wie es
     * [android.graphics.Matrix.postRotate] ohne Translation tun würde –
     * würde den Inhalt außerhalb des Zuschnitts werfen und ein leeres,
     * schwarzes Bild erzeugen.)
     */
    fun rotate(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val w = bitmap.width
        val h = bitmap.height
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
}