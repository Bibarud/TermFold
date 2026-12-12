// Orbit, a standalone Linux X11 animation for the TermFold installation demo.
// Build with build-orbit.py. No network, files or account required.
#include <dlfcn.h>
#include <math.h>
#include <time.h>
#include <unistd.h>

typedef unsigned long ID;
typedef void *Ptr;
typedef struct { short x, y; } Point;
#define LOAD(ret, symbol, ...) ret (*symbol)(__VA_ARGS__) = dlsym(x, #symbol); if (!symbol) return 1
static double seconds(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec / 1e9;
}
int main(void) {
    Ptr x = dlopen("libX11.so.6", RTLD_NOW);
    if (!x) return 1;
    LOAD(Ptr, XOpenDisplay, const char *);
    LOAD(ID, XDefaultRootWindow, Ptr);
    LOAD(int, XDisplayWidth, Ptr, int);
    LOAD(int, XDisplayHeight, Ptr, int);
    LOAD(int, XDefaultDepth, Ptr, int);
    LOAD(ID, XCreateSimpleWindow, Ptr, ID, int, int, unsigned, unsigned, unsigned, ID, ID);
    LOAD(ID, XCreatePixmap, Ptr, ID, unsigned, unsigned, unsigned);
    LOAD(Ptr, XCreateGC, Ptr, ID, ID, Ptr);
    LOAD(int, XMapWindow, Ptr, ID);
    LOAD(int, XStoreName, Ptr, ID, const char *);
    LOAD(int, XSetForeground, Ptr, Ptr, ID);
    LOAD(int, XFillRectangle, Ptr, ID, Ptr, int, int, unsigned, unsigned);
    LOAD(int, XDrawLines, Ptr, ID, Ptr, Point *, int, int);
    LOAD(int, XSetLineAttributes, Ptr, Ptr, unsigned, int, int, int);
    LOAD(int, XCopyArea, Ptr, ID, ID, Ptr, int, int, unsigned, unsigned, int, int);
    LOAD(int, XSetGraphicsExposures, Ptr, Ptr, int);
    LOAD(int, XSync, Ptr, int);
    Ptr d = XOpenDisplay(0);
    if (!d) return 1;
    int w = XDisplayWidth(d, 0), h = XDisplayHeight(d, 0);
    int size = w < h ? w : h;
    ID win = XCreateSimpleWindow(d, XDefaultRootWindow(d), 0, 0, w, h, 0, 0, 0x08080b);
    ID buf = XCreatePixmap(d, win, size, size, XDefaultDepth(d, 0));
    Ptr gc = XCreateGC(d, win, 0, 0);
    XSetGraphicsExposures(d, gc, 0);
    XSetLineAttributes(d, gc, 1 + size / 680, 0, 2, 1);
    XStoreName(d, win, "Orbit");
    XMapWindow(d, win);
    double start = seconds();
    for (;;) {
        double now = seconds(), t = now - start;
        double a = .7 + .54*sin(t*.96), b = t*.46;
        XSetForeground(d, gc, 0x08080b);
        XFillRectangle(d, buf, gc, 0, 0, size, size);
        // Twist a family of elliptical cross sections around a torus, then
        // rotate and perspective-project the result onto the X pixmap.
        for (int i=0; i<124; ++i) {
            double u = 2*M_PI*i/124 + t*.24, twist = 3*u-t*1.65;
            double f = (.5+.5*cos(2*u-t*1.1));
            int r = 240 + 15*f, g = 90 + 147*f, blue = 21 + 162*f*f;
            XSetForeground(d, gc, (r<<16)|(g<<8)|blue);
            Point p[97];
            for (int j=0; j<=96; ++j) {
                double v = j*M_PI/48;
                double m = .17*cos(v), n = .052*sin(v);
                double rad = .286 + m*cos(twist) - n*sin(twist);
                double x0 = rad*cos(u), y0 = rad*sin(u), z0 = m*sin(twist)+n*cos(twist);
                double y = y0*cos(a)-z0*sin(a), z = y0*sin(a)+z0*cos(a);
                double k = .94/(1-z*.42);
                p[j]=(Point){size*(.5+k*(x0*cos(b)-y*sin(b))),size*(.5+k*(x0*sin(b)+y*cos(b)))};
            }
            XDrawLines(d, buf, gc, p, 97, 0);
        }
        XCopyArea(d, buf, win, gc, 0, 0, size, size, (w-size)/2, (h-size)/2);
        XSync(d, 0);
        double rest = .016667 - (seconds() - now);
        if (rest>0) usleep(rest*1e6);
    }
}
