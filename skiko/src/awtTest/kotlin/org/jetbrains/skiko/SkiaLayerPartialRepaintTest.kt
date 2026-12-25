package org.jetbrains.skiko

import kotlinx.coroutines.delay
import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skiko.node.RenderNode
import org.jetbrains.skiko.node.RenderNodeContext
import org.jetbrains.skiko.util.UiTestScope
import org.jetbrains.skiko.util.UiTestWindow
import org.jetbrains.skiko.util.uiTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.awt.Robot
import javax.swing.JWindow
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Compares what the window shows with the content painted as a whole, when only changes are repainted. */
class SkiaLayerPartialRepaintTest {
    private val context = RenderNodeContext()

    private fun RenderNode.fill(color: Int) {
        beginRecording().drawRect(Rect.makeWH(bounds.width, bounds.height), Paint().apply { this.color = color })
        endRecording()
    }

    private val nodes = List(12) { i ->
        RenderNode(context).apply {
            bounds = Rect.makeXYWH(10f + i % 4 * 90f, 10f + i / 4 * 60f, 40f, 30f)
            clip = true
            fill(Color.RED)
        }
    }

    private fun partialRepaintTest(block: suspend UiTestScope.(UiTestWindow) -> Unit) {
        uiTest {
            val window = UiTestWindow()
            try {
                window.layer.renderDelegate = SkikoRenderDelegate { canvas, _, _, _ ->
                    nodes.forEach { it.drawInto(canvas) }
                }
                window.setLocation(200, 200)
                window.setSize(400, 200)
                window.isUndecorated = true
                window.isVisible = true
                delay(1.seconds)
                block(window)
            } finally {
                window.dispose()
            }
        }
    }

    private fun assertShowsContent(window: UiTestWindow, message: String) {
        val shown = Robot().createScreenCapture(window.bounds)
        val content = window.layer.screenshot()!!
        val wrong = (0 until shown.width * shown.height).filter {
            val x = it % shown.width
            val y = it / shown.width
            val a = shown.getRGB(x, y)
            val b = content.getColor(x, y)
            (0..16 step 8).any { shift -> abs((a shr shift and 0xFF) - (b shr shift and 0xFF)) > 2 }
        }
        assertEquals(emptyList(), wrong.take(3).map { "${it % shown.width},${it / shown.width}" }, message)
    }

    @Test
    fun `the window shows every change`() = partialRepaintTest { window ->
        assertShowsContent(window, "First frame")
        val random = Random(1)
        repeat(20) { round ->
            // Several changes before one is painted, and several frames in a row.
            repeat(4) {
                val node = nodes.random(random)
                when (random.nextInt(3)) {
                    0 -> node.fill(random.nextInt() or 0xFF000000.toInt())
                    1 -> node.translationX = random.nextInt(50).toFloat()
                    2 -> node.alpha = random.nextInt(1, 5) / 4f
                }
                window.layer.needRender()
                if (random.nextBoolean()) delay(20.milliseconds)
            }
            delay(100.milliseconds)
            assertShowsContent(window, "Round $round")
        }
    }

    @Test
    fun `the window is complete after another one covered it`() = partialRepaintTest { window ->
        val cover = JWindow()
        cover.setBounds(250, 220, 100, 100)
        cover.contentPane.background = java.awt.Color.GREEN
        cover.isAlwaysOnTop = true
        cover.isVisible = true
        delay(300.milliseconds)
        nodes[0].fill(Color.BLUE)
        window.layer.needRender()
        delay(100.milliseconds)
        cover.dispose()
        delay(300.milliseconds)
        assertShowsContent(window, "Uncovered")
    }

    @Test
    fun `an animation is held back though its frames take no time`() = partialRepaintTest { window ->
        var frames = 0
        val content = window.layer.renderDelegate!!
        window.layer.renderDelegate = SkikoRenderDelegate { canvas, width, height, nanoTime ->
            frames++
            nodes[0].fill(0xFF000000.toInt() + frames)
            content.onRender(canvas, width, height, nanoTime)
            window.layer.needRender()
        }
        val start = System.nanoTime()
        window.layer.needRender()
        delay(1.seconds)
        val perSecond = frames * 1E9 / (System.nanoTime() - start)
        assertTrue(
            perSecond in 10.0..window.layer.backedLayer.getDisplayRefreshRate() * 1.3,
            "$perSecond frames per second"
        )
    }

    @Test
    fun `the window is complete after a resize`() = partialRepaintTest { window ->
        window.setSize(300, 150)
        delay(300.milliseconds)
        assertShowsContent(window, "Smaller")
        window.setSize(420, 220)
        delay(300.milliseconds)
        assertShowsContent(window, "Larger")
    }

    private var valueBefore: String? = null

    @Before
    fun enablePartialRepaint() {
        valueBefore = System.setProperty(PROPERTY, "true")
    }

    @After
    fun restoreProperty() {
        valueBefore?.let { System.setProperty(PROPERTY, it) } ?: System.clearProperty(PROPERTY)
    }
}

private const val PROPERTY = "skiko.rendering.software.partialRepaint"
