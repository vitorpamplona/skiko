@file:OptIn(InternalSkikoApi::class)

package org.jetbrains.skiko.node

import org.jetbrains.skia.*
import org.jetbrains.skia.impl.use
import org.jetbrains.skiko.InternalSkikoApi
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Repaints the damage of random frames, and compares the result with all of the frame painted anew. */
class RandomRepaintTest {
    private val context = RenderNodeContext().apply {
        setLightingInfo(100f, 0f, 600f, 800f, 0.1f, 0.25f)
    }

    private fun fill(color: Int, antiAlias: Boolean = false) = Paint().apply {
        this.color = color
        isAntiAlias = antiAlias
    }

    private fun gradient(x0: Float, y0: Float, x1: Float, y1: Float, from: Int, to: Int) = Shader.makeLinearGradient(
        Point(x0, y0), Point(x1, y1), Gradient(Gradient.Colors(arrayOf(Color4f(from), Color4f(to)), tileMode = FilterTileMode.CLAMP))
    )

    private fun node(x: Float, y: Float, w: Float, h: Float, clip: Boolean = true, draw: (Canvas) -> Unit = {}) =
        RenderNode(context).apply {
            bounds = Rect.makeXYWH(x, y, w, h)
            this.clip = clip
            record(draw)
        }

    private fun RenderNode.record(draw: (Canvas) -> Unit) {
        draw(beginRecording())
        endRecording()
    }

    private fun RenderNode.moveTo(x: Float, y: Float) {
        bounds = Rect.makeXYWH(x, y, bounds.width, bounds.height)
    }

    /** A window that keeps its pixels, and repaints them as [tracker] says. */
    private class Screen {
        private val recorder = PictureRecorder()
        private val tracker = DamageTracker()
        private var kept: Surface? = null
        var partialFrames = 0
        /** The most pixels that were wrong in one frame, and by how much. */
        var worstOutliers = 0
        var worstDifference = 0

        fun frame(
            width: Int = WIDTH, height: Int = HEIGHT, maxDifference: Int = 0, maxOutliers: Int = 0,
            draw: (Canvas) -> Unit
        ): DamageTracker.Frame {
            val canvas = recorder.beginRecording(0f, 0f, width.toFloat(), height.toFloat())
            canvas.clear(Color.WHITE)
            draw(canvas)
            val frame = tracker.finishRecording(recorder, width, height)
            var surface = kept
            if (surface == null || surface.width != width || surface.height != height) {
                assertNull(frame.damage, "A new size has nothing to be compared with")
                surface?.close()
                surface = Surface.makeRasterN32Premul(width, height)
                kept = surface
            }
            if (frame.damage != null) partialFrames++
            for (area in frame.damage ?: listOf(IRect.makeWH(width, height))) {
                surface.canvas.save()
                surface.canvas.clipRect(area.toRect())
                surface.canvas.clear(Color.TRANSPARENT)
                surface.canvas.drawPicture(frame.picture)
                surface.canvas.restore()
            }
            Surface.makeRasterN32Premul(width, height).use { fresh ->
                fresh.canvas.drawPicture(frame.picture)
                compare(fresh, surface, frame, maxDifference, maxOutliers)
            }
            frame.picture.close()
            return frame
        }

        private fun compare(expected: Surface, actual: Surface, frame: DamageTracker.Frame, maxDifference: Int, maxOutliers: Int) {
            val width = expected.width
            fun pixels(surface: Surface) = Bitmap().use {
                it.allocN32Pixels(width, surface.height)
                surface.readPixels(it, 0, 0)
                it.readPixels()!!
            }
            val first = pixels(expected)
            val second = pixels(actual)
            if (first.contentEquals(second)) return
            var outliers = 0
            val examples = mutableListOf<String>()
            for (i in first.indices step 4) {
                val difference = (i until i + 4).maxOf { abs((first[it].toInt() and 0xFF) - (second[it].toInt() and 0xFF)) }
                worstDifference = maxOf(worstDifference, difference)
                if (difference > maxDifference) {
                    outliers++
                    if (examples.size < 5) examples += "${i / 4 % width},${i / 4 / width} by $difference"
                }
            }
            worstOutliers = maxOf(worstOutliers, outliers)
            if (outliers > maxOutliers) {
                fail("$outliers pixels differ, like $examples. Damage ${frame.damage?.map { it.text() }}")
            }
        }

