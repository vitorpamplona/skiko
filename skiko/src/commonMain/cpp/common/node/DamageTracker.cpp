#include <algorithm>
#include <unordered_map>
#include "node/DamageTracker.h"
#include "node/DrawnContent.h"
#include "node/RenderNode.h"

namespace skiko {
namespace node {

// Covers antialiased edges, and the rounding of bounds that went through a transform.
static const float DAMAGE_OUTSET = 2.0f;
// Two areas are repainted as one when that adds no more than this part of their own pixels.
static const float MERGE_TOLERANCE = 1.2f;
// Above this part of the frame, repainting all of it costs about the same.
static const float FULL_DAMAGE_THRESHOLD = 0.8f;

static SkRect intersection(const SkRect& a, const SkRect& b) {
    SkRect result;
    return result.intersect(a, b) ? result : SkRect::MakeEmpty();
}

// The area of the frame covered by a rect of a node, inside of a clip. Whatever cannot be mapped is
// taken to cover the clip.
static SkRect mapInto(const SkMatrix& matrix, const SkRect& rect, const SkRect& clip) {
    if (rect.isEmpty()) {
        return SkRect::MakeEmpty();
    }
    SkRect mapped = matrix.mapRect(rect);
    return mapped.isFinite() ? intersection(mapped, clip) : clip;
}

void DamageTracker::readChildren(const DrawnContent& content, const SkMatrix& matrix, const SkRect& clip,
                                 Frame& frame, std::vector<Drawn>& result) {
    result.reserve(content.children.size());
    for (const DrawnContent::Child& child : content.children) {
        RenderNode *node = child.node;
        const DrawnContent& nodeContent = node->getDrawnContent();

        Drawn& drawn = result.emplace_back();
        drawn.nodeId = node->getUniqueId();
        drawn.appearanceVersion = node->getAppearanceVersion();
        drawn.recordingVersion = node->getRecordingVersion();
        drawn.matrix = SkMatrix::Concat(matrix, child.matrix);
        drawn.matrix.preTranslate(node->getBounds().left(), node->getBounds().top());
        drawn.matrix.preConcat(node->getMatrix());
        drawn.clip = mapInto(matrix, child.clip, clip);
        drawn.hasLiveDrawables = nodeContent.hasLiveDrawables;
        drawn.isInLayer = child.isInLayer;
        drawn.isInShapedClip = child.isInShapedClip;

        SkRect innerClip = drawn.clip;
        if (std::optional<SkRect> nodeClip = node->getClipBounds()) {
            innerClip = mapInto(drawn.matrix, *nodeClip, drawn.clip);
        }
        drawn.content = mapInto(drawn.matrix, nodeContent.bounds, innerClip);

        if (node->getShadowElevation() > 0.0f) {
            drawn.lightVersion = node->getLightVersion();
            std::optional<SkRect> shadow = node->computeShadowBounds(drawn.matrix);
            drawn.shadow = shadow ? mapInto(drawn.matrix, *shadow, drawn.clip) : drawn.clip;
        }

        if (child.filterArea) {
            drawn.filterArea = mapInto(matrix, *child.filterArea, clip);
        }
        if (const std::optional<SkPaint>& layerPaint = node->getLayerPaint()) {
            if (layerPaint->getImageFilter() && !drawn.filterArea) {
                drawn.filterArea = drawn.clip;
            }
            drawn.fillsClip = layerPaint->getColorFilter() || !layerPaint->isSrcOver();
        }
        frame.readsBackdrop |= nodeContent.readsBackdrop;

        readChildren(nodeContent, drawn.matrix, innerClip, frame, drawn.children);
    }
}

void DamageTracker::add(const SkRect& rect) {
    if (!rect.isEmpty()) {
        this->damage.push_back(rect);
    }
}

void DamageTracker::addAll(const Drawn& drawn) {
    if (drawn.filterArea) {
        this->add(*drawn.filterArea);
        return;
    }
    if (drawn.fillsClip) {
        this->add(drawn.clip);
        return;
    }
    this->add(drawn.content);
    this->add(drawn.shadow);
    for (const Drawn& child : drawn.children) {
        this->addAll(child);
    }
}

// Everything that another layer or clip around a node may change.
void DamageTracker::addSurrounded(const Drawn& drawn) {
    // A layer may change pixels that nothing was drawn to.
    if (drawn.isInLayer) {
        this->add(drawn.clip);
    }
    this->addAll(drawn);
}

void DamageTracker::compare(const Drawn& before, const Drawn& after, bool recordedAgain) {
    if (recordedAgain && (before.isInLayer || before.isInShapedClip || after.isInLayer || after.isInShapedClip)) {
        this->addSurrounded(before);
        this->addSurrounded(after);
        return;
    }
    if (before.appearanceVersion != after.appearanceVersion || before.lightVersion != after.lightVersion ||
        before.matrix != after.matrix || before.clip != after.clip || before.filterArea != after.filterArea) {
        this->addAll(before);
        this->addAll(after);
        return;
    }

    size_t damageBefore = this->damage.size();
    if (before.recordingVersion != after.recordingVersion || after.hasLiveDrawables) {
        this->add(before.content);
        this->add(after.content);
    }
    this->compareChildren(before.children, after.children, before.recordingVersion != after.recordingVersion);

    if (after.filterArea && this->damage.size() != damageBefore) {
        this->damage.resize(damageBefore);
        this->add(*after.filterArea);
    }
}

void DamageTracker::compareChildren(const std::vector<Drawn>& before, const std::vector<Drawn>& after, bool recordedAgain) {
    // The nodes that both draw at the start need no lookup, which is all of them in most frames.
    size_t start = 0;
    while (start < before.size() && start < after.size() && before[start].nodeId == after[start].nodeId) {
        this->compare(before[start], after[start], recordedAgain);
        start++;
    }
    if (start == before.size() && start == after.size()) {
        return;
    }

    // A node may be drawn more than once, so each of its drawings is matched with the next one left.
    std::unordered_multimap<uint64_t, size_t> remaining;
    for (size_t i = before.size(); i > start; i--) {
        remaining.emplace(before[i - 1].nodeId, i - 1);
    }
    size_t lastMatch = 0;
    for (size_t i = start; i < after.size(); i++) {
        auto [first, last] = remaining.equal_range(after[i].nodeId);
        if (first == last) {
            this->addAll(after[i]);
            continue;
        }
        auto match = std::min_element(first, last, [](const auto& a, const auto& b) {
            return a.second < b.second;
        });
        size_t index = match->second;
        remaining.erase(match);
        if (index < lastMatch) {
            // Now drawn above something it was below.
            this->addAll(before[index]);
            this->addAll(after[i]);
        } else {
            lastMatch = index;
            this->compare(before[index], after[i], recordedAgain);
        }
    }
    for (const auto& [id, index] : remaining) {
        this->addAll(before[index]);
    }
}

std::optional<std::vector<SkIRect>> DamageTracker::update(SkDrawable *drawable, const SkISize& size) {
    Frame frame;
    frame.size = size;
    DrawnContent content = DrawnContent::Read(drawable, SkRect::Make(size), &frame.fingerprint);
    frame.readsBackdrop = content.readsBackdrop;
    readChildren(content, SkMatrix::I(), SkRect::Make(size), frame, frame.children);

    // The nodes' areas say nothing about the rest of what the frame draws.
    bool comparable = this->previous && this->previous->size == size && !content.hasLiveDrawables &&
        this->previous->fingerprint->equals(frame.fingerprint.get());

    std::optional<std::vector<SkIRect>> result;
    if (comparable) {
        this->damage.clear();
        // The fingerprint has the layers and clips around the nodes of the frame itself.
        this->compareChildren(this->previous->children, frame.children, false);
        if (this->damage.empty()) {
            result.emplace();
        } else if (!frame.readsBackdrop) {
            result = this->mergedDamage(size);
        }
    }
    this->previous = std::move(frame);
    return result;
}

static float area(const SkIRect& rect) {
    return static_cast<float>(rect.width()) * static_cast<float>(rect.height());
}

static SkIRect unionOf(const SkIRect& a, const SkIRect& b) {
    SkIRect result = a;
    result.join(b);
    return result;
}

std::optional<std::vector<SkIRect>> DamageTracker::mergedDamage(const SkISize& size) const {
    std::vector<SkIRect> rects;
    for (const SkRect& rect : this->damage) {
        SkIRect merged = rect.makeOutset(DAMAGE_OUTSET, DAMAGE_OUTSET).roundOut();
        if (!merged.intersect(SkIRect::MakeSize(size))) {
            continue;
        }
        for (size_t i = 0; i < rects.size();) {
            SkIRect joined = unionOf(rects[i], merged);
            if (area(joined) <= (area(rects[i]) + area(merged)) * MERGE_TOLERANCE) {
                merged = joined;
                rects.erase(rects.begin() + i);
                // It has grown, so it may now be close to one it was apart from.
                i = 0;
            } else {
                i++;
            }
        }
        rects.push_back(merged);

        if (rects.size() > kMaxRects) {
            size_t first = 0, second = 1;
            float smallest = SK_FloatInfinity;
            for (size_t a = 0; a < rects.size(); a++) {
                for (size_t b = a + 1; b < rects.size(); b++) {
                    float added = area(unionOf(rects[a], rects[b])) - area(rects[a]) - area(rects[b]);
                    if (added < smallest) {
                        smallest = added;
                        first = a;
                        second = b;
                    }
                }
            }
            rects[first].join(rects[second]);
            rects.erase(rects.begin() + second);
        }
    }

    float total = 0.0f;
    for (const SkIRect& rect : rects) {
        total += area(rect);
    }
    if (total > static_cast<float>(size.width()) * static_cast<float>(size.height()) * FULL_DAMAGE_THRESHOLD) {
        return std::nullopt;
    }
    return rects;
}

} // namespace node
} // namespace skiko
