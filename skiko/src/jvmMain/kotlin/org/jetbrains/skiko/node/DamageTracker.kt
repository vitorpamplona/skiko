package org.jetbrains.skiko.node

import org.jetbrains.skia.IRect
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.impl.Library.Companion.staticLoad
import org.jetbrains.skia.impl.Managed
import org.jetbrains.skia.impl.Stats
import org.jetbrains.skia.impl.getPtr
import org.jetbrains.skia.impl.reachabilityBarrier
import org.jetbrains.skiko.InternalSkikoApi

/**
 * Finds the area in which a frame differs from the frame before it, for renderers that keep their
 * pixels from one frame to the next and so only have to repaint that area.
 *
 * The frames are compared by the [RenderNode]s they draw: which ones, where, and whether they changed.
 * The result may be larger than the real difference, never smaller.
 */
@InternalSkikoApi
class DamageTracker : Managed(DamageTracker_nMake(), FINALIZER) {
    private companion object {
        init {
            staticLoad()
        }

        val FINALIZER = DamageTracker_nGetFinalizer()
        const val MAX_RECTS = 4
    }

    private val result = IntArray(1 + MAX_RECTS * 4)

    /**
     * A finished frame.
     *
     * @property damage the areas, in pixels, in which the frame differs from the frame before it.
     * `null` means all of it. Empty means that nothing changed.
     */
    class Frame(val picture: Picture, val damage: List<IRect>?)

    /**
     * Ends a frame's recording like [PictureRecorder.finishRecordingAsPicture] does, and compares it
     * with the frame that was finished before.
     */
    fun finishRecording(recorder: PictureRecorder, width: Int, height: Int): Frame {
        try {
            Stats.onNativeCall()
            val picture = Picture(DamageTracker_nFinishRecording(_ptr, getPtr(recorder), width, height, result))
            val count = result[0]
            val damage = if (count < 0) null else List(count) {
                val at = 1 + it * 4
                IRect.makeLTRB(result[at], result[at + 1], result[at + 2], result[at + 3])
            }
            return Frame(picture, damage)
        } finally {
            reachabilityBarrier(this)
            reachabilityBarrier(recorder)
        }
    }

    /** Makes the next frame count as different everywhere. */
    fun reset() {
        try {
            Stats.onNativeCall()
            DamageTracker_nReset(_ptr)
        } finally {
            reachabilityBarrier(this)
        }
    }
}

private external fun DamageTracker_nMake(): Long
private external fun DamageTracker_nGetFinalizer(): Long
private external fun DamageTracker_nReset(ptr: Long)
private external fun DamageTracker_nFinishRecording(
    ptr: Long,
    recorderPtr: Long,
    width: Int,
    height: Int,
    damage: IntArray
): Long
