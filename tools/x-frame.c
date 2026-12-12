// Build from the repository root with Zig 0.16.0
// python -m ziglang cc -target aarch64-linux-gnu.2.27 -O3 -s tools/x-frame.c -ldl -o app/src/main/assets/x-frame-arm64
//
// XDamage tracks changed rows. MIT-SHM writes them into Android's sealed memfd.
// The viewer acknowledges each frame before the next write to that memory.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>
#define F(l, n, r, ...)               \
  r (*n)(__VA_ARGS__) = dlsym(l, #n); \
  if (!n) {                           \
    puts(#n);                         \
    return 2;                         \
  }
typedef void *P;
typedef unsigned int U;
typedef struct {
  U seq;
} cookie;

#include <arm_neon.h>
#include <fcntl.h>
#include <poll.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
typedef unsigned long XID;
typedef struct {
  short x, y;
  unsigned short w, h;
} Rect;
typedef union {
  long pad[24];
  struct {
    int type;
    XID serial;
    int send_event;
    P display;
    XID drawable, damage;
    int level, more;
    XID timestamp;
    Rect area, geometry;
  };
} DamageEvent;

static int receive_fd(int sock) {
  char ch;
  struct iovec iov = {&ch, 1};
  union {
    struct cmsghdr align;
    char buf[CMSG_SPACE(sizeof(int))];
  } ancillary;
  struct msghdr msg = {.msg_iov = &iov,
                       .msg_iovlen = 1,
                       .msg_control = ancillary.buf,
                       .msg_controllen = sizeof ancillary.buf};
  if (recvmsg(sock, &msg, MSG_CMSG_CLOEXEC) != 1) return -1;
  struct cmsghdr *hdr = CMSG_FIRSTHDR(&msg);
  if (!hdr || hdr->cmsg_level != SOL_SOCKET || hdr->cmsg_type != SCM_RIGHTS ||
      hdr->cmsg_len != CMSG_LEN(sizeof(int)))
    return -1;
  int fd;
  memcpy(&fd, CMSG_DATA(hdr), sizeof fd);
  return fd;
}

// The X root uses 24-bit BGRX. Match the viewer's RGB565 without an extra
// buffer.
static void pack(uint8_t *pixels, size_t n) {
  size_t i = 0;
  for (; i + 8 <= n; i += 8) {
    uint8x8x4_t v = vld4_u8(pixels + i * 4);
    uint16x8_t r = vshlq_n_u16(vmovl_u8(v.val[2]), 8);
    uint16x8_t g = vshll_n_u8(v.val[1], 3);
    uint16x8_t b = vmovl_u8(vshr_n_u8(v.val[0], 3));
    uint16x8_t rg = vorrq_u16(vandq_u16(r, vdupq_n_u16(0xf800)),
                              vandq_u16(g, vdupq_n_u16(0x07e0)));
    vst1q_u16((uint16_t *)pixels + i, vorrq_u16(rg, b));
  }
  for (; i < n; i++) {
    uint8_t *p = pixels + 4 * i;
    ((uint16_t *)pixels)[i] =
        ((p[2] & 248) << 8) | ((p[1] & 252) << 3) | (p[0] >> 3);
  }
}
int main(int argc, char **argv) {
  if (argc != 4) return 1;
  int w = atoi(argv[1]), h = atoi(argv[2]), fps = atoi(argv[3]);
  if (w < 2 || w > 8192 || h < 1 || h > 8192 || w * h > 6000000 || fps < 1 ||
      fps > 240)
    return 1;
  P x = dlopen("libX11.so.6", RTLD_NOW | RTLD_GLOBAL),
    xc = dlopen("libX11-xcb.so.1", 2), cb = dlopen("libxcb.so.1", 2),
    sh = dlopen("libxcb-shm.so.0", 2);
  F(x, XOpenDisplay, P, char *);
  F(x, XDefaultRootWindow, unsigned long, P);
  F(xc, XGetXCBConnection, P, P);
  F(cb, xcb_generate_id, U, P);
  F(sh, xcb_shm_attach_fd_checked, cookie, P, U, int, uint8_t);
  F(cb, xcb_request_check, uint8_t *, P, cookie);
  F(sh, xcb_shm_get_image, cookie, P, U, int16_t, int16_t, uint16_t, uint16_t,
    U, uint8_t, U, U);
  F(sh, xcb_shm_get_image_reply, uint8_t *, P, cookie, P);
  P d = XOpenDisplay(0);
  if (!d) return 3;
  U root = XDefaultRootWindow(d);
  P c = XGetXCBConnection(d);

  P damage = dlopen("libXdamage.so.1", 2);
  F(damage, XDamageQueryExtension, int, P, int *, int *);
  F(damage, XDamageCreate, XID, P, XID, int);
  F(x, XConnectionNumber, int, P);
  F(x, XPending, int, P);
  F(x, XNextEvent, int, P, DamageEvent *);
  F(x, XDefaultDepth, int, P, int);
  F(x, XSync, int, P, int);
  int base, errors;
  if (XDefaultDepth(d, 0) != 24 || !XDamageQueryExtension(d, &base, &errors))
    return 4;
  int listener = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
  struct sockaddr_un addr = {.sun_family = AF_UNIX, .sun_path = "frames"};
  if (listener < 0 || bind(listener, (struct sockaddr *)&addr, sizeof addr) ||
      listen(listener, 1))
    return 5;
  alarm(8);
  int sock = accept(listener, 0, 0);
  close(listener);
  if (sock < 0) return 6;
  int fd = receive_fd(sock);
  alarm(0);
  size_t capacity = (size_t)w * h * 4;
  if (fd < 0 || lseek(fd, 0, SEEK_END) != (off_t)capacity) return 7;
  uint8_t *pixels =
      mmap(0, capacity, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  if (pixels == MAP_FAILED) return 8;
  U id = xcb_generate_id(c);
  if (xcb_request_check(c, xcb_shm_attach_fd_checked(c, id, fd, 0))) return 9;
  XDamageCreate(d, root, 0);  // RawRectangles, coalesced below before capture.
  XSync(d, 0);
  int top = 0, bottom = h;
  int waiting_for_paint = 0;
  struct timespec deadline = {0};
  for (;;) {
    if (top >= bottom && !XPending(d)) {
      struct pollfd fds[2] = {{XConnectionNumber(d), POLLIN, 0},
                              {sock, POLLIN, 0}};
      // The RFB channel only carries a 1x1 cursor update in shared mode.
      // While the viewer is waiting for first paint, recover missed XDamage
      // notifications with a full read. Return to event-only capture afterwards.
      int ready = poll(fds, 2, waiting_for_paint ? 500 : -1);
      if (ready < 0 || fds[1].revents) break;
      if (!ready) { top = 0; bottom = h; }
    }
    if (deadline.tv_sec)
      clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &deadline, 0);
    int pending = XPending(d);
    while (pending-- > 0) {
      DamageEvent event;
      XNextEvent(d, &event);
      if (event.type != base) continue;
      int y = event.area.y, end = y + event.area.h;
      if (y < top) top = y < 0 ? 0 : y;
      if (end > bottom) bottom = end > h ? h : end;
    }
    if (top >= bottom) continue;
    // Match FRAME_BAND_ROWS in Framebuffer.kt.
    top &= ~127;
    bottom = (bottom + 127) & ~127;
    if (bottom > h) bottom = h;
    int lines = bottom - top;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_nsec += 1000000000 / fps;
    if (deadline.tv_nsec >= 1000000000) {
      deadline.tv_sec++;
      deadline.tv_nsec -= 1000000000;
    }
    uint8_t *reply = xcb_shm_get_image_reply(
        c, xcb_shm_get_image(c, root, 0, top, w, lines, ~0u, 2, id, 0), 0);
    if (!reply) return 10;
    free(reply);
    pack(pixels, (size_t)w * lines);
    uint8_t msg[4] = {top >> 8, top, lines >> 8, lines}, ack;
    if (write(sock, msg, sizeof msg) != sizeof msg || read(sock, &ack, 1) != 1)
      break;
    waiting_for_paint = ack == 2;
    top = h;
    bottom = 0;
  }
  return 0;
}
