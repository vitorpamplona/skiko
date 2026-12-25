@file:OptIn(ExperimentalSkikoApi::class)

package org.jetbrains.skiko.swing

import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.SkiaLayerAnalytics
import org.jetbrains.skiko.SkikoRenderDelegate
import org.jetbrains.skiko.node.RenderNode
import org.jetbrains.skiko.node.RenderNodeContext
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Covers [PartialSoftwareSwingRenderer], which keeps its pixels and repaints only what changed. */
class PartialRepaintTest {
    private var layerWidth = 100
    private val context = RenderNodeContext()

    private fun square(x: Float) = RenderNode(context).apply {
        bounds = Rect.makeXYWH(x, 10f, 20f, 20f)
        clip = true
        fill(Color.RED)
    }

    private fun RenderNode.fill(color: Int) {
        beginRecording().drawRect(Rect.makeWH(20f, 20f), Paint().apply { this.color = color })
        endRecording()
    }

    private val left = square(10f)
    private val right = square(70f)
    private var renders = 0

    private val renderer by lazy {
        PartialSoftwareSwingRenderer(
            object : SwingLayerProperties {
                override val width get() = layerWidth
                override val height get() = 50
                override val graphicsConfiguration: GraphicsConfiguration =
                    GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
                override val adapterPriority get() = error("Not needed")
                override val gpuResourceCacheLimit get() = 0L
            },
            SkikoRenderDelegate { canvas: Canvas, _, _, _ ->
                renders++
                left.drawInto(canvas)
                right.drawInto(canvas)
            },
            SkiaLayerAnalytics.Empty
        )
    }

    @Before
    fun setUp() {
        assumeFalse(GraphicsEnvironment.getLocalGraphicsEnvironment().isHeadlessInstance)
    }

    private fun test(block: () -> Unit) = SwingUtilities.invokeAndWait {
        try {
            block()
        } finally {
            renderer.dispose()
        }
    }

    private fun paint(target: BufferedImage) {
        val g = target.createGraphics()
        renderer.redraw(g)
        g.dispose()
    }

    private fun image() = BufferedImage(layerWidth, 50, BufferedImage.TYPE_INT_ARGB)

    @Test
    fun `renders only when asked to`() = test {
        assertNull(renderer.renderFrame(), "Nothing was drawn before the first frame")
        paint(image())
        paint(image())
        assertEquals(1, renders)
    }

    @Test
    fun `reports what changed and keeps the rest`() = test {
        renderer.renderFrame()
        right.fill(Color.BLUE)
        val damage = renderer.renderFrame()!!
        assertTrue(damage.isNotEmpty() && damage.all { it.left > 30 }, "Got ${damage.size} areas")

        val target = image()
        paint(target)
        assertEquals(Color.RED, target.getRGB(20, 20))
        assertEquals(Color.BLUE, target.getRGB(80, 20))
        assertEquals(0, target.getRGB(50, 20))
    }

    @Test
    fun `nothing to repaint when nothing changed`() = test {
        renderer.renderFrame()
        assertEquals(emptyList(), renderer.renderFrame())
    }

    @Test
    fun `a new size renders everything again`() = test {
        renderer.renderFrame()
        layerWidth = 120
        val target = image()
        paint(target)
        assertEquals(Color.RED, target.getRGB(20, 20))
        assertEquals(Color.RED, target.getRGB(80, 20))
        assertEquals(emptyList(), renderer.renderFrame())
    }
}
