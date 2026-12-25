#include <jawt_md.h>
#include <GL/gl.h>
#include <GL/glx.h>
#include <X11/X.h>
#include <X11/Xlib.h>
#include <X11/Xresource.h>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <unistd.h>
#include <stdio.h>
#include "jni_helpers.h"

class OffScreenContext
{
public:
    Display* display;
    GLXContext context;
    GLXFBConfig* fbConfigs;

    OffScreenContext(Display* _display, GLXContext _context, GLXFBConfig* _fbConfigs) {
        display = _display;
        context = _context;
        fbConfigs = _fbConfigs;
    }

    ~OffScreenContext() {
        XFree(fbConfigs);
        glXDestroyContext(display, context);
        XCloseDisplay(display);
    }

    static OffScreenContext* create() {
        const int glxContextAttribs[] {
            GLX_DRAWABLE_TYPE, GLX_PBUFFER_BIT,
            GLX_RENDER_TYPE, GLX_RGBA_BIT,
            GLX_RED_SIZE, 8,
            GLX_GREEN_SIZE, 8,
            GLX_BLUE_SIZE, 8,
            None
        };

        Display* display = XOpenDisplay(nullptr);

        if (!display) {
            return nullptr;
        }

        int numConfigs = 0;
        GLXFBConfig* fbConfigs = glXChooseFBConfig(display, DefaultScreen(display), glxContextAttribs, &numConfigs);

        if (!fbConfigs) {
            XCloseDisplay(display);
            return nullptr;
        }

        // The context only ever renders into pbuffers made from fbConfigs[0], so create it from that
        // config directly. glXCreateContext needs an X visual, which a pbuffer-capable config need not
        // have: Mesa returns one without a visual first, glXGetVisualFromFBConfig gave null, and the
        // renderer fell back to software.
        GLXContext context = glXCreateNewContext(display, fbConfigs[0], GLX_RGBA_TYPE, nullptr, True);

        if (!context) {
            XFree(fbConfigs);
            XCloseDisplay(display);
            return nullptr;
        }

        return new OffScreenContext(display, context, fbConfigs);
    }
};

class OffScreenBuffer
{
public:
    Display* display;
    GLXPbuffer pbuffer;
    int width;
    int height;

    OffScreenBuffer(Display* _display, GLXPbuffer _pbuffer, int _width, int _height) {
        display = _display;
        pbuffer = _pbuffer;
        width = _width;
        height = _height; 
    }

    ~OffScreenBuffer() {
        glXDestroyPbuffer(display, pbuffer);
    }

    static OffScreenBuffer* create(OffScreenContext* context, int width, int height) {
        int pbufferAttribs[] = {
            GLX_PBUFFER_WIDTH, width,
            GLX_PBUFFER_HEIGHT, height,
            None  
        };

        GLXPbuffer pbuffer = glXCreatePbuffer(context->display, context->fbConfigs[0], pbufferAttribs);

        if (!pbuffer) {
            return nullptr; 
        }

        return new OffScreenBuffer(context->display, pbuffer, width, height);
    }
};

class OffScreenTexture
{
public:
    GLuint tex;
    GLuint fbo;

    OffScreenTexture(GLuint _tex, GLuint _fbo) {
        tex = _tex;
        fbo = _fbo;
    }

    ~OffScreenTexture() {
        glDeleteFramebuffers(1, &fbo);
        glDeleteTextures(1, &tex);
    }
};

/** An OpenGL context that LinuxOpenGLSwingRenderer uses without a window. */
class SwingContext
{
public:
    typedef void (*Proc)();

    virtual ~SwingContext() {}
    virtual bool makeCurrent() = 0;
    virtual void clearCurrent() = 0;
    virtual Proc getProc(const char* name) = 0;
};

static SwingContext::Proc getSwingContextProc(void* context, const char* name) {
    return static_cast<SwingContext *>(context)->getProc(name);
}

class GlxSwingContext : public SwingContext
{
    OffScreenContext* context;
    // glXMakeCurrent wants a drawable. Nothing is drawn there, so its size doesn't matter.
    OffScreenBuffer* buffer;

