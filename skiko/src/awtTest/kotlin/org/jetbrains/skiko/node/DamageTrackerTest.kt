@file:OptIn(InternalSkikoApi::class)

package org.jetbrains.skiko.node

import org.jetbrains.skia.*
import org.jetbrains.skia.impl.use
import org.jetbrains.skiko.InternalSkikoApi
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

private const val WIDTH = 240
private const val HEIGHT = 180

class DamageTrackerTest {
    private val context = RenderNodeContext().apply {
        setLightingInfo(WIDTH / 2f, 0f, 600f, 800f, 0.1f, 0.25f)
    }
    private val recorder = PictureRecorder()
    private val tracker = DamageTracker()
    private val kept = Surface.makeRasterN32Premul(WIDTH, HEIGHT)
    private var isFirst = true

    private fun fill(color: Int) = Paint().apply { this.color = color }

    private fun node(x: Float, y: Float, w: Float, h: Float, clip: Boolean = true, draw: (Canvas) -> Unit) =
        RenderNode(context).apply {
            bounds = Rect.makeXYWH(x, y, w, h)
            this.clip = clip
            record(draw)
        }

    private fun RenderNode.record(draw: (Canvas) -> Unit) {
        draw(beginRecording())
        endRecording()
    }

    private fun square(x: Float, y: Float, color: Int = Color.RED) =
        node(x, y, 20f, 20f) { it.drawRect(Rect.makeWH(20f, 20f), fill(color)) }

    /**
     * Finishes a frame, repaints its damage over the frame before it, and compares the result with
     * all of the frame painted anew.
     */
    private fun frame(maxDifference: Int = 0, maxOutliers: Int = 0, draw: (Canvas) -> Unit): List<IRect>? {
        val canvas = recorder.beginRecording(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat())
        canvas.clear(Color.WHITE)
        draw(canvas)
        val frame = tracker.finishRecording(recorder, WIDTH, HEIGHT)
        frame.picture.use { picture ->
            if (isFirst) assertNull(frame.damage, "The first frame has nothing to be compared with")
            isFirst = false
            for (area in frame.damage ?: listOf(IRect.makeWH(WIDTH, HEIGHT))) {
                kept.canvas.save()
                kept.canvas.clipRect(area.toRect())
                kept.canvas.clear(Color.TRANSPARENT)
                kept.canvas.drawPicture(picture)
                kept.canvas.restore()
            }
            Surface.makeRasterN32Premul(WIDTH, HEIGHT).use { fresh ->
                fresh.canvas.drawPicture(picture)
                assertSamePixels(fresh, kept, maxDifference, maxOutliers, frame.damage)
            }
        }
        return frame.damage
    }

    /** Fails when more than [maxOutliers] pixels differ by more than [maxDifference] in any channel. */
    private fun assertSamePixels(
        expected: Surface,
        actual: Surface,
        maxDifference: Int,
        maxOutliers: Int,
        damage: List<IRect>?
    ) {
        fun pixels(surface: Surface) = Bitmap().use {
            it.allocN32Pixels(WIDTH, HEIGHT)
            surface.readPixels(it, 0, 0)
            it.readPixels()!!
        }
        val first = pixels(expected)
        val second = pixels(actual)
        val outliers = (0 until WIDTH * HEIGHT).filter { pixel ->
            (pixel * 4 until pixel * 4 + 4).any {
                abs((first[it].toInt() and 0xFF) - (second[it].toInt() and 0xFF)) > maxDifference
            }
        }
        assertTrue(
            outliers.size <= maxOutliers,
            "${outliers.size} pixels differ, like ${outliers.take(3).map { "${it % WIDTH},${it / WIDTH}" }}, damage was " +
                damage?.joinToString { "[${it.left},${it.top}..${it.right},${it.bottom}]" }
        )
    }

