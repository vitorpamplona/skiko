# Changes to Skiko

This is JetBrains' Skiko (https://github.com/JetBrains/skiko, Apache License 2.0), changed by the Amethyst
project. It is not a JetBrains release. Based on `v0.156.1`, with:

- `RenderNode`: the bounds of a transformed node, and of one in it, are right.
- Linux: 60 Hz where a display reports no refresh rate.
- Software rendering repaints only what changed between two frames, with
  `-Dskiko.rendering.software.partialRepaint=true` (off by default).
- Linux: a `SkiaSwingLayer` that renders with OpenGL keeps its context between frames, and with the same
  property repaints only what changed. On Wayland it gets the context from EGL and needs no X server. It leaves
  software OpenGL (llvmpipe) to the software renderer, as windows already did.
- `SkiaSwingLayer`: with the same property, opaque areas reach the window as a plain copy instead of being blended.
- Wayland: with the same property, a `SkiaSwingLayer` draws hardly any frames while the compositor says that its
  window can't be seen. Needs `--add-exports` of `java.desktop/sun.awt` and `java.desktop/sun.awt.wl`.
- Linux: offscreen OpenGL works on Mesa. Already in JetBrains' `master`
  (https://github.com/JetBrains/skiko/pull/1346).
- Linux: the refresh rate of X11 displays is found without the development package of libXrandr. Already in
  JetBrains' `master` (https://github.com/JetBrains/skiko/pull/1393).

## Tried and left out

- **Moving the painted pixels when a list scrolls**, and repainting only what that uncovers, in software rendering.
  In Amethyst's feed the UI thread's median work per scroll frame went down 9 to 15% at a scale of 1 (6.3 to 5.6 ms
  and 5.8 to 5.1 ms on X11, 6.8 to 5.8 ms and 6.1 to 5.5 ms on Wayland; 10 starts without it, 5 with), and about 30%
  at a scale of 2 (12.0 to 8.1 ms and 11.1 to 7.8 ms on X11). The slowest tenth of the frames gained 3 to 10%. Too
  little for 900 more lines, most of them native, that can show wrong pixels.
