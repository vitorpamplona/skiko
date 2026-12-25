# Changes to Skiko

This is JetBrains' Skiko (https://github.com/JetBrains/skiko, Apache License 2.0), changed by the Amethyst
project. It is not a JetBrains release. Based on `v0.156.1`, with:

- `RenderNode`: the bounds of a transformed node, and of one in it, are right.
- Linux: 60 Hz where a display reports no refresh rate.
- Software rendering repaints only what changed between two frames, with
  `-Dskiko.rendering.software.partialRepaint=true` (off by default).
- Linux: offscreen OpenGL works on Mesa. Already in JetBrains' `master`
  (https://github.com/JetBrains/skiko/pull/1346).
