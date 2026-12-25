package org.jetbrains.skiko.swing

import org.jetbrains.skiko.*
import org.jetbrains.skia.IRect
import java.awt.Graphics2D

/**
 * Provides an interface for requesting content to be drawn on a [java.awt.Graphics2D].
 *
 * See [org.jetbrains.skiko.renderer.FrameDriver] for on-screen rendering
 */
internal interface SwingRenderer {
    /**
     * Should be called when [SwingRenderer] no longer needed to free native resources
     */
    fun dispose()

    /**
     * Draw content synchronously on given [java.awt.Graphics2D].
     * Content will be drawn off-screen using Skia engine and then passed to [java.awt.Graphics2D]
     */
    fun redraw(g: Graphics2D)

    /**
     * Whether a frame can be rendered with [renderFrame] before Swing is asked to paint, which tells what part
     * of the component has to be painted.
     */
    val rendersAhead: Boolean get() = false

    /**
     * Renders the next frame and keeps it for [redraw], which then only draws it. Only call it if [rendersAhead].
     *
     * @return the areas in which the frame differs from the previous one, in pixels, or null for everywhere.
     */
    fun renderFrame(): List<IRect>? = error("$this does not render ahead")
}

/**
 * Creates a [SwingRenderer] that will draw content provided by [renderDelegate]
 */
internal fun createSwingRenderer(
    swingLayerProperties: SwingLayerProperties,
    renderDelegate: SkikoRenderDelegate,
    renderApi: GraphicsApi,
    analytics: SkiaLayerAnalytics,
): SwingRenderer {
    if (renderApi == GraphicsApi.SOFTWARE_COMPAT || renderApi == GraphicsApi.SOFTWARE_FAST) {
        if (SkikoProperties.softwarePartialRepaint) {
            return PartialSoftwareSwingRenderer(swingLayerProperties, renderDelegate, analytics)
        }
        return SoftwareSwingRenderer(
            swingLayerProperties,
            renderDelegate,
            analytics
        )
    }
    return when (hostOs) {
        OS.MacOS -> MetalSwingRenderer(swingLayerProperties, renderDelegate, analytics)
        OS.Windows -> Direct3DSwingRenderer(swingLayerProperties, renderDelegate, analytics)
        OS.Linux -> LinuxOpenGLSwingRenderer(swingLayerProperties, renderDelegate, analytics)
        else -> SoftwareSwingRenderer(swingLayerProperties, renderDelegate, analytics)
    }
}