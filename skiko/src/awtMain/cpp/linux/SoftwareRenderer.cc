#include <jawt_md.h>
#include <X11/Xresource.h>
#include <stdint.h>
#include "jni_helpers.h"

#include "SkColorSpace.h"
#include "SkSurface.h"
#include "src/core/SkAutoMalloc.h"

class SoftwareDevice
{
public:
    Display* display;
    Window window;
    GC gc;
    sk_sp<SkSurface> surface;
    unsigned int depth = 0;
    SkColorType colorSpace = kUnknown_SkColorType;

    void initDevice() {
        Window wnd;
        int x, y;
        unsigned int w, h, border;
        XGetGeometry(display, window, &wnd, &x, &y, &w, &h, &border, &depth);

        switch(depth) {
            case 16:
                colorSpace = kRGB_565_SkColorType;
                break;
            case 24: case 32:
                colorSpace = kBGRA_8888_SkColorType;
                break;
            default:
                colorSpace = kUnknown_SkColorType;
        }
    }

    ~SoftwareDevice() {
        if (display != NULL && gc != NULL)
        {
            XFreeGC(display, gc);
        }
    }
};

// Copies an area of the surface to the same place in the window.
static void putImage(SoftwareDevice *device, SkSurface *surface, const SkIRect& area)
{
    SkPixmap pm;
    if (!surface->peekPixels(&pm)) {
        return;
    }
    int bitsPerPixel = pm.info().bytesPerPixel() * 8;
    XImage image;
    memset(&image, 0, sizeof(image));
    image.width = pm.width();
    image.height = pm.height();
    image.format = ZPixmap;
    image.data = (char*) pm.addr();
    image.byte_order = LSBFirst;
    image.bitmap_unit = bitsPerPixel;
    image.bitmap_bit_order = LSBFirst;
    image.bitmap_pad = bitsPerPixel;
    image.depth = device->depth;
    image.bytes_per_line = pm.rowBytes() - pm.width() * pm.info().bytesPerPixel();
    image.bits_per_pixel = bitsPerPixel;
    if (!XInitImage(&image)) {
        return;
    }
    XPutImage(
        device->display, device->window, device->gc, &image,
        area.x(), area.y(), area.x(), area.y(), area.width(), area.height());
}

extern "C"
{
    JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_renderer_LinuxSoftwareRenderer_createDevice(
        JNIEnv *env, jobject renderer, jlong displayPtr, jlong windowPtr, jint width, jint height)
    {
        Display *display = fromJavaPointer<Display *>(displayPtr);
        Window window = fromJavaPointer<Window>(windowPtr);
        SoftwareDevice *device = new SoftwareDevice();
        device->display = display;
        device->window = window;
        device->gc = XCreateGC(device->display, device->window, 0, nullptr);
        device->initDevice();
        if (device->colorSpace == kUnknown_SkColorType)
        {
            return 0L;
        }

        device->surface.reset();
        SkImageInfo info = SkImageInfo::Make(
            width, height, device->colorSpace, kPremul_SkAlphaType,
            SkColorSpace::MakeSRGB());
        device->surface = SkSurfaces::Raster(info);

        return toJavaPointer(device);
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_renderer_AbstractDirectSoftwareRenderer_resize(
        JNIEnv *env, jobject renderer, jlong devicePtr, jint width, jint height)
    {
        SoftwareDevice *device = fromJavaPointer<SoftwareDevice *>(devicePtr);
        device->surface.reset();
        SkImageInfo info = SkImageInfo::Make(
            width, height, device->colorSpace, kPremul_SkAlphaType,
            SkColorSpace::MakeSRGB());
        device->surface = SkSurfaces::Raster(info);
    }

    JNIEXPORT jlong JNICALL Java_org_jetbrains_skiko_renderer_AbstractDirectSoftwareRenderer_acquireSurface(
        JNIEnv *env, jobject renderer, jlong devicePtr)
    {
        SoftwareDevice *device = fromJavaPointer<SoftwareDevice *>(devicePtr);
        return toJavaPointer(device->surface.release());
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_renderer_AbstractDirectSoftwareRenderer_finishFrame(
        JNIEnv *env, jobject renderer, jlong devicePtr, jlong surfacePtr)
    {
        SkSurface *surface = fromJavaPointer<SkSurface *>(surfacePtr);
        putImage(fromJavaPointer<SoftwareDevice *>(devicePtr), surface, SkIRect::MakeWH(surface->width(), surface->height()));
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_renderer_LinuxSoftwareRenderer_finishFrameArea(
        JNIEnv *env, jobject renderer, jlong devicePtr, jlong surfacePtr, jint x, jint y, jint width, jint height)
    {
        putImage(
            fromJavaPointer<SoftwareDevice *>(devicePtr), fromJavaPointer<SkSurface *>(surfacePtr),
            SkIRect::MakeXYWH(x, y, width, height));
    }

    JNIEXPORT void JNICALL Java_org_jetbrains_skiko_renderer_AbstractDirectSoftwareRenderer_disposeDevice(
        JNIEnv *env, jobject renderer, jlong devicePtr)
    {
        SoftwareDevice *device = fromJavaPointer<SoftwareDevice *>(devicePtr);
        delete device;
    }
}
