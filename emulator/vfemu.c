/* vfemu: runs the viewfinder firmware in InfiniEmu and plays the part of the phone.
 *
 *   vfemu -f viewfinder-emu.elf -v frames.gray [-F fps] [-t seconds] [-r KB/s] [-b us] [-q quant]
 *         [-d ms] [-l loss%] [-n] [-m cycles] [-x] [-o out.mp4] [-p prefix]
 *   vfemu -w -f viewfinder-emu.elf [-v frames.gray] [...]      a watch to operate yourself, until the window is closed
 *
 *   vfemu -w -L FD -f viewfinder-emu.elf                      pictures from a real phone; started by demo.py
 *
 * In the window: click = tap, drag = swipe, hold = long press; the grey bar or the space bar = side button.
 * The camera clip plays in a loop and is sent while the Viewfinder app is open. Without -v there is no camera.
 *
 * The CPU, FreeRTOS, display traffic and touch are emulated from the compiled firmware. Bluetooth is not:
 * packets are placed in a mailbox at the chosen speed (-r) and each costs -b microseconds of CPU time.
 * -n turns the flash cache off, -m sets the cost of a cache miss, -x closes and reopens the app and interrupts the stream.
 * Every picture that reaches the emulated display is compared with what the encoder expects. */
#include <getopt.h>
#include <setjmp.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include "fault.h"
#include "pinetime.h"
#ifdef HAVE_SDL
#include <SDL2/SDL.h>
#endif

enum { W = 176, H = 240, LCD = 240, LEFT = (LCD - W) / 2, RING = 6144, PKT = 244, MAXQ = 16, HZ = 64000000 };
#define MS(x) ((uint64_t)((x) * (HZ / 1000.0)))

/* encoder and reference decoder: cpu_test/vfcodec.c */
void *enc_new(int, int, int); void *dec_new(int, int, int);
int enc_frame(void *, const uint8_t *, int key, int q2, uint8_t *);
int dec_frame(void *, const uint8_t *, int n, uint8_t *);

struct stats { uint32_t open, consumed, shown, dropped, lost, overflow, timeouts, free_heap, min_heap, shutter; };
static pinetime_t *pt; static cpu_t *cpu; static NRF52832_t *nrf; static st7789_t *lcd;
static uint32_t a_stats, a_inject;
static uint8_t screen[LCD * LCD * 2];
static size_t a_cur;
static uint32_t *prof; /* cycles per flash halfword, VFEMU_PROFILE=file */

