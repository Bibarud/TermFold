// Build with python -m ziglang cc -target aarch64-linux-gnu.2.17 -Os -s tools/gl-probe.c -ldl -o app/src/main/assets/gl-probe-arm64
#include <stdio.h>
#include <dlfcn.h>
#include <string.h>
#define FN(lib, name, result, ...) result (*name)(__VA_ARGS__) = dlsym(lib, #name); if (!name) return 2
int main(void) {
    void *x = dlopen("libX11.so.6", RTLD_NOW | RTLD_GLOBAL);
    void *gl = dlopen("libGL.so.1", RTLD_NOW);
    if (!x || !gl) return 1;
    FN(x, XOpenDisplay, void *, const char *);
    FN(x, XDefaultRootWindow, unsigned long, void *);
    FN(x, XCreateSimpleWindow, unsigned long, void *, unsigned long, int, int, unsigned, unsigned, unsigned, unsigned long, unsigned long);
    FN(gl, glXChooseVisual, void *, void *, int, int *);
    FN(gl, glXCreateContext, void *, void *, void *, void *, int);
    FN(gl, glXMakeCurrent, int, void *, unsigned long, void *);
    FN(gl, glGetString, const char *, unsigned);
    FN(gl, glClearColor, void, float, float, float, float);
    FN(gl, glClear, void, unsigned);
    FN(gl, glReadPixels, void, int,int,int,int,unsigned,unsigned,void *);
    // Match the default visual used by XCreateSimpleWindow.
    FN(x, XDefaultVisual, void *, void *, int);
    FN(x, XVisualIDFromVisual, unsigned long, void *);
    FN(x, XGetVisualInfo, void *, void *, long, void *, int *);
    void *display = XOpenDisplay(NULL);
    if (!display) return 3;
    unsigned long info[32] = {0};
    info[1] = XVisualIDFromVisual(XDefaultVisual(display,0));
    int count = 0;
    void *visual = XGetVisualInfo(display, 1, info, &count);
    if (!visual) return 4;
    void *ctx = glXCreateContext(display, visual, NULL, 1);
    if (!ctx) return 5;
    unsigned long window = XCreateSimpleWindow(display, XDefaultRootWindow(display), 0,0,8,8,0,0,0);
    if (!glXMakeCurrent(display, window, ctx)) return 6;
    const char *renderer = glGetString(0x1F01);
    if (!renderer) return 7;
    puts(renderer);
    fflush(stdout);
    glClearColor(1,0,0,1);
    glClear(0x4000);
    unsigned char rgba[4] = {0};
    glReadPixels(0,0,1,1,0x1908,0x1401,rgba);
    if (rgba[0]<240 || rgba[1]>10 || rgba[2]>10) return 8;
    return !strstr(renderer,"virgl") || strstr(renderer,"llvmpipe") || strstr(renderer,"SwiftShader");
}
