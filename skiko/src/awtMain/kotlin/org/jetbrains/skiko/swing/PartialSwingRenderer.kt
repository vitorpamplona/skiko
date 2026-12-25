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
 * Renders content off-screen, keeps the pixels of the previous frame, and repaints only what changed.
 *
 * It takes a recording of the frame to know what changed, so content is drawn into a picture first.
 */
@OptIn(InternalSkikoApi::class)
internal abstract class PartialSwingRenderer(
    swingLayerProperties: SwingLayerProperties,
    private val renderDelegate: SkikoRenderDelegate,
    analytics: SkiaLayerAnalytics,
    graphicsApi: GraphicsApi
) : SwingRendererBase(swingLayerProperties, analytics, graphicsApi) {
    private val painter = SoftwareSwingPainter(swingLayerProperties)
    private val recorder = PictureRecorder()
    private val damageTracker = DamageTracker()
    private var canvas: Canvas? = null

    /** The last frame, where Swing gets it from. */
    protected val pixels = Bitmap()

    /**
     * Returns a canvas for frames of the size of [pixels], which just changed. It has to keep its content from one
     * frame to the next.
     */
    protected abstract fun createCanvas(): Canvas

    /** Runs [block], which draws on the canvas or creates it. */
    protected open fun inRenderScope(block: () -> Unit) = block()

    /** Brings [areas] of [pixels] up to date after something was drawn there. */
    protected open fun readPixels(areas: List<IRect>) = Unit

    override fun dispose() {
        super.dispose()
        painter.dispose()
        canvas = null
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
        if (!rendersAhead || !hasFrame(width, height)) {
            render(width, height, nanoTime)
        }
        painter.drawPixels(g, pixels)
    }

    private fun hasFrame(width: Int, height: Int) = canvas != null && pixels.width == width && pixels.height == height

    private fun render(width: Int, height: Int, nanoTime: Long): List<IRect>? {
        if (width == 0 || height == 0) return emptyList()

        renderDelegate.onRender(recorder.beginRecording(0f, 0f, width.toFloat(), height.toFloat()), width, height, nanoTime)
        val frame = damageTracker.finishRecording(recorder, width, height)
        val isResized = !hasFrame(width, height)
        val damage = if (isResized || !rendersAhead) null else frame.damage
        val areas = damage ?: listOf(IRect.makeWH(width, height))

        frame.picture.use { picture ->
            if (areas.isEmpty()) return@use
            inRenderScope {
                if (isResized) {
                    canvas = null
                    pixels.allocPixelsFlags(ImageInfo.makeS32(width, height, ColorAlphaType.PREMUL), false)
                    canvas = createCanvas()
                }
                val canvas = canvas!!
                areas.fastForEach { area ->
                    canvas.save()
                    canvas.clipRect(area.toRect())
                    canvas.clear(Color.TRANSPARENT)
                    canvas.drawPicture(picture)
                    canvas.restore()
                }
                readPixels(areas)
            }
            areas.fastForEach { painter.updatePixels(pixels, it) }
        }
        return damage
    }
}