    private fun assertDamage(damage: List<IRect>?, vararg areas: Rect) {
        assertNotNull(damage, "Expected some areas, not all of the frame")
        for (area in areas) {
            val found = damage.any {
                it.left <= area.left && it.top <= area.top && it.right >= area.right && it.bottom >= area.bottom
            }
            assertTrue(found, "$area is missing")
        }
        val margin = 4 * 2
        val expected = areas.sumOf { ((it.width + margin) * (it.height + margin)).toInt() }
        val actual = damage.sumOf { it.width * it.height }
        assertTrue(actual <= expected, "Expected no more than $expected pixels, got $actual")
    }

    @Test
    fun `equal frames have no damage`() {
        val node = square(10f, 10f)
        frame { node.drawInto(it) }
        assertEquals(emptyList(), frame { node.drawInto(it) })
    }

    @Test
    fun `a new recording damages only its node`() {
        val still = square(10f, 10f)
        val animated = square(100f, 100f)
        frame { still.drawInto(it); animated.drawInto(it) }
        animated.record { it.drawRect(Rect.makeWH(20f, 20f), fill(Color.BLUE)) }
        assertDamage(frame { still.drawInto(it); animated.drawInto(it) }, Rect.makeXYWH(100f, 100f, 20f, 20f))
    }

    @Test
    fun `a nested change damages only the nested node`() {
        val inner = square(50f, 40f)
        val outer = node(10f, 10f, 200f, 150f) {
            it.drawRect(Rect.makeWH(200f, 150f), fill(Color.GREEN))
            inner.drawInto(it)
        }
        frame { outer.drawInto(it) }
        inner.alpha = 0.5f
        assertDamage(frame { outer.drawInto(it) }, Rect.makeXYWH(60f, 50f, 20f, 20f))
    }

    @Test
    fun `moving damages the old and the new place`() {
        val node = square(10f, 10f)
        frame { node.drawInto(it) }
        node.translationX = 150f
        assertDamage(frame { node.drawInto(it) }, Rect.makeXYWH(10f, 10f, 20f, 20f), Rect.makeXYWH(160f, 10f, 20f, 20f))
    }

    @Test
    fun `moving a node takes its unclipped children along`() {
        val inner = square(60f, 60f)
        val outer = node(0f, 0f, 10f, 10f, clip = false) { inner.drawInto(it) }
        frame { outer.drawInto(it) }
        outer.translationX = 100f
        assertDamage(frame { outer.drawInto(it) }, Rect.makeXYWH(60f, 60f, 20f, 20f), Rect.makeXYWH(160f, 60f, 20f, 20f))
    }

    @Test
    fun `added and removed nodes are damage`() {
        val first = square(10f, 10f)
        val second = square(100f, 100f, Color.BLUE)
        val parent = node(0f, 0f, 200f, 150f) { first.drawInto(it) }
        frame { parent.drawInto(it) }
        parent.record { first.drawInto(it); second.drawInto(it) }
        assertDamage(frame { parent.drawInto(it) }, Rect.makeXYWH(100f, 100f, 20f, 20f))
        parent.record { second.drawInto(it) }
        assertDamage(frame { parent.drawInto(it) }, Rect.makeXYWH(10f, 10f, 20f, 20f))
    }

    @Test
    fun `nodes added to the frame itself are damage everywhere`() {
        val first = square(10f, 10f)
        val second = square(100f, 100f, Color.BLUE)
        frame { first.drawInto(it) }
        assertNull(frame { first.drawInto(it); second.drawInto(it) })
        assertNull(frame { second.drawInto(it) })
    }

    @Test
    fun `a node that takes the place of a deleted one is damage`() {
        // It may well get the same address.
        repeat(20) { i ->
            val node = square(10f, 10f, if (i % 2 == 0) Color.RED else Color.BLUE)
            val damage = frame { node.drawInto(it) }
            if (i > 0) assertDamage(damage, Rect.makeXYWH(10f, 10f, 20f, 20f))
            node.close()
        }
    }