        private fun IRect.text() = "[$left,$top..$right,$bottom]"
    }

    @Test
    fun `random feeds look the same as painted as a whole`() =
        // Blending into a clipped layer may round differently, and round clips get another shape by a pixel or two when
        // the border of a repainted area cuts through them.
        randomFeeds(seeds = SEEDS, smooth = false, maxDifference = 2, maxOutliers = 4)

    // The border of a repainted area cuts through antialiased edges, see DamageTrackerTest.
    @Test
    fun `random feeds with antialiasing look the same as painted as a whole`() =
        randomFeeds(seeds = SEEDS, smooth = true, maxDifference = 48, maxOutliers = 8)

    /** Scrolls feeds as an app draws them, while everything around and inside of them changes. */
    private fun randomFeeds(seeds: Int, smooth: Boolean, maxDifference: Int, maxOutliers: Int) {
        var frames = 0
        var partialFrames = 0
        var worstOutliers = 0
        var worstDifference = 0
        val firstSeed = System.getenv("SKIKO_TEST_REPAINT_SEED")?.toInt() ?: 1
        for (seed in firstSeed until firstSeed + seeds) {
            val screen = Screen()
            val feed = RandomFeed(Random(seed), smooth)
            repeat(FRAMES_PER_SEED) { frame ->
                val changes = feed.next()
                try {
                    screen.frame(feed.width, feed.height, maxDifference, maxOutliers) { feed.draw(it) }
                } catch (e: AssertionError) {
                    throw AssertionError("Seed $seed, frame $frame (smooth=$smooth), after $changes: ${e.message}", e)
                }
                frames++
            }
            partialFrames += screen.partialFrames
            worstOutliers = maxOf(worstOutliers, screen.worstOutliers)
            worstDifference = maxOf(worstDifference, screen.worstDifference)
        }
        println("$frames frames, $partialFrames repainted in part, at worst $worstOutliers pixels off by more than $maxDifference, and $worstDifference")
        // Otherwise it would test nothing.
        assertTrue(partialFrames > frames / 8, "Only $partialFrames of $frames frames were repainted in part")
    }