static uint32_t rd32(uint32_t a) { return memory_map_read(cpu_mem(cpu), a); }
static void wr32(uint32_t a, uint32_t v) { memory_map_write(cpu_mem(cpu), a, v, SIZE_WORD); }
static struct stats stats(void) { struct stats s; for (unsigned i = 0; i < sizeof s / 4; i++) ((uint32_t *)&s)[i] = rd32(a_stats + 4 * i); return s; }
static uint64_t now(void) { return nrf52832_get_cycle_counter(nrf); }
static void stuck(void) {
  static int n; if (++n < 1000) return;
  uint32_t sp = cpu_reg_read(cpu, ARM_REG_SP);
  fprintf(stderr, "crash: CPU locked up at %.3f s, pc %08x lr %08x sp %08x CFSR %08x HFSR %08x BFAR %08x task %08x '", now() / (double)HZ, cpu_reg_read(cpu, ARM_REG_PC), cpu_reg_read(cpu, ARM_REG_LR), sp,
          rd32(0xE000ED28), rd32(0xE000ED2C), rd32(0xE000ED38), a_cur ? rd32(a_cur) : 0);
  for (int i = 0; a_cur && i < 12; i++) { uint8_t ch = 0; cpu_mem_read(cpu, rd32(a_cur) + 52 + i, &ch); if (!ch) break; fputc(ch, stderr); }
  fprintf(stderr, "'\nstack:"); for (int i = 0; i < 40; i++) fprintf(stderr, " %08x", rd32(sp + 4 * i)); fprintf(stderr, "\n"); exit(4);
}
static void step(void) {
  uint32_t pc = prof ? cpu_reg_read(cpu, ARM_REG_PC) : 0; int c = pinetime_step(pt);
  if (c == 0) stuck();
  if (prof && pc < NRF52832_FLASH_SIZE) prof[pc / 2] += c;
}
static void run_ms(double ms) { for (uint64_t e = now() + MS(ms); now() < e;) step(); }
static void grab(void) { st7789_read_screen(lcd, screen, LCD, LCD); }
static void to_rgb(uint8_t *o, int pitch) {
  for (int y = 0; y < LCD; y++) for (int x = 0; x < LCD; x++) {
    int v = screen[(y * LCD + x) * 2] << 8 | screen[(y * LCD + x) * 2 + 1]; uint8_t *p = o + y * pitch + x * 3;
    p[0] = (v >> 11) * 255 / 31; p[1] = (v >> 5 & 63) * 255 / 63; p[2] = (v & 31) * 255 / 31; }
}
static void shot(const char *prefix, const char *name) {
  if (!prefix) return;
  char fn[600]; snprintf(fn, sizeof fn, "%s%s.ppm", prefix, name);
  static uint8_t rgb[LCD * LCD * 3]; grab(); to_rgb(rgb, LCD * 3);
  FILE *f = fopen(fn, "wb"); if (!f) { perror(fn); exit(1); }
  fprintf(f, "P6 %d %d 255\n", LCD, LCD); fwrite(rgb, 1, sizeof rgb, f); fclose(f);
}
static void touch(touch_gesture_t g, int x, int y) {
  cst816s_t *t = pinetime_get_cst816s(pt); cst816s_do_touch(t, g, x, y); run_ms(60); cst816s_release_touch(t); run_ms(700);
}
static uint8_t *slurp(const char *fn, size_t *n) {
  FILE *f = fopen(fn, "rb"); if (!f) { perror(fn); exit(1); }
  fseek(f, 0, SEEK_END); *n = ftell(f); rewind(f); uint8_t *d = malloc(*n); if (fread(d, 1, *n, f) != *n) exit(1); fclose(f); return d;
}
static int cmp_d(const void *a, const void *b) { double x = *(double *)a, y = *(double *)b; return (x > y) - (x < y); }

#ifdef HAVE_SDL
/* The window: input is turned into the reports the touch controller would send */
enum { ZOOM = 2, BAR = 20, SWIPE = 30, STILL = 10 };
static struct { int pane; SDL_Window *w; SDL_Renderer *r; SDL_Texture *t; uint64_t real0, emu0, start; FILE *script; double script_ms; char script_line[200];
  struct { int gesture, x, y, down; } q[16]; int qh, qn; uint64_t t_report;
  int touching, x0, y0, x, y, gestured, moved; uint64_t t_down; int button; uint64_t t_button; } ui;
