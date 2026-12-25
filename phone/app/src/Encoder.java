package local.viewfinder;

/** Grey picture encoder, a Java version of the intra part of cpu_test/vfcodec.c: 8x8 blocks, four predictions,
 *  integer DCT, adaptive range coder. The watch keeps its statistics from picture to picture until a key picture. */
final class Encoder {
  static final int W = 176, H = 240;                  // VF_WIDTH, VF_HEIGHT in the watch's vfdecoder.h
  private static final int MODE = 4, CBF = 8, SIG = 12, LAST = 36, GT = 44, NCTX = 96;
  private static final int[] ZZ = {0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,12,19,26,33,40,48,41,34,27,20,13,6,7,14,21,28,
      35,42,49,56,57,50,43,36,29,22,15,23,30,37,44,51,58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63};
  private static final int[] BUCKET = new int[64];
  private static final float[] L2 = new float[4097];
  private static final int[] T = {64,64,64,64,64,64,64,64, 89,75,50,18,-18,-50,-75,-89, 83,36,-36,-83,-83,-36,36,83,
      75,-18,-89,-50,50,89,18,-75, 64,-64,-64,64,64,-64,-64,64, 50,-89,18,75,-75,-18,89,-50, 36,-83,83,-36,-36,83,-83,36,
      18,-50,75,-89,89,-75,50,-18};
  static {
    int[] from = {0, 1, 3, 6, 10, 15, 21, 36, 64};
    for (int b = 0; b < 8; b++) for (int i = from[b]; i < from[b + 1]; i++) BUCKET[i] = b;
    for (int i = 1; i <= 4096; i++) L2[i] = (float) (-Math.log(i / 4096.0) / Math.log(2));
    L2[0] = 12;
  }

  final int[] rec = new int[W * H];                   // what the watch will show
  private final int[] ctx = new int[NCTX];
  private int step;
  // range coder
  private long low; private long range; private int cache; private long pending; private byte[] out; private int n;
  // work space
  private final int[] pred = new int[64], levels = new int[64], bestLevels = new int[64], coef = new int[64], tmp = new int[64],
      test = new int[64], best = new int[64], source = new int[64];
  private final float[] ft = new float[64];
  private float bits;

  /** Codes a picture of W x H bytes; returns the length. q is 1 to 127, larger is coarser. */
  int encode(byte[] src, boolean key, int q, byte[] o) {
    step = q * 2; o[0] = (byte) ((key ? 128 : 0) | q);
    out = o; n = 0; low = 0; range = 0xffffffffL; cache = 0; pending = 1;
    if (key) java.util.Arrays.fill(ctx, 2048 << 4);
    boolean[] above = new boolean[W / 8];
    float qs = step / 4f, lambda = 0.14f * qs * qs;
    for (int y = 0; y < H; y += 8) {
      boolean left = false;
      for (int x = 0; x < W; x += 8) {
        int nb = (left ? 1 : 0) + (above[x >> 3] ? 1 : 0), mode = 0, last = -1;
        for (int j = 0; j < 8; j++) for (int i = 0; i < 8; i++) source[j * 8 + i] = src[(y + j) * W + x + i] & 255;
        float bestCost = Float.MAX_VALUE;
        for (int m = 0; m < 4; m++) {
          predict(x, y, m);
          int l = quantise();
          float head = cost(MODE, m >> 1) + cost(MODE + 1 + (m >> 1), m & 1);
          float c = distance(pred) + lambda * (head + cost(CBF + nb, 0));
          if (c < bestCost) { bestCost = c; mode = m; last = -1; System.arraycopy(pred, 0, best, 0, 64); }
          if (l >= 0) {
            reconstruct(levels, l);
            c = distance(test) + lambda * (head + cost(CBF + nb, 1) + bits);
            if (c < bestCost) { bestCost = c; mode = m; last = l; System.arraycopy(test, 0, best, 0, 64); System.arraycopy(levels, 0, bestLevels, 0, 64); }
          }
        }
        put(MODE, mode >> 1); put(MODE + 1 + (mode >> 1), mode & 1); put(CBF + nb, last >= 0 ? 1 : 0);
        int p1 = 0, p2 = 0, g = 0;
        for (int i = 0; i <= last; i++) {
          int l = bestLevels[ZZ[i]], v = Math.abs(l), s = v > 0 ? 1 : 0;
          put(SIG + BUCKET[i] * 3 + p1 + p2, s); p2 = p1; p1 = s;
          if (s == 1) {
            putMagnitude(GT + g * 8, v - 1); if (v > 1) g = 1;
            putRaw(l < 0 ? 1 : 0);
            if (i < 63) put(LAST + BUCKET[i], i == last ? 1 : 0);
          }
        }
        for (int j = 0; j < 8; j++) System.arraycopy(best, j * 8, rec, (y + j) * W + x, 8);
        left = above[x >> 3] = last >= 0;
      }
    }
    for (int i = 0; i < 5; i++) shiftLow();
    while (n > 1 && out[n - 1] == 0) n--;              // the watch reads zeros past the end
    return n;
  }

