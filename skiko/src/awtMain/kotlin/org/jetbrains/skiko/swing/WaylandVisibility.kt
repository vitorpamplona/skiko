package org.jetbrains.skiko.swing

import org.jetbrains.skiko.Logger
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.hostOs
import java.awt.Component
import java.awt.Toolkit
import java.awt.Window
import java.lang.reflect.Method
import javax.swing.SwingUtilities

/**
 * Knows whether the window of [component] can be seen, on a JetBrains Runtime that draws natively on Wayland.
 *
 * Wayland doesn't tell a client that its window is minimized, on another workspace or behind others. But a client can
 * ask the compositor along with a frame to tell it when to draw the next one (`wl_surface.frame`). It answers once per
 * refresh of the display, and not at all while the window can't be seen.
 *
 * That isn't used to time the frames: the toolkit already holds a frame back until the compositor wants it.
 *
 * The question goes out with the next commit of the window's surface, which the toolkit does when Swing has painted, so
 * it has to be asked while painting ([onPaint]). The toolkit delivers the answer on the event dispatch thread.
 *
 * Everything here must be called on the event dispatch thread.
 */
internal class WaylandVisibility private constructor(
    private val component: Component,
    private val surfaces: SurfaceAccess
) {
    /** The request that the compositor didn't answer yet, or 0. */
    private var request = 0L

    /** What [request] is about. A window that is hidden and shown again has another one. */
    private var requestSurface: Any? = null
    private var requestNanos = 0L

    /** Whether the compositor owes an answer for longer than it takes for a window that can be seen. */
    val isHidden: Boolean
        get() = request != 0L && System.nanoTime() - requestNanos > ANSWER_NANOS

    /** Asks about the frame that is being painted. */
    fun onPaint() {
        val window = component as? Window ?: SwingUtilities.getWindowAncestor(component) ?: return
        surfaces.withSurface(window) { surface, pointer ->
            if (request != 0L && surface === requestSurface) return@withSurface
            // The compositor doesn't answer for a surface that is gone.
            dispose()
            request = nativeRequest(pointer, this)
            requestSurface = surface
            requestNanos = System.nanoTime()
        }
    }

    fun dispose() {
        val request = request
        this.request = 0
        requestSurface = null
        if (request != 0L) nativeCancel(request)
    }

    /** The compositor answered, and [request] is gone. */
    @Suppress("unused") // called from native code
    private fun onFrame() {
        request = 0
        requestSurface = null
    }

    /** Reaches the `wl_surface` of a window through the classes of the toolkit. */
    private class SurfaceAccess(toolkit: Class<*>) {
        private val awtLock: Method = toolkit.getMethod("awtLock")
        private val awtUnlock: Method = toolkit.getMethod("awtUnlock")
        private val componentAccessor: Any
        private val getPeer: Method
        private val peerClass = Class.forName("sun.awt.wl.WLComponentPeer")
        private val getSurface: Method = peerClass.getMethod("getSurface")
        private val getPointer: Method = Class.forName("sun.awt.wl.WLSurface").getMethod("getWlSurfacePtr")

        init {
            componentAccessor = Class.forName("sun.awt.AWTAccessor").getMethod("getComponentAccessor").invoke(null)
            getPeer = Class.forName("sun.awt.AWTAccessor\$ComponentAccessor").getMethod("getPeer", Component::class.java)
        }

        /** Runs [block] with the surface and its `wl_surface`, which can't go away meanwhile, if [window] has one. */
        fun withSurface(window: Window, block: (surface: Any, pointer: Long) -> Unit) {
            awtLock.invoke(null)
            try {
                val peer = getPeer.invoke(componentAccessor, window)?.takeIf(peerClass::isInstance) ?: return
                val surface = getSurface.invoke(peer) ?: return
                val pointer = getPointer.invoke(surface) as Long
                if (pointer != 0L) block(surface, pointer)
            } finally {
                awtUnlock.invoke(null)
            }
        }
    }

    companion object {
        private const val ANSWER_NANOS = 100_000_000L

        /**
         * Null if the toolkit isn't the one for Wayland or doesn't let us at the surfaces of its windows. That needs
         * `--add-exports` of `java.desktop/sun.awt` and `java.desktop/sun.awt.wl`.
         */
        fun create(component: Component): WaylandVisibility? {
            if (hostOs != OS.Linux) return null
            val toolkit = Toolkit.getDefaultToolkit().javaClass
            if (toolkit.name != "sun.awt.wl.WLToolkit") return null
            return try {
                if (!nativeAvailable()) return null
                WaylandVisibility(component, SurfaceAccess(Class.forName("sun.awt.SunToolkit")))
            } catch (e: ReflectiveOperationException) {
                Logger.warn(e) { "Can't tell whether the window is visible" }
                null
            } catch (e: RuntimeException) { // InaccessibleObjectException
                Logger.warn(e) { "Can't tell whether the window is visible" }
                null
            }
        }

        @JvmStatic
        private external fun nativeAvailable(): Boolean

        /** Asks for the frame callback of [surface]. [visibility] gets the answer, unless [nativeCancel] is called first. */
        @JvmStatic
        private external fun nativeRequest(surface: Long, visibility: WaylandVisibility): Long

        @JvmStatic
        private external fun nativeCancel(request: Long)
    }
}
