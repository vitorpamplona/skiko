package org.jetbrains.skiko.swing

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.IRect
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.impl.use
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.InternalSkikoApi
import org.jetbrains.skiko.SkiaLayerAnalytics
import org.jetbrains.skiko.SkikoRenderDelegate
import org.jetbrains.skiko.internal.fastForEach
import org.jetbrains.skiko.node.DamageTracker
import java.awt.Graphics2D

/**
 * Renders content on the CPU like [SoftwareSwingRenderer], but keeps the pixels of the previous frame and
 * repaints only what changed.
 *
 * It takes a recording of the frame to know what changed, so content is drawn into a picture first.
 */
@OptIn(InternalSkikoApi::class)
internal class PartialSoftwareSwingRenderer(
    swingLayerProperties: SwingLayerProperties,
    private val renderDelegate: SkikoRenderDelegate,
    analytics: SkiaLayerAnalytics
) : SwingRendererBase(
    swingLayerProperties,
    analytics,
    GraphicsApi.SOFTWARE_FAST
) {
    init {
        onDeviceChosen("Software")
    }

    private val painter = SoftwareSwingPainter(swingLayerProperties)
    private val pixels = Bitmap()
    private var canvas: Canvas? = null
    private val recorder = PictureRecorder()
    private val damageTracker = DamageTracker()

    init {
        onContextInit(null)
    }

    override fun dispose() {
        super.dispose()
        painter.dispose()
        canvas?.close()
        pixels.close()
        recorder.close()
        damageTracker.close()
    }

    override val rendersAhead: Boolean get() = true

    override fun renderFrame(): List<IRect>? {
        var damage: List<IRect>? = emptyList()
        inSizedDrawScope { width, height ->
            damage = render(width, height, System.nanoTime())
        }
        return damage
    }

    override fun onRender(g: Graphics2D, width: Int, height: Int, nanoTime: Long) {
        if (canvas == null || pixels.width != width || pixels.height != height) {
            render(width, height, nanoTime)
        }
        painter.drawPixels(g)
    }

    private fun render(width: Int, height: Int, nanoTime: Long): List<IRect>? {
        if (width == 0 || height == 0) return emptyList()

        renderDelegate.onRender(recorder.beginRecording(0f, 0f, width.toFloat(), height.toFloat()), width, height, nanoTime)
        val frame = damageTracker.finishRecording(recorder, width, height)

        val isResized = canvas == null || pixels.width != width || pixels.height != height
        if (isResized) {
            canvas?.close()
            pixels.allocPixelsFlags(ImageInfo.makeS32(width, height, ColorAlphaType.PREMUL), false)
            canvas = Canvas(pixels)
        }
        val damage = if (isResized) null else frame.damage

        frame.picture.use { picture ->
            val canvas = canvas!!
            (damage ?: listOf(IRect.makeWH(width, height))).fastForEach { area ->
                canvas.save()
                canvas.clipRect(area.toRect())
                canvas.clear(Color.TRANSPARENT)
                canvas.drawPicture(picture)
                canvas.restore()
                painter.updatePixels(pixels, area)
            }
        }
        return damage
    }
}
