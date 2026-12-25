@file:OptIn(ExperimentalSkikoApi::class)

package org.jetbrains.skiko.swing

import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.SkiaLayerProperties
import org.jetbrains.skiko.SkikoRenderDelegate
import org.jetbrains.skiko.node.RenderNode
import org.jetbrains.skiko.node.RenderNodeContext
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import java.awt.Dimension
import java.awt.Graphics
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.util.Collections
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.test.assertTrue

/** Covers what [SkiaSwingLayer] asks Swing to paint when it repaints partially. */
class SkiaSwingLayerPartialRepaintTest {
    private val context = RenderNodeContext()
    private val painted: MutableList<Rectangle> = Collections.synchronizedList(mutableListOf())

    private fun square(x: Float) = RenderNode(context).apply {
        bounds = Rect.makeXYWH(x, 20f, 20f, 20f)
        clip = true
        fill(Color.RED)
    }

    private fun RenderNode.fill(color: Int) {
        beginRecording().drawRect(Rect.makeWH(20f, 20f), Paint().apply { this.color = color })
        endRecording()
    }

    private val left = square(20f)
    private val right = square(200f)
    private lateinit var layer: SkiaSwingLayer
    private lateinit var frame: JFrame
    private var valueBefore: String? = null
    private var onRender: () -> Unit = {}

    @Before
    fun setUp() {
        valueBefore = System.setProperty(PROPERTY, "true")
        assumeFalse(GraphicsEnvironment.getLocalGraphicsEnvironment().isHeadlessInstance)
        SwingUtilities.invokeAndWait {
            layer = object : SkiaSwingLayer(
                SkikoRenderDelegate { canvas, _, _, _ ->
                    onRender()
                    left.drawInto(canvas)
                    right.drawInto(canvas)
                },
                properties = SkiaLayerProperties(renderApi = GraphicsApi.SOFTWARE_FAST)
            ) {
                override fun paint(g: Graphics) {
                    painted += g.clipBounds
                    super.paint(g)
                }
            }
            layer.preferredSize = Dimension(300, 100)
            frame = JFrame()
            frame.contentPane.add(layer)
            frame.pack()
            frame.isVisible = true
        }
        settle()
    }

    @After
    fun tearDown() {
        if (::frame.isInitialized) SwingUtilities.invokeAndWait { frame.dispose() }
        valueBefore?.let { System.setProperty(PROPERTY, it) } ?: System.clearProperty(PROPERTY)
    }

    private fun settle() {
        Thread.sleep(300)
        SwingUtilities.invokeAndWait {}
        painted.clear()
    }

    private fun waitForPaintOf(area: Rectangle) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (synchronized(painted) { painted.none { it.contains(area) } }) {
            assertTrue(System.nanoTime() < deadline, "$area was not painted, only $painted")
            Thread.sleep(5)
        }
    }

    @Test
    fun `a change paints only its own area`() = assertPaintsOnlyChange { layer.needRender() }

    @Test
    fun `repaint paints only the area of a change`() = assertPaintsOnlyChange { layer.repaint() }

    private fun assertPaintsOnlyChange(request: () -> Unit) {
        SwingUtilities.invokeAndWait {
            right.fill(Color.BLUE)
            request()
        }
        waitForPaintOf(Rectangle(200, 20, 20, 20))
        assertTrue(synchronized(painted) { painted.all { it.x > 150 } }, "Painted $painted")
    }

    @Test
    fun `an animation is held back though its frames take no time`() {
        var frames = 0
        val start = System.nanoTime()
        SwingUtilities.invokeAndWait {
            onRender = {
                frames++
                right.fill(0xFF000000.toInt() + frames)
                layer.needRender()
            }
            layer.needRender()
        }
        Thread.sleep(1000)
        SwingUtilities.invokeAndWait { onRender = {} }
        val perSecond = frames * 1E9 / (System.nanoTime() - start)
        val refreshRate = frame.graphicsConfiguration.device.displayMode.refreshRate.coerceAtLeast(62)
        assertTrue(perSecond in 10.0..refreshRate * 1.2, "$perSecond frames per second")
    }

    @Test
    fun `everything is painted when the window is repainted`() {
        SwingUtilities.invokeAndWait { frame.repaint() }
        waitForPaintOf(Rectangle(0, 0, 300, 100))
    }

    @Test
    fun `a change is painted even if Swing painted another part of the layer first`() {
        SwingUtilities.invokeAndWait {
            right.fill(Color.BLUE)
            // Renders the change, but can only draw this corner.
            layer.paintImmediately(0, 0, 10, 10)
        }
        waitForPaintOf(Rectangle(200, 20, 20, 20))
    }
}

private const val PROPERTY = "skiko.rendering.software.partialRepaint"
