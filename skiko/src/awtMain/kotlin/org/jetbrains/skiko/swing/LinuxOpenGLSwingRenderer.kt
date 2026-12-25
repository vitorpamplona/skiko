package org.jetbrains.skiko.swing

import org.jetbrains.skia.*
import org.jetbrains.skiko.*
import java.awt.Graphics2D

internal class LinuxOpenGLSwingRenderer(
    swingLayerProperties: SwingLayerProperties,
    private val renderDelegate: SkikoRenderDelegate,
    analytics: SkiaLayerAnalytics
) : SwingRendererBase(swingLayerProperties, analytics, GraphicsApi.OPENGL) {
    init {
        onDeviceChosen("OpenGL OffScreen") // TODO: properly choose device
    }

    private val painter: SwingPainter = SoftwareSwingPainter(swingLayerProperties)

    private val offScreenContextPtr: Long = makeOffScreenContext().also {
        if (it == 0L) {
            throw RenderException("Cannot create OpenGL context")
        }
    }


    private var offScreenBufferPtr: Long = 0L

    private val storage = Bitmap()

    private var bytesToDraw = ByteArray(0)

    init {
        onContextInit(null)
    }

    override fun dispose() {
        bytesToDraw = ByteArray(0)
        storage.close()
        if (offScreenBufferPtr != 0L) {
            startRendering(offScreenContextPtr, offScreenBufferPtr)
            disposeSurface()
            directContext?.close()
            directContext = null
            finishRendering(offScreenContextPtr)
        }
        disposeOffScreenBuffer(offScreenBufferPtr)
        disposeOffScreenContext(offScreenContextPtr)
        painter.dispose()
        super.dispose()
    }

    override fun onRender(g: Graphics2D, width: Int, height: Int, nanoTime: Long) {
        offScreenBufferPtr = makeOffScreenBuffer(offScreenContextPtr, offScreenBufferPtr, width, height)
        if (offScreenBufferPtr == 0L) {
            throw RenderException("Cannot create offScreen OpenGL buffer")
        }
        startRendering(offScreenContextPtr, offScreenBufferPtr)
        try {
            val surface = surfaceOf(width, height)
            val canvas = surface.canvas
            canvas.clear(Color.TRANSPARENT)
            renderDelegate.onRender(canvas, width, height, nanoTime)
            flush(surface, g)
        } finally {
            finishRendering(offScreenContextPtr)
        }
    }

    // Kept from frame to frame. The context has the compiled shaders, the glyphs and the uploaded images:
    // a new one for each frame would make all of them again.
    private var directContext: DirectContext? = null
    private var texturePtr: Long = 0L
    private var renderTarget: BackendRenderTarget? = null
    private var surface: Surface? = null

    /** The surface of this size. Call it only between [startRendering] and [finishRendering]. */
    private fun surfaceOf(width: Int, height: Int): Surface {
        surface?.let { if (it.width == width && it.height == height) return it }
        disposeSurface()
        val context = directContext ?: DirectContext.makeGL().configureContext().also { directContext = it }
        texturePtr = createAndBindTexture(width, height)
        if (texturePtr == 0L) {
            throw RenderException("Cannot create offScreen OpenGL texture")
        }
        // Skia doesn't know that the texture and the framebuffer were bound.
        context.resetGLAll()
        val target = BackendRenderTarget.makeGL(
            width,
            height,
            0,
            8,
            getFboId(texturePtr),
            FramebufferFormat.GR_GL_RGBA8
        ).also { renderTarget = it }
        return Surface.makeFromBackendRenderTarget(
            context,
            target,
            SurfaceOrigin.TOP_LEFT,
            SurfaceColorFormat.BGRA_8888,
            ColorSpace.sRGB,
            SurfaceProps(pixelGeometry = PixelGeometry.UNKNOWN)
        )?.also { surface = it } ?: throw RenderException("Cannot create surface")
    }

    private fun disposeSurface() {
        surface?.close()
        surface = null
        renderTarget?.close()
        renderTarget = null
        if (texturePtr != 0L) {
            unbindAndDisposeTexture(texturePtr)
            texturePtr = 0L
        }
    }

    private fun flush(surface: Surface, g: Graphics2D) {
        surface.flushAndSubmit(syncCpu = true)
        painter.paint(g, surface, 0)
    }

    /**
     * Creates new OpenGL context and opens X11 connection.
     * This context can be used together with buffer ([makeOffScreenBuffer]) for offscreen rendering.
     *
     * Should be manually disposed using [disposeOffScreenContext] when no longer needed.
     */
    private external fun makeOffScreenContext(): Long
    private external fun disposeOffScreenContext(contextPtr: Long): Long

    /**
     * Provides offscreen pixels GPU buffer.
     * If size of [oldBufferPtr] same as [width] and [height], it will be reused
     * or created new one otherwise ([oldBufferPtr] will be disposed in this case automatically).
     *
     * Should be manually disposed using [disposeOffScreenBuffer] when no longer needed.
     *
     * @see [makeOffScreenContext]
     */
    private external fun makeOffScreenBuffer(contextPtr: Long, oldBufferPtr: Long, width: Int, height: Int): Long
    private external fun disposeOffScreenBuffer(bufferPtr: Long)

    /**
     * Sets current OpenGL context to [contextPtr] and [bufferPtr],
     * so OpenGL will render into offscreen texture not on screen.
     *
     * Make sure to call [finishRendering] to reset context and wait for all Open GL commands to apply.
     */
    private external fun startRendering(contextPtr: Long, bufferPtr: Long)
    private external fun finishRendering(contextPtr: Long)

    private external fun createAndBindTexture(width: Int, height: Int): Long
    private external fun getFboId(texturePtr: Long): Int
    private external fun unbindAndDisposeTexture(texturePtr: Long)
}
