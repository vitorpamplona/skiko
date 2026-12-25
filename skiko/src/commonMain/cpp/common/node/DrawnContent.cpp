#include <SkBBHFactory.h>
#include <SkImage.h>
#include <SkNWayCanvas.h>
#include <SkPicture.h>
#include <SkPictureRecorder.h>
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
    ContentReaderCanvas(SkCanvas *target, DrawnContent& content, bool markNodes)
        : SkNWayCanvas(target->imageInfo().width(), target->imageInfo().height()),
          target(target), content(content), markNodes(markNodes) {
        this->addCanvas(target);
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
        this->content.children.push_back(DrawnContent::Child {
            static_cast<RenderNode *>(drawable),
            total,
            SkRect::Make(this->target->getDeviceClipBounds()),
            this->filterAreas.empty() ? std::nullopt : this->filterAreas.back()
        });
        if (this->markNodes) {
            // Puts the node's place, and the clip and layers around it, into the fingerprint.
            this->target->drawAnnotation(SkRect::MakeEmpty(), "node", nullptr);
        }
    }

    void willSave() override {
        this->filterAreas.push_back(this->filterAreas.empty() ? std::nullopt : this->filterAreas.back());
        SkNWayCanvas::willSave();
    }

    SaveLayerStrategy getSaveLayerStrategy(const SaveLayerRec& rec) override {
        std::optional<SkRect> area = this->filterAreas.empty() ? std::nullopt : this->filterAreas.back();
        if (!area && rec.fPaint && rec.fPaint->getImageFilter()) {
            area = SkRect::Make(this->target->getDeviceClipBounds());
        }
        this->filterAreas.push_back(area);
        if (rec.fBackdrop) {
            this->content.readsBackdrop = true;
        }
        return SkNWayCanvas::getSaveLayerStrategy(rec);
    }

    void willRestore() override {
        if (!this->filterAreas.empty()) {
            this->filterAreas.pop_back();
        }
        SkNWayCanvas::willRestore();
    }

private:
    SkCanvas *target;
    DrawnContent& content;
    bool markNodes;
    // One entry per save, the outermost filtered layer's area if there is one.
    std::vector<std::optional<SkRect>> filterAreas;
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
    ContentReaderCanvas reader(canvas, content, fingerprint != nullptr);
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