static void ui_report(int g, int down) {
  /* a position nobody has read yet is simply replaced */
  if (ui.qn && down && !g) { int l = (ui.qh + ui.qn - 1) % 16; if (ui.qn > 1 && ui.q[l].down && !ui.q[l].gesture) { ui.q[l].x = ui.x; ui.q[l].y = ui.y; return; } }
  if (ui.qn == 16) return;
  int i = (ui.qh + ui.qn++) % 16; ui.q[i].gesture = g; ui.q[i].x = ui.x; ui.q[i].y = ui.y; ui.q[i].down = down;
}
static int ui_clamp(int v) { return v < 0 ? 0 : v >= LCD ? LCD - 1 : v; }
static void ui_button(int down) { if (down && !ui.button) { ui.button = 1; ui.t_button = now(); pins_set(nrf52832_get_pins(nrf), 13); } else if (!down && ui.button == 1) ui.button = 2; }
static void ui_mouse(int type, int mx, int my) {
  int x = mx / ZOOM - ui.pane, y = my / ZOOM;
  if (type == SDL_MOUSEBUTTONDOWN) {
    if (x >= LCD) { ui_button(1); return; }
    if (x < 0) return;
    ui.touching = 1; ui.gestured = ui.moved = 0; ui.t_down = now(); ui.x0 = ui.x = ui_clamp(x); ui.y0 = ui.y = ui_clamp(y); ui_report(GESTURE_NONE, 1);
  } else if (type == SDL_MOUSEMOTION && ui.touching) {
    ui.x = ui_clamp(x); ui.y = ui_clamp(y); int dx = ui.x - ui.x0, dy = ui.y - ui.y0, g = GESTURE_NONE;
    if (abs(dx) > STILL || abs(dy) > STILL) ui.moved = 1;
    if (!ui.gestured && (abs(dx) >= SWIPE || abs(dy) >= SWIPE)) { ui.gestured = 1; g = abs(dx) > abs(dy) ? dx > 0 ? GESTURE_SLIDERIGHT : GESTURE_SLIDELEFT : dy > 0 ? GESTURE_SLIDEDOWN : GESTURE_SLIDEUP; }
    ui_report(g, 1);
  } else if (type == SDL_MOUSEBUTTONUP) {
    ui_button(0);
    if (ui.touching) { if (!ui.gestured && !ui.moved) ui_report(GESTURE_SINGLETAP, 1); ui_report(GESTURE_NONE, 0); ui.touching = 0; }
  }
}
/* VFEMU_INPUT=file: lines "ms down|move|up X Y", "ms press|release", "ms shot NAME", "ms quit", for testing without a mouse */
static int ui_script(const char *prefix) {
  while (ui.script) {
    if (!ui.script_line[0]) { if (!fgets(ui.script_line, sizeof ui.script_line, ui.script)) { fclose(ui.script); ui.script = 0; return 0; } ui.script_ms = atof(ui.script_line); }
    if ((now() - ui.start) / (HZ / 1000.0) < ui.script_ms) return 0;
    char what[20] = "", arg[100] = ""; int x = 0, y = 0; sscanf(ui.script_line, "%*s %19s %99s", what, arg); sscanf(ui.script_line, "%*s %*s %d %d", &x, &y); ui.script_line[0] = 0;
    SDL_Event e = {0}; uint32_t id = SDL_GetWindowID(ui.w);
    if (!strcmp(what, "quit")) e.type = SDL_QUIT;
    else if (!strcmp(what, "press") || !strcmp(what, "release")) { e.type = *what == 'p' ? SDL_KEYDOWN : SDL_KEYUP; e.key.keysym.sym = SDLK_SPACE; e.key.windowID = id; }
    else if (!strcmp(what, "shot")) { shot(prefix, arg); continue; }
    else if (!strcmp(what, "move")) { e.type = SDL_MOUSEMOTION; e.motion.windowID = id; e.motion.x = (x + ui.pane) * ZOOM; e.motion.y = y * ZOOM; }
    else { e.type = *what == 'd' ? SDL_MOUSEBUTTONDOWN : SDL_MOUSEBUTTONUP; e.button.windowID = id; e.button.button = SDL_BUTTON_LEFT; e.button.x = (x + ui.pane) * ZOOM; e.button.y = y * ZOOM; }
    SDL_PushEvent(&e);
  }
  return 0;
}
static int ui_open(int pane) {
  ui.pane = pane; if (SDL_Init(SDL_INIT_VIDEO)) { fprintf(stderr, "%s\n", SDL_GetError()); return 0; }
  ui.w = SDL_CreateWindow("PineTime", SDL_WINDOWPOS_CENTERED, SDL_WINDOWPOS_CENTERED, (pane + LCD + BAR) * ZOOM, LCD * ZOOM, 0);
  if (ui.w) ui.r = SDL_CreateRenderer(ui.w, -1, 0);
  if (ui.r) ui.t = SDL_CreateTexture(ui.r, SDL_PIXELFORMAT_RGB24, SDL_TEXTUREACCESS_STREAMING, W + 8 + LCD, LCD);
  if (!ui.t) { fprintf(stderr, "%s\n", SDL_GetError()); return 0; }
  ui.real0 = SDL_GetTicks64(); ui.emu0 = ui.start = now();
  if (getenv("VFEMU_INPUT") && !(ui.script = fopen(getenv("VFEMU_INPUT"), "r"))) { perror("VFEMU_INPUT"); return 0; }
  return 1;
}
/* Draws the window and reads its input; false once it has been closed */
static int ui_frame(const uint8_t *canvas, int pictures, const char *prefix) {
  static uint64_t t_title, title_real; static int title_pictures; SDL_Event e; uint64_t t = now(); int go = 1;
  ui_script(prefix);
  while (SDL_PollEvent(&e)) switch (e.type) {
    case SDL_QUIT: go = 0; break;
    case SDL_KEYDOWN: case SDL_KEYUP: if (e.key.keysym.sym == SDLK_SPACE && !e.key.repeat) ui_button(e.type == SDL_KEYDOWN); break;
    case SDL_MOUSEMOTION: ui_mouse(e.type, e.motion.x, e.motion.y); break;
    case SDL_MOUSEBUTTONDOWN: case SDL_MOUSEBUTTONUP: if (e.button.button == SDL_BUTTON_LEFT) ui_mouse(e.type, e.button.x, e.button.y); break; }
  if (ui.touching && !ui.gestured && !ui.moved && t - ui.t_down > MS(800)) { ui.gestured = 1; ui_report(GESTURE_LONGPRESS, 1); }
  if (ui.button == 2 && t - ui.t_button > MS(100)) { ui.button = 0; pins_clear(nrf52832_get_pins(nrf), 13); }

  SDL_SetRenderDrawColor(ui.r, 60, 60, 60, 255); SDL_RenderClear(ui.r);
  SDL_Rect src = {W + 8 - ui.pane, 0, ui.pane + LCD, LCD}, dst = {0, 0, src.w * ZOOM, LCD * ZOOM}, bar = {(ui.pane + LCD + 4) * ZOOM, 95 * ZOOM, 12 * ZOOM, 50 * ZOOM};
  SDL_UpdateTexture(ui.t, 0, canvas, (W + 8 + LCD) * 3); SDL_RenderCopy(ui.r, ui.t, &src, &dst);
  int c = ui.button ? 230 : 150; SDL_SetRenderDrawColor(ui.r, c, c, c, 255); SDL_RenderFillRect(ui.r, &bar); SDL_RenderPresent(ui.r);

  uint64_t real = SDL_GetTicks64(); int64_t ahead = (int64_t)((t - ui.emu0) / (HZ / 1000)) - (int64_t)(real - ui.real0);
  if (t - t_title >= HZ) { /* once a second: how it is doing */
    double secs = (t - t_title) / (double)HZ; char s[120]; int speed = title_real && real > title_real ? secs * 100000 / (real - title_real) + .5 : 100;
    snprintf(s, sizeof s, "PineTime  |  %.1f pictures/s%s", (pictures - title_pictures) / secs, speed < 95 ? "" : "  |  true speed");
    if (speed < 95) snprintf(s + strlen(s), sizeof s - strlen(s), "  |  SLOW: %d%% of true speed", speed);
    SDL_SetWindowTitle(ui.w, s); if (getenv("VFEMU_TRACE")) printf("window %.1f s: %s\n", (t - ui.start) / (double)HZ, s);
    t_title = t; title_real = real; title_pictures = pictures; }
  if (ahead > 0) SDL_Delay(ahead); else if (ahead < -200) { ui.real0 = real; ui.emu0 = t; } /* too slow: do not race to catch up later */
  return go;
}
static void ui_touch(void) { /* the controller reports about every 10 ms; the firmware needs to have seen the previous one */
  if (!ui.qn || now() < ui.t_report) return;
  cst816s_t *c = pinetime_get_cst816s(pt); int i = ui.qh; ui.qh = (ui.qh + 1) % 16; ui.qn--; ui.t_report = now() + MS(30);
  if (ui.q[i].down) cst816s_do_touch(c, ui.q[i].gesture, ui.q[i].x, ui.q[i].y); else cst816s_release_touch(c);
}
#endif
/* the display shows nothing while it sleeps or its light is off */
static int dark(void) { uint32_t p = pins_read_all(nrf52832_get_pins(nrf)), off = 1u << 14 | 1u << 22 | 1u << 23; return st7789_is_sleeping(lcd) || (p & off) == off; }

