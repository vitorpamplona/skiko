@file:OptIn(ExperimentalSkikoApi::class)

package org.jetbrains.skiko.swing

import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.RenderException
import org.jetbrains.skiko.SkiaLayerAnalytics
import org.jetbrains.skiko.SkikoRenderDelegate
import org.jetbrains.skiko.hostOs
import org.jetbrains.skiko.node.RenderNode
import org.jetbrains.skiko.node.RenderNodeContext
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.AssumptionViolatedException
import org.junit.Before
import org.junit.Test
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.lang.reflect.InvocationTargetException
import javax.swing.SwingUtilities
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PartialSoftwareRepaintTest : PartialRepaintTest() {
    override fun createRenderer(properties: SwingLayerProperties, delegate: SkikoRenderDelegate) =
        PartialSoftwareSwingRenderer(properties, delegate, SkiaLayerAnalytics.Empty)
}

/** Skipped on machines without a GPU that Skiko supports. */
class PartialOpenGLRepaintTest : PartialRepaintTest() {
    private var oldValue: String? = null

    @Before
    fun enable() {
        assumeTrue(hostOs == OS.Linux)
        oldValue = System.setProperty(PROPERTY, "true")
    }

    @After
    fun restore() {
        oldValue?.let { System.setProperty(PROPERTY, it) } ?: System.clearProperty(PROPERTY)
    }

    override fun createRenderer(properties: SwingLayerProperties, delegate: SkikoRenderDelegate): SwingRenderer =
        try {
            LinuxOpenGLSwingRenderer(properties, delegate, SkiaLayerAnalytics.Empty)
        } catch (e: RenderException) {
            throw AssumptionViolatedException("No usable OpenGL", e)
        }

    private companion object {
        const val PROPERTY = "skiko.rendering.software.partialRepaint"
    }
}

/** Covers [PartialSwingRenderer]s, which keep their pixels and repaint only what changed. */
abstract class PartialRepaintTest {
    internal abstract fun createRenderer(properties: SwingLayerProperties, delegate: SkikoRenderDelegate): SwingRenderer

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
        createRenderer(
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
            }
        )
    }

    @Before
    fun setUp() {
        assumeFalse(GraphicsEnvironment.getLocalGraphicsEnvironment().isHeadlessInstance)
    }

    private fun test(block: () -> Unit) = try {
        SwingUtilities.invokeAndWait {
            // Outside of the try, so that a renderer that can't be created isn't created again.
            val renderer = renderer
            try {
                block()
            } finally {
                renderer.dispose()
            }
        }
    } catch (e: InvocationTargetException) {
        throw e.targetException // JUnit has to see a skipped test as such.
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

    @Test
    fun `opaque areas replace what is below and others blend with it`() = test {
        left.fill(0x80FF0000.toInt())
        val target = image()
        val g = target.createGraphics()
        g.color = java.awt.Color.GREEN
        g.fillRect(0, 0, layerWidth, 50)
        renderer.redraw(g)
        assertEquals(0xFF807F00.toInt(), target.getRGB(20, 20), "Translucent")
        assertEquals(Color.GREEN, target.getRGB(50, 20), "Nothing drawn")
        assertEquals(Color.RED, target.getRGB(80, 20))

        // Only opaque pixels here, which are painted without blending.
        g.color = java.awt.Color.GREEN
        g.fillRect(0, 0, layerWidth, 50)
        g.setClip(75, 15, 10, 10)
        renderer.redraw(g)
        assertEquals(Color.RED, target.getRGB(80, 20))
        assertEquals(Color.GREEN, target.getRGB(72, 20), "Outside of the clip")
        g.dispose()
    }
}
