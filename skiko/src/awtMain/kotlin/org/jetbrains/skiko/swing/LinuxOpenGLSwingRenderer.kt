package org.jetbrains.skiko.swing

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.GLAssembledInterface
import org.jetbrains.skia.IRect
import org.jetbrains.skia.PixelGeometry
import org.jetbrains.skia.Surface
import org.jetbrains.skia.SurfaceOrigin
import org.jetbrains.skia.SurfaceProps
import org.jetbrains.skia.impl.use
import org.jetbrains.skia.makeGLWithInterface
import org.jetbrains.skiko.GraphicsApi
import org.jetbrains.skiko.RenderException
import org.jetbrains.skiko.SkiaLayerAnalytics
import org.jetbrains.skiko.SkikoProperties
import org.jetbrains.skiko.SkikoRenderDelegate
import org.jetbrains.skiko.hostOs
import org.jetbrains.skiko.internal.fastForEach
import org.jetbrains.skiko.isVideoCardSupported
import java.awt.Toolkit

/**
 * Renders content with OpenGL into a texture, and copies what changed to where Swing gets it from.
 *
 * The context stays from frame to frame, since it has the compiled shaders, the glyphs and the uploaded images.
 *
 * Where AWT talks to a Wayland compositor the context comes from EGL, which asks the compositor for its GPU and
 * needs no X server. Elsewhere it comes from GLX.
 */
internal class LinuxOpenGLSwingRenderer(
    swingLayerProperties: SwingLayerProperties,
    renderDelegate: SkikoRenderDelegate,
    analytics: SkiaLayerAnalytics
) : PartialSwingRenderer(swingLayerProperties, renderDelegate, analytics, GraphicsApi.OPENGL) {
    private val contextPtr = makeContext(isWayland = Toolkit.getDefaultToolkit().javaClass.name == "sun.awt.wl.WLToolkit")
    private var directContext: DirectContext? = null
    private var surface: Surface? = null
    private var adapterName: String? = null

    override val rendersAhead = SkikoProperties.softwarePartialRepaint

    init {
        try {
            if (contextPtr == 0L) throw RenderException("Cannot create an offscreen OpenGL context")
            inRenderScope {
                val name = getAdapterName(contextPtr)
                if (name == null || !isVideoCardSupported(GraphicsApi.OPENGL, hostOs, name)) {
                    throw RenderException("OpenGL is not supported on $name")
                }
                adapterName = name
                onDeviceChosen(name)
                directContext = GLAssembledInterface
                    .createFromNativePointers(contextPtr, getProcAddressFunction())
                    .use { DirectContext.makeGLWithInterface(it) }
                onContextInit(directContext)
            }
        } catch (e: RenderException) {
            dispose()
            throw e
        }
    }

    override fun rendererInfo() = super.rendererInfo() + "Video card: $adapterName\n"

    override fun dispose() {
        if (contextPtr != 0L) {
            // Without a current context, OpenGL must not be called: its objects go with the context.
            val isCurrent = makeCurrent(contextPtr)
            if (!isCurrent) directContext?.abandon()
            surface?.close()
            directContext?.close()
            if (isCurrent) clearCurrent(contextPtr)
            disposeContext(contextPtr)
        }
        super.dispose()
    }

    override fun inRenderScope(block: () -> Unit) {
        if (!makeCurrent(contextPtr)) throw RenderException("Cannot use the OpenGL context")
        try {
            block()
        } finally {
            clearCurrent(contextPtr)
        }
    }

    override fun createCanvas(): Canvas {
        surface?.close()
        surface = null
        return Surface.makeRenderTarget(
            directContext!!,
            budgeted = false,
            pixels.imageInfo,
            sampleCount = 0,
            SurfaceOrigin.TOP_LEFT,
            SurfaceProps(pixelGeometry = PixelGeometry.UNKNOWN)
        ).also { surface = it }.canvas
    }

    override fun readPixels(areas: List<IRect>) {
        val surface = surface!!
        areas.fastForEach { area ->
            Bitmap().use {
                // The part of the bitmap shares its memory.
                if (!pixels.extractSubset(it, area) || !surface.readPixels(it, area.left, area.top)) {
                    throw RenderException("Cannot read the rendered pixels")
                }
            }
        }
    }

    /**
     * Creates an OpenGL context that needs no window, with EGL if [isWayland] and with GLX otherwise.
     * Returns 0 if that is not possible. Has to be disposed with [disposeContext].
     */
    private external fun makeContext(isWayland: Boolean): Long
    private external fun disposeContext(contextPtr: Long)
    private external fun makeCurrent(contextPtr: Long): Boolean
    private external fun clearCurrent(contextPtr: Long)

    /** The name of the GPU. The context has to be current. */
    private external fun getAdapterName(contextPtr: Long): String?

    /** The function that finds OpenGL functions, given a context and a name. */
    private external fun getProcAddressFunction(): Long
}
