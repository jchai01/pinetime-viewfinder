package local.viewfinder;

/** Finds the camera preview in a picture of the phone's screen and shrinks it to the watch's size.
 *  Camera apps put a full-width preview between plain black areas, so the preview is where most of a row is not black. */
final class Preview {
  static final int KEEP = 8;               // pictures in a row that must agree before the crop moves
  int top, bottom;                         // current crop, rows [top, bottom)
  boolean found;
  private int candTop, candBottom, agree;

  /** grey: w x h, 8 bit */
  void find(byte[] grey, int w, int h) {
    if (bottom == 0) bottom = h;
    int t = -1, b = -1, gap = 0, bestT = 0, bestB = 0;
    for (int y = 0; y <= h; y++) {
      boolean full = false;
      if (y < h) { int n = 0; for (int x = 2; x < w; x += 4) if ((grey[y * w + x] & 255) >= 2) n++; full = n * 4 >= w * 0.6; }
      if (full) { if (t < 0) t = y; b = y + 1; gap = 0; }
      else if (t >= 0 && (++gap > h / 12 || y == h)) { if (b - t > bestB - bestT) { bestT = t; bestB = b; } t = -1; gap = 0; }
    }
    // Only shapes a camera uses. In the dark the preview can be black too: then the last crop stays.
    float shape = (bestB - bestT) / (float) w;
    boolean ok = near(shape, 4 / 3f) || near(shape, 16 / 9f) || near(shape, 1);
    if (!ok) { agree = 0; return; }
    if (Math.abs(bestT - candTop) <= 1 && Math.abs(bestB - candBottom) <= 1) agree++; else { agree = 0; candTop = bestT; candBottom = bestB; }
    if (agree >= KEEP || !found) { top = candTop; bottom = candBottom; found = true; }
  }
  private static boolean near(float a, float b) { return Math.abs(a / b - 1) < 0.03f; }

  /** Averages the crop down into W x H; other shapes than 3:4 get black borders. */
  void shrink(byte[] grey, int w, byte[] out) {
    final int W = Encoder.W, H = Encoder.H;
    int ch = bottom - top; float scale = Math.min(W / (float) w, H / (float) ch);
    int dw = Math.min(W, Math.round(w * scale)), dh = Math.min(H, Math.round(ch * scale));
    if (dw > W * 0.95f) dw = W;            // a 3:4 picture would be 180 wide: squeezed by 2 % rather than cut
    if (dh > H * 0.95f) dh = H;
    int x0 = (W - dw) / 2, y0 = (H - dh) / 2;
    java.util.Arrays.fill(out, (byte) 0);
    float fx = w / (float) dw, fy = ch / (float) dh;
    for (int y = 0; y < dh; y++) for (int x = 0; x < dw; x++) {
      float ya = top + y * fy, yb = ya + fy, xa = x * fx, xb = xa + fx, sum = 0, area = 0;
      for (int j = (int) ya; j < yb && j < bottom; j++) {
        float wy = Math.min(yb, j + 1) - Math.max(ya, j);
        for (int i = (int) xa; i < xb && i < w; i++) { float a = wy * (Math.min(xb, i + 1) - Math.max(xa, i)); sum += a * (grey[j * w + i] & 255); area += a; }
      }
      out[(y0 + y) * W + x0 + x] = (byte) (sum / area + 0.5f);
    }
  }
}