typedef struct { uint8_t want[W * H * 2]; double captured; int len; } sent_t;
static void expect(sent_t *s, const uint8_t *grey) { for (int i = 0; i < W * H; i++) { int g = grey[i], v = (g >> 3) << 11 | (g >> 2) << 5 | g >> 3; s->want[i * 2] = v >> 8; s->want[i * 2 + 1] = v; } }

int main(int argc, char **argv) {
  const char *fw = 0, *vid = 0, *out = 0, *prefix = 0; double fps = 30, secs = 0, rate = 44.4, burn = 300, delay = 25, loss = 0; int q = 72, nocache = 0, win = 0, reopen = 0, live = -1, c;
  while ((c = getopt(argc, argv, "f:v:F:t:r:b:q:d:l:nm:o:p:wxL:")) != -1) switch (c) {
    case 'f': fw = optarg; break; case 'v': vid = optarg; break; case 'F': fps = atof(optarg); break; case 't': secs = atof(optarg); break;
    case 'r': rate = atof(optarg); break; case 'b': burn = atof(optarg); break; case 'q': q = atoi(optarg); break; case 'd': delay = atof(optarg); break;
    case 'l': loss = atof(optarg); break; case 'n': nocache = 1; break; case 'm': cpu_icache_miss_wait = atoi(optarg); break; case 'o': out = optarg; break; case 'p': prefix = optarg; break; case 'w': win = 1; break; case 'x': reopen = 1; break; case 'L': live = atoi(optarg); break;
    default: return 2; }
  if (!fw || (!vid && !win) || rate <= 0 || (win && reopen) || (live >= 0 && (!win || vid))) { fprintf(stderr, "usage: see the top of vfemu.c\n"); return 2; }
#ifndef HAVE_SDL
  if (win) { fprintf(stderr, "built without SDL2\n"); return 1; }
#endif
  if (secs <= 0) secs = win ? 1e9 : 20;

  size_t n; uint8_t *elf = slurp(fw, &n); program_t *prog = program_new(NRF52832_FLASH_SIZE); program_load(prog, 0, elf, n);
  size_t a, sz; if (!program_find_symbol(prog, "vfStats", &a, &sz)) { fprintf(stderr, "no viewfinder in this firmware\n"); return 1; } a_stats = a;
  if (!program_find_symbol(prog, "vfInject", &a, &sz)) { fprintf(stderr, "firmware was built for a watch, not the emulator\n"); return 1; } a_inject = a;
  uint8_t *video = 0; int frames = 0; if (vid) { video = slurp(vid, &n); frames = n / (W * H); if (!frames) { fprintf(stderr, "%s: no pictures\n", vid); return 1; } }

  pt = pinetime_new(prog); nrf = pinetime_get_nrf52832(pt); cpu = nrf52832_get_cpu(nrf); lcd = pinetime_get_st7789(pt);
  jmp_buf jb; if (setjmp(jb)) { fprintf(stderr, "firmware crashed at pc %08x lr %08x, %.3f s\n", cpu_reg_read(cpu, ARM_REG_PC), cpu_reg_read(cpu, ARM_REG_LR), now() / (double)HZ); return 1; }
  fault_set_jmp(&jb);

  if (win) run_ms(1000); /* far enough for the firmware's variables to be set up */
  else { /* Open the app the way a user does */
  run_ms(3000); shot(prefix, "1-clock");
  touch(GESTURE_SLIDEUP, 120, 120); run_ms(500); shot(prefix, "2-apps");
  touch(GESTURE_SINGLETAP, 40, 50); run_ms(700); shot(prefix, "3-waiting");
  if (!stats().open) { fprintf(stderr, "the Viewfinder app did not open\n"); return 1; } }
  if (nocache) cpu_set_icache(cpu, false);

  FILE *mp4 = 0; if (out) { char cmd[800]; snprintf(cmd, sizeof cmd, "ffmpeg -v error -y -f rawvideo -pix_fmt rgb24 -s %dx%d -r 30 -i - -vf scale=iw*2:ih*2:flags=neighbor -c:v libx264 -crf 18 -pix_fmt yuv420p '%s'", W + 8 + LCD, LCD, out);
    mp4 = popen(cmd, "w"); if (!mp4) return 1; }
#ifdef HAVE_SDL
  if (win && !ui_open(frames ? W + 8 : 0)) return 1;
#endif

  void *enc = enc_new(W, H, 0), *ref = dec_new(W, H, 0);
  static sent_t fifo[MAXQ]; int qh = 0, qn = 0;
  static uint8_t pkt[60000], grey[W * H], canvas[LCD * (W + 8 + LCD) * 3];
  const uint64_t t0 = now(); const uint32_t base = stats().consumed; uint64_t t_sent = t0; uint32_t samples = 0, idle = 0;
  size_t a_idle; if (!program_find_symbol(prog, "pxCurrentTCB", &a_cur, &sz) || !program_find_symbol(prog, "xIdleTaskHandle", &a_idle, &sz)) return 1;
  uint64_t t_live = 0, t_link = t0, t_enc = 0, t_poll = 0, t_video = t0, t_shown = 0; uint32_t bytes = base, credit = base, seen = stats().shown;
  struct { uint64_t at; uint32_t v; } note[64]; int nh = 0, nn = 0; uint32_t noted = base;
  int len = 0, off = 0, have = 0, busy = 0, last_cap = -1, last_key = -1000000, sent = 0, ok = 0, bad = 0, seq = 0, npk = 0, lostpk = 0, sumlen = 0, maxlen = 0, wc = 0, pending = 0; uint32_t pos = 0;
  uint32_t dropped = 0; double *lat = calloc(100000, sizeof *lat), *gap = calloc(100000, sizeof *gap); int nl = 0, ng = 0; uint64_t t_prev = 0; int quit = 0, was_open = 0;
  srand(1);
  if (getenv("VFEMU_PROFILE")) prof = calloc(NRF52832_FLASH_SIZE / 2, 4);
  if (burn > 0) wr32(a_inject + 4, (uint32_t)(burn * 64 / 5));

  int stage = reopen ? 0 : 9, before = 0;
  while (!quit && (now() - t0) / (double)HZ < secs) {
    /* -x: close at 3 s, keep sending, reopen at 5 s, stop sending from 9 to 12.5 s */
    double at = (now() - t0) / (double)HZ;
    if (stage == 0 && at > 3) { stage = 1; pins_t *p = nrf52832_get_pins(nrf); pins_set(p, 13); run_ms(150); pins_clear(p, 13); run_ms(getenv("VFEMU_CLOSE_MS") ? atof(getenv("VFEMU_CLOSE_MS")) : 1500); shot(prefix, "x-closed"); printf("-x closed: %s\n", stats().open ? "NO" : "yes"); }
    if (stage == 1 && at > 5) { stage = 2; touch(GESTURE_SINGLETAP, 40, 50); before = ok; shot(prefix, "x-reopened"); printf("-x reopened: %s\n", stats().open ? "yes" : "NO"); }
    if (getenv("VFEMU_TRACE")) { static double nx; if (at > nx) { nx = at + .5; struct stats q = stats(); printf("trace %.1f open %u consumed %u shown %u dropped %u lost %u over %u to %u | sent-pos %u credit %u busy %d have %d\n", at, q.open, q.consumed, q.shown, q.dropped, q.lost, q.overflow, q.timeouts, bytes, credit, busy, have); } }
    if (stage == 2 && at > 9) { stage = 3; printf("-x correct pictures after reopening: %d\n", ok - before); run_ms(3500); shot(prefix, "x-stopped"); before = ok; }
    if (stage == 3 && at > 15) { stage = 4; printf("-x correct pictures after the pause: %d\n", ok - before); }
    for (int i = 0; i < 64; i++) {
      step();
      /* a new picture is complete once the display has been given its next command */
      if (pending && (int)st7789_get_write_count(lcd) != wc) goto check;
    }
#ifdef HAVE_SDL
    if (win) ui_touch();
#endif
    uint64_t t = now();
    samples++; idle += rd32(a_cur) == rd32(a_idle);
    if (pending && t - t_shown > MS(4)) {
    check:
      t = now(); pending = 0; grab(); int hit = -1;
      for (int k = 0; k < qn && hit < 0; k++) { sent_t *s = &fifo[(qh + k) % MAXQ]; int same = 1;
        for (int y = 0; y < H && same; y++) same = !memcmp(screen + (y * LCD + LEFT) * 2, s->want + y * W * 2, W * 2);
        if (same) hit = k; }
      if (hit >= 0) { if (nl < 100000) lat[nl++] = (t - t0) / (double)HZ - fifo[(qh + hit) % MAXQ].captured; ok++; qh = (qh + hit + 1) % MAXQ; qn -= hit + 1; }
      else { bad++; if (qn) { qh = (qh + 1) % MAXQ; qn--; } }
      if (t_prev && ng < 100000) gap[ng++] = (t - t_prev) / (double)HZ;
      t_prev = t;
    }
    if (t >= t_poll) { t_poll = t + MS(0.1); struct stats s = stats();
      if (s.shown != seen) { seen = s.shown; pending = 1; t_shown = t; wc = st7789_get_write_count(lcd); }
      if (s.consumed != noted && nn < 64) { noted = s.consumed; note[(nh + nn++) % 64].at = t + MS(delay); note[(nh + nn - 1) % 64].v = noted; }
      if (!s.open) qn = 0; else if (win && !was_open) last_key = -1000000; /* the phone starts afresh */
#ifdef HAVE_SDL
      if (win && was_open && !s.open) printf("viewfinder closed %.0f ms after the side button was pressed\n", (t - ui.t_button) / (HZ / 1000.0));
#endif
      was_open = s.open;
      if (s.dropped != dropped) { dropped = s.dropped; last_key = -1000000; } }
    while (nn && note[nh].at <= t) { credit = note[nh].v; nh = (nh + 1) % 64; nn--; }

    /* phone: code the newest camera picture whenever the link and the watch have room */
    if (!have && !busy && frames && (!win || was_open)) {
      if (qn == MAXQ) { qh = (qh + 1) % MAXQ; qn--; }
      int cap = (int)((t - t0) / (double)HZ * fps);
      if (cap != last_cap && ((qn < 2 && bytes - credit + len + len / 8 <= RING) || t - t_sent > MS(500))) {
        int key = (t - t0) / (double)HZ - last_key / 1000.0 >= 1; last_cap = cap;
        len = enc_frame(enc, video + (size_t)(cap % frames) * W * H, key, q, pkt); if (len + 2 > RING) { fprintf(stderr, "frame too large\n"); return 1; }
        if (key) last_key = (int)((t - t0) / (double)HZ * 1000);
        dec_frame(ref, pkt, len, grey); sent_t *s = &fifo[(qh + qn++) % MAXQ]; s->captured = cap / fps; s->len = len;
        expect(s, grey);
        pos = bytes; bytes += len + 2; t_sent = t; sent++; sumlen += len; if (len > maxlen) maxlen = len; off = 0; have = 1; t_enc = t + MS(10); /* phone's own processing, assumed */
      }
    }
    /* -L: each message on the socket is one Bluetooth packet from the phone; the status goes back the same way */
    if (live >= 0 && t >= t_live) {
      t_live = t + MS(0.25); static uint8_t in[300]; static int flen, fgot, fseq = -1, whole;
      struct stats s = stats(); uint8_t st[12] = {s.consumed, s.consumed >> 8, s.consumed >> 16, s.consumed >> 24, s.shown, s.shown >> 8, s.dropped, s.dropped >> 8, s.shutter, s.shutter >> 8, s.shutter >> 16, s.shutter >> 24}; static uint8_t last[12]; static int told;
      if (!told || memcmp(st, last, 12)) { told = 1; memcpy(last, st, 12); if (send(live, st, 12, MSG_DONTWAIT | MSG_NOSIGNAL) < 0) quit = 1; }
      if (busy && rd32(a_inject) == 0) busy = 0;
      ssize_t m = busy ? -1 : recv(live, in, sizeof in, MSG_DONTWAIT);
      if (m == 0) { fprintf(stderr, "the Bluetooth side has ended\n"); quit = 1; }
      if (m > 4 && m <= 248) {
        for (int i = 0; i < m; i++) cpu_mem_write(cpu, a_inject + 12 + i, in[i]);
        wr32(a_inject, m); cpu_exception_set_pending(cpu, ARM_EXC_EXTERNAL(22)); busy = 1; npk++;
        /* put the picture together here too, to know what the display should show */
        int first = in[1] & 1, hdr = first ? 8 : 4, v = in[2] | in[3] << 8; if (first) { flen = v; fgot = 0; whole = 1; } else if (v != fgot || in[0] != (uint8_t)(fseq + 1)) whole = 0;
        fseq = in[0]; if (whole && fgot + m - hdr <= flen && flen <= (int)sizeof pkt) { memcpy(pkt + fgot, in + hdr, m - hdr); fgot += m - hdr; }
        if (whole && fgot == flen && s.open) { whole = 0; sent++; sumlen += flen; if (flen > maxlen) maxlen = flen; dec_frame(ref, pkt, flen, grey);
          if (qn == MAXQ) { qh = (qh + 1) % MAXQ; qn--; } sent_t *e = &fifo[(qh + qn++) % MAXQ]; e->captured = (t - t0) / (double)HZ; expect(e, grey); }
      }
    }
    if (busy && rd32(a_inject) == 0) busy = 0; /* until then the link would hold the packet back */
    if (have && !busy && t >= t_enc && t >= t_link && (off || bytes - credit <= RING || t - t_sent > MS(500))) { /* a frame that does not fit yet waits */
      int hdr = off ? 4 : 8, m = len - off < PKT - hdr ? len - off : PKT - hdr, v = off ? off : len; uint8_t h[8] = {seq++, off == 0, v, v >> 8, pos, pos >> 8, pos >> 16, pos >> 24};
      npk++;
      if (rand() % 10000 < loss * 100) lostpk++;
      else {
        for (int i = 0; i < hdr; i++) cpu_mem_write(cpu, a_inject + 12 + i, h[i]);
        for (int i = 0; i < m; i++) cpu_mem_write(cpu, a_inject + 12 + hdr + i, pkt[off + i]);
        wr32(a_inject, m + hdr); cpu_exception_set_pending(cpu, ARM_EXC_EXTERNAL(22)); busy = 1;
      }
      t_link = (t_link + MS(1) > t ? t_link : t) + (uint64_t)((m + hdr) / (rate * 1000) * HZ);
      off += m; if (off >= len) have = 0;
    }
    if ((mp4 || win) && t >= t_video) {
      t_video += HZ / 30; grab(); int pitch = (W + 8 + LCD) * 3; memset(canvas, 60, sizeof canvas);
      const uint8_t *src = video + (size_t)(frames ? (int)((t - t0) / (double)HZ * fps) % frames : 0) * W * H;
      if (frames) for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) memset(canvas + y * pitch + x * 3, src[y * W + x], 3);
      if (dark()) for (int y = 0; y < LCD; y++) memset(canvas + y * pitch + (W + 8) * 3, 0, LCD * 3); else to_rgb(canvas + (W + 8) * 3, pitch);
      if (mp4) fwrite(canvas, 1, sizeof canvas, mp4);
#ifdef HAVE_SDL
      if (win && !ui_frame(canvas, ok + bad, prefix)) quit = 1;
#endif
    }
  }
  if (mp4) pclose(mp4);
  if (prof) { FILE *f = fopen(getenv("VFEMU_PROFILE"), "wb"); fwrite(prof, 4, NRF52832_FLASH_SIZE / 2, f); fclose(f); prof = 0; }
  shot(prefix, "4-picture");
  double T = (now() - t0) / (double)HZ; struct stats s = stats(); int free_cpu = 100.0 * idle / samples + .5;
  uint32_t nombuf = rd32(a_inject + 8);
  if (win && (!nl || !ng)) return 0;
  if (!nl || !ng) { fprintf(stderr, "no picture reached the display (sent %d)\n", sent); return 1; }
  qsort(lat, nl, sizeof *lat, cmp_d); qsort(gap, ng, sizeof *gap, cmp_d);
  printf("RESULT {\"link_kBps\": %g, \"cpu_us_per_packet\": %g, \"q\": %d, \"icache\": %s, \"seconds\": %.1f, \"fps\": %.2f, \"exact\": %d, \"wrong\": %d, \"dropped\": %u, "
         "\"packets\": %d, \"packets_lost\": %d, \"mean_bytes\": %d, \"max_bytes\": %d, \"delay_ms_median\": %.0f, \"delay_ms_p95\": %.0f, \"gap_ms_p95\": %.0f, \"gap_ms_max\": %.0f, "
         "\"cpu_idle_pct\": %d, \"free_heap\": %u, \"min_heap\": %u, \"overflow\": %u, \"timeouts\": %u, \"no_mbuf\": %u, \"shutter\": %u}\n",
         rate, burn, q, nocache ? "false" : "true", T, (ok + bad) / T, ok, bad, s.dropped, npk, lostpk, sumlen / sent, maxlen, nl ? lat[nl / 2] * 1000 : 0, lat[(int)(nl * .95)] * 1000,
         gap[(int)(ng * .95)] * 1000, gap[ng - 1] * 1000, free_cpu, s.free_heap, s.min_heap, s.overflow, s.timeouts, nombuf, s.shutter);
  if (win) return 0;
  /* leave the app: must give the memory back and not crash */
  uint32_t h0 = s.free_heap; pins_t *pins = nrf52832_get_pins(nrf); pins_set(pins, 13); run_ms(150); pins_clear(pins, 13); run_ms(1500); shot(prefix, "5-closed");
  printf("closed: %s (free heap while open %u)\n", stats().open ? "NO, still open" : "yes", h0);
  return stats().open || (loss == 0 && !reopen && (bad || s.dropped)) || (reopen && stage < 4) || !ok ? 3 : 0;
}
