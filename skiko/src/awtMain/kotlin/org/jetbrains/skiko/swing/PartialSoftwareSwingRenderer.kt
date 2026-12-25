package org.jetbrains.skiko.swing

import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.SkiaLayerAnalytics
import org.jetbrains.skiko.SkikoRenderDelegate

/** Renders content on the CPU like [SoftwareSwingRenderer], but repaints only what changed. */
internal class PartialSoftwareSwingRenderer(
    swingLayerProperties: SwingLayerProperties,
    renderDelegate: SkikoRenderDelegate,
    analytics: SkiaLayerAnalytics
) : PartialSwingRenderer(swingLayerProperties, renderDelegate, analytics, GraphicsApi.SOFTWARE_FAST) {
    private var canvas: Canvas? = null

    init {
        onDeviceChosen("Software")
        onContextInit(null)
    }

    override fun createCanvas(): Canvas {
        canvas?.close()
        return Canvas(pixels).also { canvas = it }
    }

    override fun dispose() {
        canvas?.close()
        super.dispose()
    }
}
