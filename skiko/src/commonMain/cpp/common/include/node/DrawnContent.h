#pragma once
#include <optional>
#include <vector>
#include <SkData.h>
#include <SkDrawable.h>
#include <SkMatrix.h>
#include <SkRect.h>
#include <SkRefCnt.h>

namespace skiko {
namespace node {

class RenderNode;

/**
 * What a recording draws, split into the render nodes it draws and everything else.
 */
struct DrawnContent {
    struct Child {
        // Kept alive by the recording this content was read from.
        RenderNode *node;
        // Both in the coordinate space of the recording.
        SkMatrix matrix;
        SkRect clip;
        // Set when the node is drawn into a layer with an image filter: a change to the node may
        // then show anywhere in this area, rather than only where the node itself draws.
        std::optional<SkRect> filterArea;
        // Whether the node is drawn into a layer of the recording, and into a clip that isn't a rectangle along
        // the axes. The bounds in [clip] don't say when either of them changes.
        bool isInLayer = false;
        bool isInShapedClip = false;
    };

    // The area covered by the drawing that belongs to the recording itself.
    SkRect bounds = SkRect::MakeEmpty();
    std::vector<Child> children;
    // Whether the recording draws a drawable that may draw differently without being recorded again.
    bool hasLiveDrawables = false;
    // Whether the recording reads the pixels below it, so that a change there spreads.
    bool readsBackdrop = false;

    /**
     * @param cullRect the area the recording draws in. Has to be finite and of a size that fits an
     * int32 for a fingerprint, as Skia would otherwise serialize an empty picture.
     * @param fingerprint if not null, receives data that is equal for two recordings with the same
     * drawing of their own and with their nodes drawn in the same places of the same drawing order.
     */
    static DrawnContent Read(SkDrawable *recording, const SkRect& cullRect, sk_sp<SkData> *fingerprint = nullptr);
};

} // namespace node
} // namespace skiko
