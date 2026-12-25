package org.jetbrains.skiko.swing

import org.jetbrains.skiko.*
import org.jetbrains.skiko.renderer.RenderApiFallbackManager
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsConfiguration
import java.awt.Rectangle
import javax.accessibility.AccessibleContext
import javax.swing.JPanel
import javax.swing.SwingUtilities.isEventDispatchThread
import org.jetbrains.skiko.internal.fastForEach
import kotlin.math.ceil
import kotlin.math.floor
/**
 * Swing component that draws content provided by [renderDelegate] with GPU acceleration using Skia engine.
 *
 * Drawn content can be clipped by providing [ClipRectangle] to [clipComponents].
 *
 * This component can be used for better interop with Swing,
 * so all Swing functionality like z-ordering, double-buffering etc. will be taken into account during rendering.
 *
 * But if no interop with Swing is needed, it is better to use [SkiaLayer] instead.
 */
@Suppress("unused") // used in Compose Multiplatform
@ExperimentalSkikoApi
open class SkiaSwingLayer(
    renderDelegate: SkikoRenderDelegate,
    analytics: SkiaLayerAnalytics = SkiaLayerAnalytics.Empty,
    private val accessibleContextProvider: ((Component) -> AccessibleContext)? = null,
    private val properties: SkiaLayerProperties = SkiaLayerProperties()
) : JPanel() {
    internal companion object {
        init {
            Library.load()
        }
    }

    private var isInitialized = false

    @Volatile
    private var isDisposed = false

    val clipComponents: MutableList<ClipRectangle> = mutableListOf()

    private val renderDelegateWithClipping = SkikoRenderDelegate { canvas, width, height, nanoTime ->
        val scale = graphicsConfiguration.defaultTransform.scaleX.toFloat()
        // clipping
        clipComponents.fastForEach { component ->
            canvas.cutoutFromClip(component, scale)
        }
        renderDelegate.onRender(canvas, width, height, nanoTime)
    }

    private val swingLayerProperties = object : SwingLayerProperties {
        override val width: Int
            get() = this@SkiaSwingLayer.width
        override val height: Int
            get() = this@SkiaSwingLayer.height
        override val graphicsConfiguration: GraphicsConfiguration
            get() = this@SkiaSwingLayer.graphicsConfiguration
        override val adapterPriority: GpuPriority
            get() = this@SkiaSwingLayer.properties.adapterPriority
        override val gpuResourceCacheLimit: Long
            get() = this@SkiaSwingLayer.properties.gpuResourceCacheLimit
    }

    private val rendererManager = RenderApiFallbackManager<SwingRenderer>(
        properties.renderApi,
        factory = { renderApi, oldRenderer ->
            oldRenderer?.dispose()
            createSwingRenderer(swingLayerProperties, renderDelegateWithClipping, renderApi, analytics)
        }
    )

    private val renderer: SwingRenderer?
        get() = rendererManager.current

    private var repaintPacer: SwingRepaintPacer? = null
    private var waylandVisibility: WaylandVisibility? = null

    val renderApi: GraphicsApi
        get() = rendererManager.renderApi

    init {
        isOpaque = false
        layout = null
    }

    override fun removeNotify() {
        Logger.debug { "SkiaSwingLayer.awt#removeNotify $this" }
        dispose()
        super.removeNotify()
    }

    override fun addNotify() {
        Logger.debug { "SkiaSwingLayer.awt#addNotify $this" }
        super.addNotify()
        init(isInitialized)
    }

    private fun init(recreation: Boolean = false) {
        isDisposed = false
        rendererManager.findNextWorkingRenderApi(recreation)
        repaintPacer?.dispose()
        waylandVisibility?.dispose()
        waylandVisibility = if (renderer?.rendersAhead == true) WaylandVisibility.create(this) else null
        repaintPacer = when {
            // A frame that repaints little takes so little time that nothing else would hold an animation back.
            renderer?.rendersAhead == true -> SwingRepaintPacer(
                component = this,
                unpaceableFrameMillis = (1000 / MinMainstreamMonitorRefreshRate).toLong(),
                isHidden = { waylandVisibility?.isHidden == true },
                repaint = ::renderAndRepaintChanges
            )
            SkikoProperties.swingFramePacingEnabled -> SwingRepaintPacer(this)
            else -> null
        }
        isInitialized = true
    }

    fun dispose() {
        check(isEventDispatchThread()) { "Method should be called from AWT event dispatch thread" }
        if (isInitialized && !isDisposed) {
            repaintPacer?.dispose()
            repaintPacer = null
            waylandVisibility?.dispose()
            waylandVisibility = null
            // we should dispose renderer first (to cancel `draw` in rendering thread)
            renderer?.dispose()
            rendererManager.dispose()
            isDisposed = true
        }
    }

    /**
     * Requests a repaint of the layer content, like [repaint].
     *
     * When frame pacing is enabled ([SkikoProperties.swingFramePacingEnabled]) and Skiko has a
     * display clock for the layer's display, the repaint is deferred to the next display refresh
     * tick, and multiple requests coalesce into at most one repaint per tick. Otherwise the request
     * falls back to a plain [repaint].
     *
     * Use this instead of [repaint] for invalidation-driven rendering (e.g. animations), so that a
     * continuously invalidating scene renders at most at the display refresh rate.
     *
     * Must be called on the AWT event dispatch thread.
     */
    fun needRender() {
        check(isEventDispatchThread()) { "Method should be called from AWT event dispatch thread" }
        if (isDisposed) return
        val repaintPacer = repaintPacer
        if (repaintPacer != null) {
            repaintPacer.requestRepaint()
        } else {
            repaint()
        }
    }

    // Whether the renderer has a frame that is up to date and that Swing was asked to paint, but didn't yet.
    private var isFrameRendered = false
    private var isRenderingAhead = false

    /** Renders the next frame, and has Swing paint only the areas where it differs from the previous one. */
    private fun renderAndRepaintChanges() {
        val renderer = renderer
        // The content may request a frame while it renders one.
        if (isDisposed || isRenderingAhead || renderer?.rendersAhead != true || !isShowing) {
            super.repaint()
            return
        }
        withRenderExceptionHandling {
            renderAhead(renderer, painted = null)
        }
    }

    /**
     * Has [renderer] render the next frame, and requests a repaint of its changes, except for those in the
     * [painted] area.
     */
    private fun renderAhead(renderer: SwingRenderer, painted: Rectangle?) {
        isFrameRendered = true
        val damage = try {
            isRenderingAhead = true
            renderer.renderFrame()
        } finally {
            isRenderingAhead = false
        }
        val scale = swingLayerProperties.scale
        val areas = damage?.map { area ->
            val x = floor(area.left / scale).toInt()
            val y = floor(area.top / scale).toInt()
            Rectangle(x, y, ceil(area.right / scale).toInt() - x, ceil(area.bottom / scale).toInt() - y)
        } ?: listOf(Rectangle(0, 0, width, height))
        areas.fastForEach { area ->
            if (painted?.contains(area) != true) {
                super.repaint(0, area.x, area.y, area.width, area.height)
            }
        }
    }

    /**
     * Requests a repaint because the content may have changed. With partial repaint
     * ([SkikoProperties.softwarePartialRepaint]) that is the same as [needRender], and only changes are painted.
     */
    override fun repaint() {
        // Also called by the constructor of the superclass, when nothing here is initialized.
        if (isInitialized && !isDisposed && isEventDispatchThread() && renderer?.rendersAhead == true) {
            needRender()
        } else {
            super.repaint()
        }
    }

    // Every repaint that is not limited to the changes of a rendered frame ends up here.
    override fun repaint(tm: Long, x: Int, y: Int, width: Int, height: Int) {
        isFrameRendered = false
        super.repaint(tm, x, y, width, height)
    }

    override fun paint(g: Graphics) = withRenderExceptionHandling {
        val renderer = renderer
        if (renderer?.rendersAhead == true && !isFrameRendered && !isRenderingAhead) {
            // Swing may paint only a part of the layer, while the content may have changed outside of it.
            renderAhead(renderer, painted = g.clipBounds ?: Rectangle(0, 0, width, height))
        }
        isFrameRendered = false
        renderer?.redraw(g as Graphics2D)
        waylandVisibility?.onPaint()
    }

    private inline fun withRenderExceptionHandling(block: () -> Unit) {
        try {
            block()
        } catch (e: RenderException) {
            if (!isDisposed) {
                Logger.warn(e) { "Exception in draw scope" }
                rendererManager.findNextWorkingRenderApi()
                repaint()
            }
        }
    }

    override fun getAccessibleContext(): AccessibleContext? {
        return accessibleContextProvider?.invoke(this) ?: super.getAccessibleContext()
    }
}