    @Test
    fun `drawing nodes in another order is damage`() {
        val first = square(10f, 10f)
        val second = square(20f, 20f, Color.BLUE)
        val parent = node(0f, 0f, 200f, 100f) { first.drawInto(it); second.drawInto(it) }
        frame { parent.drawInto(it) }
        parent.record { second.drawInto(it); first.drawInto(it) }
        assertNotEquals(emptyList(), frame { parent.drawInto(it) })
    }

    @Test
    fun `a node drawn twice is damage in both places`() {
        val node = square(10f, 10f)
        val draw = { canvas: Canvas ->
            node.drawInto(canvas)
            canvas.save()
            canvas.translate(150f, 100f)
            node.drawInto(canvas)
            canvas.restore()
            Unit
        }
        frame(draw = draw)
        node.alpha = 0.5f
        assertDamage(frame(draw = draw), Rect.makeXYWH(10f, 10f, 20f, 20f), Rect.makeXYWH(160f, 110f, 20f, 20f))
    }

    @Test
    fun `drawing outside of nodes is damage everywhere only when it changes`() {
        val node = square(10f, 10f)
        fun draw(color: Int) = frame {
            it.drawRect(Rect.makeXYWH(50f, 50f, 20f, 20f), fill(color))
            node.drawInto(it)
        }
        draw(Color.RED)
        assertEquals(emptyList(), draw(Color.RED))
        assertNull(draw(Color.BLUE))
        assertEquals(emptyList(), draw(Color.BLUE))
    }

    @Test
    fun `a clip around a node in the frame is compared`() {
        val node = node(0f, 0f, 200f, 100f) { it.drawRect(Rect.makeWH(200f, 100f), fill(Color.RED)) }
        fun draw(hole: Float) = frame {
            it.save()
            it.clipRect(Rect.makeXYWH(hole, 10f, 20f, 20f), ClipMode.DIFFERENCE)
            node.drawInto(it)
            it.restore()
        }
        draw(10f)
        assertEquals(emptyList(), draw(10f))
        assertNotEquals(emptyList(), draw(60f))
    }

    @Test
    fun `another layer around a node is damage`() {
        val inner = square(50f, 40f)
        val outer = node(0f, 0f, 200f, 100f) {}
        fun draw(alpha: Int) {
            outer.record {
                it.saveLayer(null, Paint().apply { this.alpha = alpha })
                inner.drawInto(it)
                it.restore()
            }
            frame { outer.drawInto(it) }
        }
        draw(200)
        draw(80)
    }

    @Test
    fun `another shape of the clip around a node is damage`() {
        val inner = square(50f, 40f)
        val outer = node(0f, 0f, 200f, 100f) {}
        fun draw(radius: Float) {
            outer.record {
                it.save()
                it.clipRRect(RRect.makeXYWH(50f, 40f, 20f, 20f, radius), antiAlias = false)
                inner.drawInto(it)
                it.restore()
            }
            frame { outer.drawInto(it) }
        }
        draw(9f)
        draw(3f)
    }

    @Test
    fun `drawing in a clip of any shape is damage`() {
        val clips = listOf<(Canvas) -> Unit>(
            { it.clipRRect(RRect.makeXYWH(50f, 40f, 40f, 40f, 9f), antiAlias = true) },
            { it.clipRRect(RRect.makeXYWH(50f, 40f, 40f, 40f, 9f), antiAlias = false) },
            { it.clipPath(PathBuilder().addCircle(60f, 60f, 20f).detach(), antiAlias = true) },
            { it.clipRegion(Region().apply { setRect(IRect.makeXYWH(50, 40, 40, 40)) }, ClipMode.INTERSECT) },
            { it.clipRect(Rect.makeXYWH(55f, 50f, 20f, 20f), ClipMode.DIFFERENCE) },
        )
        for (clip in clips) {
            tracker.reset()
            isFirst = true
            val inner = square(55f, 45f)
            val outer = node(0f, 0f, 200f, 100f) {}
            fun draw(color: Int) {
                outer.record {
                    it.save()
                    clip(it)
                    it.drawRect(Rect.makeXYWH(40f, 30f, 60f, 60f), fill(color))
                    inner.drawInto(it)
                    it.restore()
                }
                frame { outer.drawInto(it) }
            }
            draw(Color.RED)
            draw(Color.BLUE)
            inner.record { it.drawRect(Rect.makeWH(20f, 20f), fill(Color.GREEN)) }
            // The damage cuts through the antialiased edge of the clip.
            frame(maxDifference = 48) { outer.drawInto(it) }
        }
    }