    private inner class RandomFeed(val random: Random, val smooth: Boolean) {
        var width = WIDTH
        var height = HEIGHT

        private inner class Card(var top: Float, val height: Float) {
            val color = randomColor()
            val seed = random.nextInt()
            val picture = node(8f, 8f, 30f, 24f)
            val badge = node(24f, 18f, 24f, 20f)
            val inner = node(50f, 20f, 80f, 40f, clip = random.nextBoolean())
            val node = node(0f, top, 400f, height, clip = random.nextInt(3) > 0)
            var step = 0
            val isAnimated = random.nextInt(5) == 0

            init {
                // Also some that change nothing about it.
                if (random.nextInt(3) == 0) picture.setClipRRect(RRect.makeXYWH(0f, 0f, 30f, 24f, 8f), antiAlias = smooth)
                if (random.nextInt(4) == 0) inner.alpha = 0.5f
                if (random.nextInt(8) == 0) inner.layerPaint = Paint().apply { alpha = 130 }
                if (random.nextInt(12) == 0) inner.layerPaint = Paint().apply { blendMode = BlendMode.MULTIPLY }
                if (random.nextInt(12) == 0) inner.layerPaint = Paint().apply { blendMode = BlendMode.SRC }
                if (random.nextInt(12) == 0) inner.layerPaint = Paint().apply { imageFilter = ImageFilter.makeBlur(3f, 3f, FilterTileMode.DECAL) }
                if (smooth && random.nextInt(8) == 0) {
                    badge.setClipRect(Rect.makeWH(24f, 20f))
                    badge.shadowElevation = 6f
                }
                if (smooth && random.nextInt(8) == 0) badge.rotationZ = 20f
                if (smooth && random.nextInt(8) == 0) inner.scaleX = 0.7f
                recordAll()
            }

            fun recordPicture() = picture.record { canvas ->
                canvas.drawRect(Rect.makeWH(30f, 24f), Paint().apply {
                    shader = gradient(0f, 0f, 30f, 24f, color, seed or 0xFF000000.toInt())
                })
                canvas.drawRect(Rect.makeXYWH((step * 3 % 24).toFloat(), 4f, 6f, 6f), fill(Color.BLACK))
            }

            fun recordAll() {
                recordPicture()
                badge.record { it.drawRect(Rect.makeWH(20f, 16f), fill(seed or 0xFF000000.toInt(), smooth)) }
                inner.record { canvas ->
                    canvas.drawRect(Rect.makeWH(70f, 30f), fill(0xFF334455.toInt()))
                    if (smooth) canvas.drawCircle(40f, 20f, 15f, fill(color, antiAlias = true))
                    badge.drawInto(canvas)
                }
                recordOwn()
            }

            fun recordOwn() = node.record { canvas ->
                if (seed % 3 == 0) canvas.drawRect(Rect.makeWH(400f, height), fill(0xFFF8F8FF.toInt()))
                if (seed % 5 == 0) canvas.drawRect(Rect.makeWH(300f, height), fill(0x40FF8800))
                canvas.drawString("Post $seed", 50f, 14f, font, fill(Color.BLACK, antiAlias = true))
                canvas.drawRect(Rect.makeXYWH(0f, height - 1f, 400f, 1f), fill(0xFF888888.toInt()))
                if (smooth) canvas.drawRRect(RRect.makeXYWH(2.5f, 2.5f, 180f, height - 6f, 9f), fill(color, true).apply {
                    mode = PaintMode.STROKE
                    strokeWidth = 1.5f
                })
                picture.drawInto(canvas)
                if (seed % 4 == 0) {
                    canvas.save()
                    canvas.clipRect(Rect.makeXYWH(40f, 10f, 60f, 30f))
                    inner.drawInto(canvas)
                    canvas.restore()
                } else if (seed % 7 == 0) {
                    canvas.saveLayer(null, Paint().apply { alpha = if (step % 2 == 0) 200 else 100 })
                    inner.drawInto(canvas)
                    canvas.restore()
                } else if (seed % 11 == 0) {
                    canvas.save()
                    canvas.clipRRect(RRect.makeXYWH(50f, 20f, 60f, 30f, if (step % 2 == 0) 4f else 14f), antiAlias = smooth)
                    inner.drawInto(canvas)
                    canvas.restore()
                } else {
                    inner.drawInto(canvas)
                }
            }
        }

        private fun randomColor() = random.nextInt() or 0xFF000000.toInt()

        private val cards = mutableListOf<Card>()
        private var viewport = Rect.makeXYWH(20f, 24f, 200f, 170f)
        private val root = node(0f, 0f, width.toFloat(), height.toFloat())
        private val list = node(0f, 0f, 10f, 10f)
        private val listParent = node(0f, 0f, 10f, 10f, clip = false)
        private val topBar = node(0f, 0f, 260f, 24f)
        private val button = node(150f, 150f, 36f, 36f)
        private val overlay = node(60f, 70f, 90f, 50f)
        private val underlay = node(0f, 0f, 260f, 220f)
        private val hasScrollbar = random.nextBoolean()
        private val hasUnevenBackground = random.nextInt(8) == 0
        private var hasOverlay = random.nextInt(4) == 0
        private val fadesOut = random.nextInt(8) == 0
        private val isListRound = random.nextInt(6) == 0
        private val readsBackdrop = random.nextInt(15) == 0
        private val hasLiveDrawable = random.nextInt(10) == 0
        private var scrollsX = 0f
        private var liveColor = Color.RED
        private val live = object : Drawable() {
            override fun onDraw(canvas: Canvas?) {
                canvas!!.drawRect(Rect.makeWH(12f, 12f), fill(liveColor))
            }
            override fun onGetBounds() = Rect.makeWH(12f, 12f)
        }

        init {
            var top = -300f
            while (top < 500f) {
                val card = Card(top, random.nextInt(30, 90).toFloat())
                cards += card
                top += card.height
            }
            topBar.record { it.drawRect(Rect.makeWH(260f, 24f), fill(if (random.nextBoolean()) 0xFF222222.toInt() else 0xA0222222.toInt())) }
            if (smooth) {
                button.setClipRRect(RRect.makeXYWH(0f, 0f, 36f, 36f, 18f), antiAlias = true)
                button.shadowElevation = 8f
            }
            button.record { it.drawRect(Rect.makeWH(36f, 36f), fill(0xFF6200EE.toInt())) }
            when (random.nextInt(4)) {
                0 -> overlay.alpha = 0.4f
                1 -> overlay.layerPaint = Paint().apply { imageFilter = ImageFilter.makeBlur(6f, 6f, FilterTileMode.DECAL) }
                2 -> overlay.layerPaint = Paint().apply { blendMode = BlendMode.PLUS }
            }
            overlay.record { it.drawRect(Rect.makeXYWH(20f, 10f, 40f, 20f), fill(0xFF00AA55.toInt())) }
            underlay.record { canvas ->
                canvas.drawRect(Rect.makeWH(400f, 400f), fill(0xFFFDFDFD.toInt()))
                if (hasUnevenBackground) canvas.drawRect(Rect.makeXYWH(40f, 40f, 60f, 60f), fill(0xFFFFDDDD.toInt()))
            }
            recordAll()
        }

        private fun recordAll() {
            list.bounds = Rect.makeXYWH(viewport.left, viewport.top, viewport.width, viewport.height)
            if (isListRound) list.setClipRRect(RRect.makeXYWH(0f, 0f, viewport.width, viewport.height, 12f), antiAlias = smooth)
            recordList()
            listParent.record { list.drawInto(it) }
            root.bounds = Rect.makeWH(width.toFloat(), height.toFloat())
            root.record { canvas ->
                underlay.drawInto(canvas)
                listParent.drawInto(canvas)
                topBar.drawInto(canvas)
                button.drawInto(canvas)
                if (hasOverlay) overlay.drawInto(canvas)
                if (hasLiveDrawable) canvas.drawDrawable(live, 200f, 100f)
                if (readsBackdrop) {
                    val blur = ImageFilter.makeBlur(4f, 4f, FilterTileMode.CLAMP)
                    canvas.saveLayer(Canvas.SaveLayerRec(Rect.makeXYWH(50f, 50f, 60f, 40f), backdrop = blur))
                    canvas.restore()
                }
            }
        }

        private fun recordList() = list.record { canvas ->
            if (fadesOut) canvas.saveLayer(null, null)
            cards.filter { it.top + it.height > 0 && it.top < viewport.height }.forEach { it.node.drawInto(canvas) }
            if (fadesOut) {
                canvas.drawRect(Rect.makeXYWH(0f, viewport.height - 30f, viewport.width, 30f), Paint().apply {
                    blendMode = BlendMode.DST_IN
                    shader = gradient(0f, viewport.height - 30f, 0f, viewport.height, Color.BLACK, Color.TRANSPARENT)
                })
                canvas.restore()
            }
            if (hasScrollbar) {
                val y = (-cards.first().top / 10f).toInt().toFloat()
                canvas.drawRect(Rect.makeXYWH(viewport.width - 6f, y, 4f, 30f), fill(0x80000000.toInt()))
            }
        }

        private var velocity = 0f

        /** Changes the scene, and returns what it did. */
        fun next(): String {
            val done = mutableListOf<String>()
            var recordsAll = false
            liveColor = randomColor()
            if (random.nextInt(12) == 0) velocity = random.nextInt(-30, 31).toFloat()
            val scroll = when (random.nextInt(20)) {
                0 -> 0f
                1 -> velocity + 0.5f
                2 -> random.nextInt(-250, 250).toFloat()
                else -> velocity
            }
            if (scroll != 0f) {
                done += "scroll $scroll"
                cards.forEach { it.top += scroll }
                // Ends stay out of sight, as items are reused.
                while (cards.first().top > -100f) {
                    val height = random.nextInt(30, 90).toFloat()
                    cards.add(0, Card(cards.first().top - height, height))
                }
                while (cards.last().run { top + height } < viewport.height + 100f) cards += Card(cards.last().run { top + height }, random.nextInt(30, 90).toFloat())
                cards.removeAll { it.top + it.height < -400f || it.top > viewport.height + 400f }
            }
            if (random.nextInt(40) == 0) {
                scrollsX = random.nextInt(-20, 20).toFloat()
                done += "sideways to $scrollsX"
            }
            cards.forEach { it.node.moveTo(scrollsX, it.top) }
            for (card in cards) {
                if (card.isAnimated && random.nextBoolean()) {
                    card.step++
                    card.recordPicture()
                }
            }
            if (random.nextInt(6) == 0) {
                val card = cards.random(random)
                val change = random.nextInt(8)
                done += "change $change of card at ${card.top}"
                card.step++
                when (change) {
                    0 -> card.recordAll()
                    1 -> card.recordOwn()
                    2 -> card.node.alpha = random.nextInt(1, 5) / 4f
                    3 -> {
                        val at = cards.indexOf(card)
                        cards.removeAt(at)
                        cards.drop(at).forEach { it.top -= card.height; it.node.moveTo(scrollsX, it.top) }
                    }
                    4 -> {
                        val at = cards.indexOf(card)
                        val added = Card(card.top, random.nextInt(30, 90).toFloat())
                        cards.drop(at).forEach { it.top += added.height; it.node.moveTo(scrollsX, it.top) }
                        added.node.moveTo(scrollsX, added.top)
                        cards.add(at, added)
                    }
                    5 -> card.inner.translationX = random.nextInt(-20, 20).toFloat()
                    6 -> card.inner.clip = !card.inner.clip
                    7 -> cards.shuffled(random).take(2).let { (a, b) ->
                        // Another drawing order, in the same places.
                        val first = cards.indexOf(a)
                        cards[cards.indexOf(b)] = a
                        cards[first] = b
                        cards.sortBy { it.top }
                    }
                }
            }
            if (random.nextInt(10) == 0) topBar.moveTo(0f, random.nextInt(-24, 1).toFloat()).also { done += "bar" }
            if (random.nextInt(20) == 0) button.moveTo(random.nextInt(100, 200).toFloat(), 150f).also { done += "button" }
            if (random.nextInt(30) == 0) overlay.record { it.drawRect(Rect.makeXYWH(20f, 10f, random.nextInt(60).toFloat(), 20f), fill(randomColor())) }.also { done += "overlay" }
            if (random.nextInt(60) == 0) {
                hasOverlay = !hasOverlay
                recordsAll = true
                done += "overlay shown $hasOverlay"
            }
            if (random.nextInt(60) == 0) {
                val top = random.nextInt(0, 40).toFloat()
                viewport = Rect.makeLTRB(random.nextInt(0, 30).toFloat(), top + if (random.nextInt(4) == 0) 0.5f else 0f, width - 20f, height - random.nextInt(30).toFloat())
                recordsAll = true
                done += "viewport $viewport"
            }
            if (random.nextInt(80) == 0) {
                width = random.nextInt(180, 320)
                height = random.nextInt(160, 280)
                viewport = Rect.makeLTRB(20f, 24f, width - 20f, height - 10f)
                recordsAll = true
                done += "size $width,$height"
            }
            if (random.nextInt(60) == 0) {
                context.setLightingInfo(random.nextInt(200).toFloat(), 0f, 600f, 800f, 0.1f, 0.25f)
                done += "light"
            }
            if (recordsAll) recordAll() else recordList()
            return done.toString()
        }

        fun draw(canvas: Canvas) = root.drawInto(canvas)
    }

    private val font = Font(FontMgr.default.matchFamilyStyle(null, FontStyle.NORMAL), 11f)

    private companion object {
        const val WIDTH = 260
        const val HEIGHT = 240
        const val FRAMES_PER_SEED = 80
        val SEEDS = System.getenv("SKIKO_TEST_REPAINT_SEEDS")?.toInt() ?: 60
    }
}
