package org.jetbrains.skiko

internal const val MinMainstreamMonitorRefreshRate = 60.0

internal fun HardwareLayer.getDisplayRefreshRate(): Double {
    // We use different method for Linux, because it.displayMode.refreshRate returns always a wrong value: 50 (probably because of the using the old xrandr API)
    return if (hostOs == OS.Linux) {
        lockLinuxDrawingSurface {
            getLinuxDisplayRefreshRate(it.display, it.window)
        }.let {
            // Virtual displays, like those of Xvfb, may have no timings to compute it from.
            if (it.isFinite() && it >= 1.0) it else MinMainstreamMonitorRefreshRate
        }
    } else {
        graphicsConfiguration
            .device
            .displayMode
            .refreshRate
            .toDouble()
            .coerceAtLeast(MinMainstreamMonitorRefreshRate)
    }
}

private external fun getLinuxDisplayRefreshRate(display: Long, window: Long): Double