  private void predict(int x, int y, int m) {
    boolean up = y > 0, left = x > 0;
    int at = y * W + x;
    if (!up && m != 2) m = m == 0 ? 0 : left ? 2 : 0;
    if (m == 0) {
      int a = 0;
      if (up) for (int i = 0; i < 8; i++) a += rec[at - W + i];
      if (left) for (int j = 0; j < 8; j++) a += rec[at + j * W - 1];
      a = up && left ? (a + 8) >> 4 : up || left ? (a + 4) >> 3 : 128;
      java.util.Arrays.fill(pred, a);
      return;
    }
    int corner = up && left ? rec[at - W - 1] : 128;
    for (int j = 0; j < 8; j++) {
      int l = left ? rec[at + j * W - 1] : 128;
      for (int i = 0; i < 8; i++) pred[j * 8 + i] = m == 1 ? rec[at - W + i] : m == 2 ? l : clip(rec[at - W + i] + l - corner);
    }
  }

  /** Fills levels and bits for source - pred; returns the last used position or -1 */
  private int quantise() {
    for (int j = 0; j < 64; j += 8) {
      int d0 = source[j] - pred[j], d1 = source[j + 1] - pred[j + 1], d2 = source[j + 2] - pred[j + 2], d3 = source[j + 3] - pred[j + 3];
      int d4 = source[j + 4] - pred[j + 4], d5 = source[j + 5] - pred[j + 5], d6 = source[j + 6] - pred[j + 6], d7 = source[j + 7] - pred[j + 7];
      for (int u = 0; u < 64; u += 8) tmp[j + (u >> 3)] = T[u] * d0 + T[u + 1] * d1 + T[u + 2] * d2 + T[u + 3] * d3 + T[u + 4] * d4 + T[u + 5] * d5 + T[u + 6] * d6 + T[u + 7] * d7;
    }
    float scale = 4f / 32768 / step;
    for (int v = 0; v < 64; v += 8) for (int u = 0; u < 8; u++) {
      int a = T[v] * tmp[u] + T[v + 1] * tmp[8 + u] + T[v + 2] * tmp[16 + u] + T[v + 3] * tmp[24 + u] + T[v + 4] * tmp[32 + u] + T[v + 5] * tmp[40 + u] + T[v + 6] * tmp[48 + u] + T[v + 7] * tmp[56 + u];
      int l = (int) (Math.abs(a) * scale + 0.36f);
      levels[v + u] = a < 0 ? -l : l;
    }
    int last = 63;
    while (last >= 0 && levels[ZZ[last]] == 0) last--;
    float r = 0; int p1 = 0, p2 = 0, g = 0;
    for (int i = 0; i <= last; i++) {
      int v = Math.abs(levels[ZZ[i]]), s = v > 0 ? 1 : 0;
      r += cost(SIG + BUCKET[i] * 3 + p1 + p2, s); p2 = p1; p1 = s;
      if (s == 1) { r += 1 + magnitudeCost(GT + g * 8, v - 1); if (v > 1) g = 1; if (i < 63) r += cost(LAST + BUCKET[i], i == last ? 1 : 0); }
    }
    bits = r;
    return last;
  }

