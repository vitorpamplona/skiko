// Frame callbacks of Wayland surfaces that belong to the toolkit; see WaylandVisibility.kt.
//
// libwayland-client is the one that the toolkit has loaded. It isn't linked, because an X11 desktop may not have it.

#include <cstdint>
#include <dlfcn.h>
#include <jni.h>

extern "C" {
struct wl_proxy;
struct wl_interface;
}

namespace {

constexpr uint32_t kSurfaceFrame = 3; // WL_SURFACE_FRAME

struct WaylandClient {
    wl_proxy* (*marshalConstructor)(wl_proxy*, uint32_t, const wl_interface*, ...);
    int (*addListener)(wl_proxy*, void (**)(void), void*);
    void (*destroy)(wl_proxy*);
    const wl_interface* callbackInterface;

    static const WaylandClient* get() {
        static const WaylandClient client;
        return client.callbackInterface ? &client : nullptr;
    }

private:
    WaylandClient() : marshalConstructor(nullptr), addListener(nullptr), destroy(nullptr), callbackInterface(nullptr) {
        void* library = dlopen("libwayland-client.so.0", RTLD_LAZY | RTLD_LOCAL);
        if (!library) return;
        marshalConstructor = reinterpret_cast<decltype(marshalConstructor)>(dlsym(library, "wl_proxy_marshal_constructor"));
        addListener = reinterpret_cast<decltype(addListener)>(dlsym(library, "wl_proxy_add_listener"));
        destroy = reinterpret_cast<decltype(destroy)>(dlsym(library, "wl_proxy_destroy"));
        if (marshalConstructor && addListener && destroy) {
            callbackInterface = static_cast<const wl_interface*>(dlsym(library, "wl_callback_interface"));
        }
    }
};

struct FrameRequest {
    JavaVM* vm;
    jobject visibility;
    jmethodID onFrame;
    wl_proxy* callback;
};

void onDone(void* data, wl_proxy*, uint32_t) {
    auto* request = static_cast<FrameRequest*>(data);
    WaylandClient::get()->destroy(request->callback);

    JNIEnv* env = nullptr;
    if (request->vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
        env->CallVoidMethod(request->visibility, request->onFrame);
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
        env->DeleteGlobalRef(request->visibility);
    }
    delete request;
}

void (*const kListener[])(void) = { reinterpret_cast<void (*)(void)>(onDone) };

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL Java_org_jetbrains_skiko_swing_WaylandVisibility_nativeAvailable(JNIEnv*, jclass) {
    return WaylandClient::get() != nullptr;
}

JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_swing_WaylandVisibility_nativeRequest(
    JNIEnv* env, jclass, jlong surface, jobject visibility
) {
    const WaylandClient* client = WaylandClient::get();
    jmethodID onFrame = env->GetMethodID(env->GetObjectClass(visibility), "onFrame", "()V");
    JavaVM* vm = nullptr;
    if (!client || !onFrame || env->GetJavaVM(&vm) != JNI_OK) return 0;

    wl_proxy* callback = client->marshalConstructor(
        reinterpret_cast<wl_proxy*>(surface), kSurfaceFrame, client->callbackInterface, nullptr
    );
    if (!callback) return 0;

    auto* request = new FrameRequest { vm, env->NewGlobalRef(visibility), onFrame, callback };
    client->addListener(callback, const_cast<void (**)(void)>(kListener), request);
    return reinterpret_cast<jlong>(request);
}

JNIEXPORT void JNICALL Java_org_jetbrains_skiko_swing_WaylandVisibility_nativeCancel(JNIEnv* env, jclass, jlong handle) {
    auto* request = reinterpret_cast<FrameRequest*>(handle);
    WaylandClient::get()->destroy(request->callback);
    env->DeleteGlobalRef(request->visibility);
    delete request;
}

}
