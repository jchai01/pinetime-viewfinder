package local.viewfinder;
/** Finds made-up camera previews between black areas on a 360x800 screen. */
class PreviewTest {
  public static void main(String[] a) {
    int w = 360, h = 800, bad = 0; java.util.Random r = new java.util.Random(1);
    for (int[] c : new int[][] {{59, 480}, {100, 480}, {60, 640}, {150, 360}}) for (int bright : new int[] {40, 220}) {   // top, height; 3:4, 9:16, 1:1
      Preview p = new Preview(); byte[] s = new byte[w * h];
      for (int f = 0; f < 20; f++) { java.util.Arrays.fill(s, (byte) 0); for (int i = c[0] * w; i < (c[0] + c[1]) * w; i++) s[i] = (byte) (bright + r.nextInt(30)); p.find(s, w, h); }
      boolean ok = p.found && Math.abs(p.top - c[0]) <= 3 && Math.abs(p.bottom - (c[0] + c[1])) <= 3; if (!ok) bad++;
      System.out.println((ok ? "ok  " : "FAILED  ") + "preview at rows " + c[0] + " to " + (c[0] + c[1]) + ", found " + p.top + " to " + p.bottom);
    }
    System.exit(bad == 0 ? 0 : 1);
  }
}
