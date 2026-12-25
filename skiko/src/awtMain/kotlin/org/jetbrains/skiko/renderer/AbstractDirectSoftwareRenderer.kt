package org.jetbrains.skiko.renderer

import org.jetbrains.skia.*
import org.jetbrains.skia.impl.getPtr
import kotlinx.coroutines.*
import org.jetbrains.skiko.*
import org.jetbrains.skiko.internal.fastForEach
import org.jetbrains.skiko.layerFrameLimiter
import java.lang.ref.Reference

internal abstract class AbstractDirectSoftwareRenderer(
    layer: SkiaLayer,
    analytics: SkiaLayerAnalytics,
    private val properties: SkiaLayerProperties,
    final override val repaintsPartially: Boolean = false
) : AwtRenderer(layer, analytics, GraphicsApi.SOFTWARE_FAST) {

    private var isContextInitialized = false
    private var surface: Surface? = null
    private var canvas: Canvas? = null
    private var currentWidth = 0
    private var currentHeight = 0

    // Whether the surface has the previous frame in it.
    private var hasPreviousFrame = false

    override val renderInfo: String
        get() = renderInfoHeader(layer.renderApi)

    private val frameJob = Job()
    private val frameLimiter = layerFrameLimiter(CoroutineScope(frameJob), layer.backedLayer)

    override suspend fun runFrame(frame: suspend () -> Unit) {
        // A frame that repaints little takes so little time that nothing else would hold an animation back.
        val isLimited = properties.isVsyncFramelimitFallbackEnabled || repaintsPartially
        if (properties.isVsyncEnabled && isLimited) {
            frameLimiter.awaitNextFrame()
        }
        frame()
    }

    protected var device = 0L

    override suspend fun LayerDrawScope.renderFrame(immediate: Boolean) = draw()

    protected open fun LayerDrawScope.draw() = performDraw()

    open fun resize(width: Int, height: Int) = resize(device, width, height)
    open fun finishFrame(surface: Long) = finishFrame(device, surface)

    /** Presents only [area] of the surface. Called when [repaintsPartially], never otherwise. */
    protected open fun finishFrame(surface: Long, area: IRect): Unit = error("$this does not repaint partially")

    override fun releaseResources() {
        frameJob.cancel()
        disposeSurface()
        disposeDevice(device)
    }

    protected fun LayerDrawScope.performDraw() {
        if (!isDisposed) {
            drawFrame()
        }
    }

    private fun LayerDrawScope.drawFrame() {
        ensureContext()
        initCanvas()
        // Taken even if all has to be painted: what is painted now is no longer damaged.
        val damage = if (repaintsPartially) layer.takeDamage() else null
        if (damage == null || !hasPreviousFrame) {
            canvas?.runRestoringState {
                clear(Color.TRANSPARENT)
                layer.draw(this)
            }
            flushFrame { finishFrame(it) }
            hasPreviousFrame = canvas != null
        } else {
            damage.fastForEach { area ->
                canvas?.runRestoringState {
                    clipRect(area.toRect())
                    clear(Color.TRANSPARENT)
                    layer.draw(this)
                }
            }
            damage.fastForEach { area -> flushFrame { finishFrame(it, area) } }
        }
    }

    private fun ensureContext() {
        if (!isContextInitialized) {
            isContextInitialized = true
            logRendererInfo { renderInfo }
        }
    }

    private fun LayerDrawScope.initCanvas() {
        val w = scaledLayerWidth
        val h = scaledLayerHeight
        if (isSizeChanged(w, h) || surface == null) {
            disposeSurface()
            if (w > 0 && h > 0) {
                resize(w, h)
                val surfacePtr = acquireSurface(device)
                if (surfacePtr == 0L) {
                    throw RenderException("Failed to create Surface")
                }
                surface = Surface(surfacePtr)
                canvas = surface!!.canvas
            }
        }
    }

    private fun isSizeChanged(width: Int, height: Int): Boolean {
        if (width != currentWidth || height != currentHeight) {
            currentWidth = width
            currentHeight = height
            return true
        }
        return false
    }

    private inline fun flushFrame(finish: (surfacePtr: Long) -> Unit) {
        val surface = surface ?: return
        try {
            finish(getPtr(surface))
        } finally {
            Reference.reachabilityFence(surface)
        }
    }

    private fun disposeSurface() {
        surface?.close()
        surface = null
        canvas = null
        hasPreviousFrame = false
    }

    private external fun resize(devicePtr: Long, width: Int, height: Int)
    private external fun acquireSurface(devicePtr: Long): Long
    private external fun finishFrame(devicePtr: Long, surfacePtr: Long)
    private external fun disposeDevice(devicePtr: Long)
}