    GlxSwingContext(OffScreenContext* _context, OffScreenBuffer* _buffer) : context(_context), buffer(_buffer) {}

public:
    ~GlxSwingContext() override {
        delete buffer;
        delete context;
    }

    static GlxSwingContext* create() {
        OffScreenContext* context = OffScreenContext::create();
        if (!context) return nullptr;
        OffScreenBuffer* buffer = OffScreenBuffer::create(context, 1, 1);
        if (!buffer) {
            delete context;
            return nullptr;
        }
        return new GlxSwingContext(context, buffer);
    }

    bool makeCurrent() override {
        return glXMakeCurrent(context->display, buffer->pbuffer, context->context);
    }

    void clearCurrent() override {
        glXMakeCurrent(context->display, None, nullptr);
    }

    Proc getProc(const char* name) override {
        // Skia also asks for functions of EGL. GLX has none, but returns a pointer for any name, and Skia calls it.
        if (strncmp(name, "egl", 3) == 0) return nullptr;
        return glXGetProcAddress(reinterpret_cast<const GLubyte *>(name));
    }
};

/**
 * The parts of EGL that EglSwingContext uses. The library is loaded on demand, since not every system has it, and
 * the declarations are here because the headers of older systems lack some of them.
 */
struct Egl
{
    typedef void* Object;

    static const int EXTENSIONS = 0x3055;
    static const int PLATFORM_WAYLAND = 0x31D8;
    static const int OPENGL_API = 0x30A2;
    static const int OPENGL_BIT = 0x0008;
    static const int RENDERABLE_TYPE = 0x3040;
    static const int RED_SIZE = 0x3024;
    static const int GREEN_SIZE = 0x3023;
    static const int BLUE_SIZE = 0x3022;
    static const int ALPHA_SIZE = 0x3021;
    static const int NONE = 0x3038;

    void* library;
    SwingContext::Proc (*getProcAddress)(const char* name);
    const char* (*queryString)(Object display, int name);
    unsigned (*initialize)(Object display, int* major, int* minor);
    unsigned (*bindApi)(unsigned api);
    unsigned (*chooseConfig)(Object display, const int* attributes, Object* configs, int size, int* count);
    Object (*createContext)(Object display, Object config, Object shared, const int* attributes);
    unsigned (*destroyContext)(Object display, Object context);
    unsigned (*makeCurrent)(Object display, Object draw, Object read, Object context);
    Object (*getPlatformDisplay)(unsigned platform, void* native, const int* attributes);

    /** Null if the system has no EGL that can do this. */
    static const Egl* get() {
        static const Egl* instance = load();
        return instance;
    }

private:
    template<typename T>
    bool find(T& function, const char* name) {
        function = reinterpret_cast<T>(dlsym(library, name));
        return function != nullptr;
    }

    static const Egl* load() {
        Egl* egl = new Egl();
        egl->library = dlopen("libEGL.so.1", RTLD_LAZY | RTLD_LOCAL);
        if (egl->library &&
            egl->find(egl->getProcAddress, "eglGetProcAddress") &&
            egl->find(egl->queryString, "eglQueryString") &&
            egl->find(egl->initialize, "eglInitialize") &&
            egl->find(egl->bindApi, "eglBindAPI") &&
            egl->find(egl->chooseConfig, "eglChooseConfig") &&
            egl->find(egl->createContext, "eglCreateContext") &&
            egl->find(egl->destroyContext, "eglDestroyContext") &&
            egl->find(egl->makeCurrent, "eglMakeCurrent")
        ) {
            egl->getPlatformDisplay = reinterpret_cast<Object (*)(unsigned, void*, const int*)>(
                egl->getProcAddress("eglGetPlatformDisplayEXT"));
            if (egl->getPlatformDisplay) return egl;
        }
        if (egl->library) dlclose(egl->library);
        delete egl;
        return nullptr;
    }
};

