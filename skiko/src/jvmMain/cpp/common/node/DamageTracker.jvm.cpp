#include <jni.h>
#include <SkPicture.h>
#include <SkPictureRecorder.h>
#include "../interop.hh"
#include "node/DamageTracker.h"

static void deleteDamageTracker(skiko::node::DamageTracker *instance) {
    delete instance;
}

extern "C" JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_node_DamageTrackerKt_DamageTracker_1nMake
  (JNIEnv *env, jclass jclass) {
    return reinterpret_cast<jlong>(new skiko::node::DamageTracker());
}

extern "C" JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_node_DamageTrackerKt_DamageTracker_1nGetFinalizer
  (JNIEnv *env, jclass jclass) {
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(&deleteDamageTracker));
}

extern "C" JNIEXPORT void JNICALL Java_org_jetbrains_skiko_node_DamageTrackerKt_DamageTracker_1nReset
  (JNIEnv *env, jclass jclass, jlong ptr) {
    reinterpret_cast<skiko::node::DamageTracker *>(ptr)->reset();
}

// Stores the number of damaged areas, or -1 for all of the frame, followed by the four sides of each.
extern "C" JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_node_DamageTrackerKt_DamageTracker_1nFinishRecording
  (JNIEnv *env, jclass jclass, jlong ptr, jlong recorderPtr, jint width, jint height, jintArray damageArray) {
    auto instance = reinterpret_cast<skiko::node::DamageTracker *>(ptr);
    auto recorder = reinterpret_cast<SkPictureRecorder *>(recorderPtr);

    // The nodes are only found in a recording that still refers to them, which a picture doesn't.
    sk_sp<SkDrawable> frame = recorder->finishRecordingAsDrawable();
    if (!frame) {
        return 0;
    }
    auto damage = instance->update(frame.get(), SkISize::Make(width, height));

    jint result[1 + skiko::node::DamageTracker::kMaxRects * 4];
    jsize length = 0;
    result[length++] = damage ? static_cast<jint>(damage->size()) : -1;
    if (damage) {
        for (const SkIRect& rect : *damage) {
            result[length++] = rect.left();
            result[length++] = rect.top();
            result[length++] = rect.right();
            result[length++] = rect.bottom();
        }
    }
    env->SetIntArrayRegion(damageArray, 0, length, result);
    return reinterpret_cast<jlong>(frame->makePictureSnapshot().release());
}