    @Test
    fun `an image drawn outside of nodes is compared by identity`() {
        fun image(color: Int) = Surface.makeRasterN32Premul(8, 8).use { it.canvas.clear(color); it.makeImageSnapshot() }
        val red = image(Color.RED)
        val blue = image(Color.BLUE)
        frame { it.drawImage(red, 5f, 5f) }
        assertEquals(emptyList(), frame { it.drawImage(red, 5f, 5f) })
        assertNull(frame { it.drawImage(blue, 5f, 5f) })
    }

    @Test
    fun `a blurred node damages what the blur reaches`() {
        val inner = square(100f, 80f)
        val outer = node(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat()) { inner.drawInto(it) }
        outer.layerPaint = Paint().apply { imageFilter = ImageFilter.makeBlur(8f, 8f, FilterTileMode.DECAL) }
        frame { outer.drawInto(it) }
        assertEquals(emptyList(), frame { outer.drawInto(it) })
        inner.record { it.drawRect(Rect.makeWH(20f, 20f), fill(Color.BLUE)) }
        frame { outer.drawInto(it) }
    }

    @Test
    fun `a node inside of a filtered layer damages what the filter reaches`() {
        val inner = square(100f, 80f)
        val blur = Paint().apply { imageFilter = ImageFilter.makeBlur(8f, 8f, FilterTileMode.DECAL) }
        val outer = node(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat()) {
            it.saveLayer(null, blur)
            inner.drawInto(it)
            it.restore()
        }
        frame { outer.drawInto(it) }
        inner.record { it.drawRect(Rect.makeWH(20f, 20f), fill(Color.BLUE)) }
        frame { outer.drawInto(it) }
        inner.translationX = 30f
        frame { outer.drawInto(it) }
    }

    @Test
    fun `a layer that erases around its content damages its clip`() {
        val background = node(0f, 0f, 200f, 100f) { it.drawRect(Rect.makeWH(200f, 100f), fill(Color.GREEN)) }
        val mask = square(50f, 40f)
        frame { background.drawInto(it); mask.drawInto(it) }
        mask.layerPaint = Paint().apply { blendMode = BlendMode.SRC }
        frame { background.drawInto(it); mask.drawInto(it) }
        mask.layerPaint = null
        frame { background.drawInto(it); mask.drawInto(it) }
    }

    @Test
    fun `a drawable that is not a node is redrawn every time`() {
        var color = Color.RED
        val drawable = object : Drawable() {
            override fun onDraw(canvas: Canvas?) {
                canvas!!.drawRect(Rect.makeWH(20f, 20f), fill(color))
            }
            override fun onGetBounds() = Rect.makeWH(20f, 20f)
        }
        val node = node(30f, 30f, 20f, 20f) { it.drawDrawable(drawable) }
        frame { node.drawInto(it) }
        color = Color.BLUE
        assertDamage(frame { node.drawInto(it) }, Rect.makeXYWH(30f, 30f, 20f, 20f))
    }

    @Test
    fun `a shadow is part of its node`() {
        val node = node(100f, 80f, 40f, 40f) { it.drawRect(Rect.makeWH(40f, 40f), fill(Color.RED)) }
        node.setClipRect(Rect.makeWH(40f, 40f))
        node.shadowElevation = 10f
        frame(maxDifference = 2) { node.drawInto(it) }
        node.translationX = 20f
        frame(maxDifference = 2) { node.drawInto(it) }
        context.setLightingInfo(0f, 100f, 300f, 800f, 0.3f, 0.5f)
        assertNotEquals(emptyList(), frame(maxDifference = 2) { node.drawInto(it) })
        node.shadowElevation = 0f
        frame(maxDifference = 2) { node.drawInto(it) }
    }