/** A context on the GPU of the Wayland compositor. */
class EglSwingContext : public SwingContext
{
    const Egl* egl;
    Egl::Object display;
    Egl::Object context;

    EglSwingContext(const Egl* _egl, Egl::Object _display, Egl::Object _context)
        : egl(_egl), display(_display), context(_context) {}

    static bool hasExtension(const char* extensions, const char* name) {
        size_t length = strlen(name);
        for (const char* at = extensions; at && (at = strstr(at, name)); at += length) {
            bool starts = at == extensions || at[-1] == ' ';
            bool ends = at[length] == ' ' || at[length] == '\0';
            if (starts && ends) return true;
        }
        return false;
    }

public:
    // EGL returns the same display every time, so it is not terminated: other contexts may use it.
    ~EglSwingContext() override {
        egl->destroyContext(display, context);
    }

    static EglSwingContext* create() {
        const Egl* egl = Egl::get();
        if (!egl) return nullptr;

        const char* clientExtensions = egl->queryString(nullptr, Egl::EXTENSIONS);
        if (!hasExtension(clientExtensions, "EGL_EXT_platform_wayland") &&
            !hasExtension(clientExtensions, "EGL_KHR_platform_wayland")) return nullptr;

        // Without a wl_display, EGL makes its own connection to the compositor.
        Egl::Object display = egl->getPlatformDisplay(Egl::PLATFORM_WAYLAND, nullptr, nullptr);
        if (!display || !egl->initialize(display, nullptr, nullptr)) return nullptr;
        if (!hasExtension(egl->queryString(display, Egl::EXTENSIONS), "EGL_KHR_surfaceless_context")) return nullptr;

        const int configAttributes[] {
            Egl::RENDERABLE_TYPE, Egl::OPENGL_BIT,
            Egl::RED_SIZE, 8,
            Egl::GREEN_SIZE, 8,
            Egl::BLUE_SIZE, 8,
            Egl::ALPHA_SIZE, 8,
            Egl::NONE
        };
        Egl::Object config = nullptr;
        int count = 0;
        if (!egl->chooseConfig(display, configAttributes, &config, 1, &count) || count < 1) return nullptr;

        const int contextAttributes[] { Egl::NONE };
        if (!egl->bindApi(Egl::OPENGL_API)) return nullptr;
        Egl::Object context = egl->createContext(display, config, nullptr, contextAttributes);
        return context ? new EglSwingContext(egl, display, context) : nullptr;
    }

    bool makeCurrent() override {
        // The API is a setting of the thread, and other code there may use OpenGL ES.
        return egl->bindApi(Egl::OPENGL_API) && egl->makeCurrent(display, nullptr, nullptr, context);
    }

    void clearCurrent() override {
        egl->makeCurrent(display, nullptr, nullptr, nullptr);
    }

    Proc getProc(const char* name) override {
        return egl->getProcAddress(name);
    }
};

