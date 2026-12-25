#include <SkBBHFactory.h>
#include <SkImage.h>
#include <SkNWayCanvas.h>
#include <SkPath.h>
#include <SkPicture.h>
#include <SkPictureRecorder.h>
#include <SkRRect.h>
#include <SkSerialProcs.h>
#include <SkTypeface.h>
#include "node/DrawnContent.h"
#include "node/RenderNode.h"

namespace skiko {
namespace node {

// Forwards the drawing of a recording to another canvas, and collects the render nodes instead of
// drawing them.
class ContentReaderCanvas : public SkNWayCanvas {
public:
    ContentReaderCanvas(SkCanvas *target, const SkRect& cullRect, DrawnContent& content, bool markNodes)
        : SkNWayCanvas(target->imageInfo().width(), target->imageInfo().height()),
          target(target), content(content), markNodes(markNodes) {
        this->addCanvas(target);
        this->states.push_back(State { cullRect });
    }

protected:
    void onDrawDrawable(SkDrawable *drawable, const SkMatrix *matrix) override {
        if (!RenderNode::IsRenderNode(drawable)) {
            this->content.hasLiveDrawables = true;
            drawable->draw(this, matrix);
            return;
        }
        SkMatrix total = this->target->getTotalMatrix();
        if (matrix) {
            total.preConcat(*matrix);
        }
        const State& state = this->states.back();
        this->content.children.push_back(DrawnContent::Child {
            static_cast<RenderNode *>(drawable),
            total,
            state.clipBounds,
            state.filterArea,
            state.isInLayer,
            state.isInShapedClip
        });
        if (this->markNodes) {
            // Puts the node's place, and the clip and layers around it, into the fingerprint.
            this->target->drawAnnotation(SkRect::MakeEmpty(), "node", nullptr);
            // Skia leaves out the clips around nothing but an annotation, and the layer around a single drawing.
            this->target->drawRect(SkRect::MakeWH(1.0f, 1.0f), SkPaint());
            this->target->drawRect(SkRect::MakeWH(1.0f, 1.0f), SkPaint());
        }
    }

    void onClipRect(const SkRect& rect, SkClipOp op, ClipEdgeStyle style) override {
        this->clipTo(rect, op, this->getTotalMatrix().rectStaysRect());
        SkNWayCanvas::onClipRect(rect, op, style);
    }

    void onClipRRect(const SkRRect& rrect, SkClipOp op, ClipEdgeStyle style) override {
        this->clipTo(rrect.getBounds(), op, false);
        SkNWayCanvas::onClipRRect(rrect, op, style);
    }

    void onClipPath(const SkPath& path, SkClipOp op, ClipEdgeStyle style) override {
        this->clipTo(path.getBounds(), path.isInverseFillType() ? SkClipOp::kDifference : op, false);
        SkNWayCanvas::onClipPath(path, op, style);
    }

    void onClipShader(sk_sp<SkShader> shader, SkClipOp op) override {
        this->states.back().isInShapedClip = true;
        SkNWayCanvas::onClipShader(std::move(shader), op);
    }

    void onClipRegion(const SkRegion& region, SkClipOp op) override {
        this->states.back().isInShapedClip = true;
        SkNWayCanvas::onClipRegion(region, op);
    }

    void onResetClip() override {
        this->states.back().isInShapedClip = true;
        this->states.back().clipBounds = this->states.front().clipBounds;
        SkNWayCanvas::onResetClip();
    }

    void willSave() override {
        this->states.push_back(State(this->states.back()));
        SkNWayCanvas::willSave();
    }

    SaveLayerStrategy getSaveLayerStrategy(const SaveLayerRec& rec) override {
        State state = this->states.back();
        state.isInLayer = true;
        if (!state.filterArea && rec.fPaint && rec.fPaint->getImageFilter()) {
            state.filterArea = state.clipBounds;
        }
        this->states.push_back(state);
        if (rec.fBackdrop) {
            this->content.readsBackdrop = true;
        }
        return SkNWayCanvas::getSaveLayerStrategy(rec);
    }

    void willRestore() override {
        if (this->states.size() > 1) {
            this->states.pop_back();
        }
        SkNWayCanvas::willRestore();
    }

private:
    // One per save.
    struct State {
        // Skia's own bounds of a clip that isn't a rectangle are empty in a canvas without a limited size: its
        // coordinates are too large for the precision of a float.
        SkRect clipBounds;
        // The area of the outermost filtered layer, if there is one.
        std::optional<SkRect> filterArea;
        bool isInLayer = false;
        bool isInShapedClip = false;
    };

    void clipTo(const SkRect& bounds, SkClipOp op, bool isRect) {
        State& state = this->states.back();
        if (op != SkClipOp::kIntersect) {
            state.isInShapedClip = true;
            return;
        }
        state.isInShapedClip |= !isRect;
        SkRect mapped = this->getTotalMatrix().mapRect(bounds);
        if (mapped.isFinite() && !state.clipBounds.intersect(mapped)) {
            state.clipBounds = SkRect::MakeEmpty();
        }
    }

    SkCanvas *target;
    DrawnContent& content;
    bool markNodes;
    std::vector<State> states;
};

static sk_sp<const SkData> imageId(SkImage *image, void *) {
    uint32_t id = image->uniqueID();
    return SkData::MakeWithCopy(&id, sizeof(id));
}


static sk_sp<const SkData> typefaceId(SkTypeface *typeface, void *) {
    uint32_t id = typeface->uniqueID();
    return SkData::MakeWithCopy(&id, sizeof(id));
}

DrawnContent DrawnContent::Read(SkDrawable *recording, const SkRect& cullRect, sk_sp<SkData> *fingerprint) {
    DrawnContent content;
    if (!recording) {
        return content;
    }
    // A bounding hierarchy is what makes Skia compute the bounds of a recording from its drawing,
    // instead of reporting the cull rect it was given.
    SkRTreeFactory bbhFactory;
    SkPictureRecorder recorder;
    SkCanvas *canvas = recorder.beginRecording(cullRect, &bbhFactory);
    ContentReaderCanvas reader(canvas, cullRect, content, fingerprint != nullptr);
    recording->draw(&reader);
    sk_sp<SkPicture> own = recorder.finishRecordingAsPicture();
    content.bounds = own->cullRect();

    if (fingerprint) {
        SkSerialProcs procs;
        procs.fImageProc = imageId;
        procs.fTypefaceProc = typefaceId;
        *fingerprint = own->serialize(&procs);
    }
    return content;
}

} // namespace node
} // namespace skiko
