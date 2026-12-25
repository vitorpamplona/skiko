#pragma once
#include <cstdint>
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
struct DrawnContent;

/**
 * Finds the area in which a frame differs from the frame before it, by comparing the render nodes
 * the two draw.
 *
 * The result may be larger than the real difference, never smaller. A change that cannot be told
 * from the nodes, such as other drawing in the frame's own recording, damages the whole frame.
 */
class DamageTracker {
public:
    static constexpr size_t kMaxRects = 4;

    /**
     * @return the areas to repaint, in pixels and inside of the frame, or nullopt for all of it.
     */
    std::optional<std::vector<SkIRect>> update(SkDrawable *frame, const SkISize& size);

    /** Makes the next frame count as different everywhere. */
    void reset() { this->previous.reset(); }

private:
    // One drawing of a node in a frame. All areas and transforms are relative to the frame.
    struct Drawn {
        uint64_t nodeId = 0;
        uint64_t appearanceVersion = 0;
        uint64_t recordingVersion = 0;
        uint64_t lightVersion = 0;
        SkMatrix matrix;
        SkRect clip = SkRect::MakeEmpty();
        SkRect content = SkRect::MakeEmpty();
        SkRect shadow = SkRect::MakeEmpty();
        // Where anything below this node may show, when an image filter moves it around.
        std::optional<SkRect> filterArea;
        // Whether the layer the node draws into may change pixels its content doesn't cover.
        bool fillsClip = false;
        bool hasLiveDrawables = false;
        // What the recording drawing the node puts around it, see DrawnContent::Child.
        bool isInLayer = false;
        bool isInShapedClip = false;
        std::vector<Drawn> children;
    };

    struct Frame {
        SkISize size;
        sk_sp<SkData> fingerprint;
        bool readsBackdrop = false;
        std::vector<Drawn> children;
    };

    static void readChildren(const DrawnContent& content, const SkMatrix& matrix, const SkRect& clip,
                             Frame& frame, std::vector<Drawn>& result);

    // recordedAgain: whether what draws the nodes was recorded again since the previous frame.
    void compare(const Drawn& before, const Drawn& after, bool recordedAgain);
    void compareChildren(const std::vector<Drawn>& before, const std::vector<Drawn>& after, bool recordedAgain);
    void addAll(const Drawn& drawn);
    void addSurrounded(const Drawn& drawn);
    void add(const SkRect& rect);
    std::optional<std::vector<SkIRect>> mergedDamage(const SkISize& size) const;

    std::optional<Frame> previous;
    std::vector<SkRect> damage;
};

} // namespace node
} // namespace skiko