extern "C"
{
    JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_swing_LinuxOpenGLSwingRenderer_makeContext(
        JNIEnv *env, jobject renderer, jboolean isWayland)
    {
        SwingContext* context = isWayland
            ? static_cast<SwingContext*>(EglSwingContext::create())
            : static_cast<SwingContext*>(GlxSwingContext::create());
        return toJavaPointer(context);
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_swing_LinuxOpenGLSwingRenderer_disposeContext(
        JNIEnv *env, jobject renderer, jlong contextPtr)
    {
        delete fromJavaPointer<SwingContext *>(contextPtr);
    }

    JNIEXPORT jboolean JNICALL Java_org_jetbrains_skiko_swing_LinuxOpenGLSwingRenderer_makeCurrent(
        JNIEnv *env, jobject renderer, jlong contextPtr)
    {
        return fromJavaPointer<SwingContext *>(contextPtr)->makeCurrent();
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_swing_LinuxOpenGLSwingRenderer_clearCurrent(
        JNIEnv *env, jobject renderer, jlong contextPtr)
    {
        fromJavaPointer<SwingContext *>(contextPtr)->clearCurrent();
    }

    JNIEXPORT jstring JNICALL Java_org_jetbrains_skiko_swing_LinuxOpenGLSwingRenderer_getAdapterName(
        JNIEnv *env, jobject renderer, jlong contextPtr)
    {
        typedef const GLubyte* (*GetString)(GLenum name);
        GetString getString = reinterpret_cast<GetString>(getSwingContextProc(fromJavaPointer<void *>(contextPtr), "glGetString"));
        const GLubyte* name = getString ? getString(GL_RENDERER) : nullptr;
        return name ? env->NewStringUTF(reinterpret_cast<const char *>(name)) : nullptr;
    }

    JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_swing_LinuxOpenGLSwingRenderer_getProcAddressFunction(
        JNIEnv *env, jobject renderer)
    {
        return toJavaPointer(getSwingContextProc);
    }

    JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_makeOffScreenContext(
        JNIEnv *env, jobject contextHandler)
    {
        OffScreenContext* context = OffScreenContext::create();
        return toJavaPointer(context);
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_disposeOffScreenContext(
        JNIEnv *env, jobject contextHandler, jlong contextPtr)
    {
        OffScreenContext* context = fromJavaPointer<OffScreenContext *>(contextPtr);

        if (context) {
            delete context;
        }
    }

    JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_makeOffScreenBuffer(
        JNIEnv *env, jobject contextHandler, jlong contextPtr, jlong oldBufferPtr, jint width, jint height)
    {
        OffScreenContext* context = fromJavaPointer<OffScreenContext *>(contextPtr);
        OffScreenBuffer* oldBuffer = fromJavaPointer<OffScreenBuffer *>(oldBufferPtr);

        OffScreenBuffer* buffer;
        if (oldBuffer == nullptr || oldBuffer->width != width || oldBuffer->height != height) {
            if (oldBuffer != nullptr) {
                delete oldBuffer;
            }
            buffer = OffScreenBuffer::create(context, width, height);
        } else {
            buffer = oldBuffer;
        }

        return toJavaPointer(buffer);
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_disposeOffScreenBuffer(
        JNIEnv *env, jobject contextHandler, jlong bufferPtr)
    {
        OffScreenBuffer* buffer = fromJavaPointer<OffScreenBuffer *>(bufferPtr);
        if (buffer) {
            delete buffer;
        }
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_startRendering(
        JNIEnv *env, jobject contextHandler, jlong contextPtr, jlong bufferPtr)
    {
        OffScreenContext* context = fromJavaPointer<OffScreenContext *>(contextPtr);
        OffScreenBuffer* buffer = fromJavaPointer<OffScreenBuffer *>(bufferPtr);

        glXMakeCurrent(context->display, buffer->pbuffer, context->context);
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_finishRendering(
        JNIEnv *env, jobject contextHandler, jlong contextPtr)
    {
        OffScreenContext* context = fromJavaPointer<OffScreenContext *>(contextPtr);
        glXMakeCurrent(context->display, None, nullptr);
    }

    JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_createAndBindTexture(
        JNIEnv *env, jobject contextHandler, jint width, jint height)
    {
        GLuint tex;
        glGenTextures(1, &tex);
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);

        GLuint fbo;
        glGenFramebuffers(1, &fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);

        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);

        OffScreenTexture *texture = new OffScreenTexture(tex, fbo);

        return toJavaPointer(texture);
    }

    JNIEXPORT GLuint JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_getFboId(
        JNIEnv *env, jobject contextHandler, jlong texturePtr)
    {
        OffScreenTexture *texture = fromJavaPointer<OffScreenTexture *>(texturePtr);

        return texture->fbo;
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_graphicapi_OpenGLOffscreenContext_unbindAndDisposeTexture(
        JNIEnv *env, jobject contextHandler, jlong texturePtr)
    {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glBindTexture(GL_TEXTURE_2D, 0);
        OffScreenTexture *texture = fromJavaPointer<OffScreenTexture *>(texturePtr);

        if (texture) {
            delete texture;
        }
    }
} // extern "C"