    @Test
    fun `reset forgets the previous frame`() {
        val node = square(10f, 10f)
        frame { node.drawInto(it) }
        tracker.reset()
        assertNull(frame { node.drawInto(it) })
    }

    @Test
    fun `random changes repaint like whole frames`() =
        // Not 0, as blending a clipped layer may round differently.
        randomChanges(maxDifference = 2, smooth = false)

    // Skia rasterizes an antialiased edge a little differently when a clip cuts through it, and more so when the
    // edge is slanted. That is in the pixels that were just painted, and is not a sign of a missed change: those
    // leave whole areas behind.
    @Test
    fun `random changes with transforms and shadows repaint like whole frames`() =
        randomChanges(maxDifference = 48, smooth = true, maxOutliers = 12)

    private fun randomChanges(maxDifference: Int, smooth: Boolean, maxOutliers: Int = 0) = repeat(20) { seed ->
        tracker.reset()
        isFirst = true
        val random = Random(seed)
        class Item(val node: RenderNode, val children: MutableList<Item> = mutableListOf(), var color: Int = 0) {
            fun recordAgain() {
                val size = node.bounds
                node.record { canvas ->
                    if (random.nextInt(3) > 0) canvas.drawRect(Rect.makeWH(size.width * 0.8f, size.height * 0.8f), fill(color))
                    children.forEach { it.node.drawInto(canvas) }
                }
            }
        }
        val items = mutableListOf<Item>()
        fun change(item: Item) {
            val node = item.node
            val position = { max: Int -> random.nextInt(-10, max).toFloat() }
            when (random.nextInt(if (smooth) 11 else 7)) {
                0 -> node.bounds = Rect.makeXYWH(position(120), position(90), random.nextInt(1, 120).toFloat(), random.nextInt(1, 90).toFloat())
                1 -> node.translationX = position(60)
                2 -> node.clip = !node.clip
                3 -> node.alpha = random.nextInt(1, 5) / 4f
                4 -> item.color = random.nextInt() or 0xFF000000.toInt()
                5 -> item.children.shuffle(random)
                6 -> node.layerPaint = if (random.nextBoolean()) null else Paint().apply {
                    blendMode = listOf(BlendMode.SRC_OVER, BlendMode.SRC, BlendMode.DST_IN, BlendMode.MULTIPLY).random(random)
                }
                7 -> node.rotationZ = random.nextInt(360).toFloat()
                8 -> node.scaleX = random.nextInt(1, 6) / 3f
                9 -> node.rotationY = random.nextInt(-50, 50).toFloat()
                10 -> {
                    node.setClipRect(Rect.makeWH(node.bounds.width, node.bounds.height))
                    node.shadowElevation = random.nextInt(0, 12).toFloat()
                }
            }
            item.recordAgain()
        }
        repeat(12) {
            val item = Item(node(0f, 0f, 60f, 60f) {}, color = random.nextInt() or 0xFF000000.toInt())
            items += item
            // Only into items made before, so that no node draws itself.
            items.random(random).takeIf { it !== item }?.children?.add(item)
            change(item)
        }
        items.forEach { it.recordAgain() }
        val roots = items.toMutableList()
        repeat(60) {
            repeat(random.nextInt(3)) { change(items.random(random)) }
            if (random.nextInt(6) == 0) roots.shuffle(random)
            if (random.nextInt(6) == 0) roots.remove(roots.last()) else if (roots.size < 5) roots += items.random(random)
            frame(maxDifference, maxOutliers) { canvas -> roots.take(5).forEach { it.node.drawInto(canvas) } }
        }
    }
}