  /** test = pred + the coded difference, exactly as the watch computes it */
  private void reconstruct(int[] lv, int last) {
    for (int i = 0; i < 64; i++) coef[i] = Math.max(-32768, Math.min(32767, lv[i] * step));
    if (last == 0) { int d = (coef[0] + 16) >> 5; for (int i = 0; i < 64; i++) test[i] = clip(pred[i] + d); return; }
    for (int c = 0; c < 8; c++) idct(coef, c, 8, tmp, c, 8, 64, 7);
    for (int j = 0; j < 64; j += 8) { idct(tmp, j, 1, test, j, 1, 512, 10); for (int i = j; i < j + 8; i++) test[i] = clip(pred[i] + test[i]); }
  }
  private static void idct(int[] s, int a, int st, int[] o, int b, int ot, int round, int shift) {
    int s0 = s[a], s1 = s[a + st], s2 = s[a + 2 * st], s3 = s[a + 3 * st], s4 = s[a + 4 * st], s5 = s[a + 5 * st], s6 = s[a + 6 * st], s7 = s[a + 7 * st];
    int e0 = 64 * (s0 + s4), e1 = 64 * (s0 - s4), e2 = 83 * s2 + 36 * s6, e3 = 36 * s2 - 83 * s6;
    int p = e0 + e2 + round, q = e1 + e3 + round, r = e1 - e3 + round, t = e0 - e2 + round;
    int o0 = 89 * s1 + 75 * s3 + 50 * s5 + 18 * s7, o1 = 75 * s1 - 18 * s3 - 89 * s5 - 50 * s7;
    int o2 = 50 * s1 - 89 * s3 + 18 * s5 + 75 * s7, o3 = 18 * s1 - 50 * s3 + 75 * s5 - 89 * s7;
    o[b] = (p + o0) >> shift; o[b + 7 * ot] = (p - o0) >> shift; o[b + ot] = (q + o1) >> shift; o[b + 6 * ot] = (q - o1) >> shift;
    o[b + 2 * ot] = (r + o2) >> shift; o[b + 5 * ot] = (r - o2) >> shift; o[b + 3 * ot] = (t + o3) >> shift; o[b + 4 * ot] = (t - o3) >> shift;
  }
  private static int clip(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }
  private int distance(int[] p) { int a = 0; for (int i = 0; i < 64; i++) { int d = source[i] - p[i]; a += d * d; } return a; }

  private float cost(int c, int bit) { int p = ctx[c] >> 4; return bit == 1 ? L2[4096 - p] : L2[p]; }
  private float magnitudeCost(int c, int v) {
    float r = 0;
    for (int i = 0; i < 14; i++) { int b = v > i ? 1 : 0; r += cost(c + Math.min(i, 7), b); if (b == 0) return r; }
    return r + 2 * (31 - Integer.numberOfLeadingZeros(v - 12)) + 2;
  }

  private void shiftLow() {
    if ((low & 0xffffffffL) < 0xff000000L || low >> 32 != 0) {
      int c = cache;
      do { if (n > 0) out[n] = (byte) (c + (low >> 32)); n++; /* the first byte is always 0 and would fall on the header: left out */ c = 0xff; } while (--pending != 0);
      cache = (int) (low >> 24) & 255;
    }
    pending++;
    low = (low & 0xffffffL) << 8;
  }
  private void put(int c, int bit) {
    int s = ctx[c], k = s & 15, p = s >> 4, r = k < 4 ? k + 1 : 5;
    long b = (range >>> 12) * p;
    if (bit == 0) { range = b; p += (4096 - p) >> r; } else { low += b; range -= b; p -= p >> r; }
    p = Math.max(32, Math.min(4064, p)); if (k < 4) k++;
    ctx[c] = p << 4 | k;
    while (range < 1 << 24) { range = range << 8 & 0xffffffffL; shiftLow(); }
  }
  private void putRaw(int bit) { range >>>= 1; if (bit == 1) low += range; while (range < 1 << 24) { range = range << 8 & 0xffffffffL; shiftLow(); } }
  private void putMagnitude(int c, int v) {
    for (int i = 0; i < 14; i++) { int b = v > i ? 1 : 0; put(c + Math.min(i, 7), b); if (b == 0) return; }
    v -= 14; int k = 0; while (v >= (1 << k + 1) - 1) k++;
    for (int i = 0; i < k; i++) putRaw(1);
    if (k < 12) putRaw(0);
    v -= (1 << k) - 1;
    for (int i = k - 1; i >= 0; i--) putRaw(v >> i & 1);
  }
}
