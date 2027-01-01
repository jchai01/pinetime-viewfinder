package local.viewfinder;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import java.nio.ByteBuffer;

/** Runs while the watch shows the picture: takes the screen (or a test picture), hands it to Link. */
public class Capture extends Service implements Link.Source {
  static final String STOP = "stop", RESULT = "result", TEST = "test";
  static volatile String status = "Stopped", history = ""; static volatile boolean running;
  private HandlerThread thread; private Handler h; private Link link; private MediaProjection projection; private VirtualDisplay display; private ImageReader reader;
  private Notification.Builder note; private Image latest; private boolean test; private int w, height; private byte[] screen; private byte[] pattern; private final Preview preview = new Preview();

  @Override public IBinder onBind(Intent i) { return null; }

  @Override public int onStartCommand(Intent i, int flags, int id) {
    if (i == null || STOP.equals(i.getAction())) { stopSelf(); return START_NOT_STICKY; }
    if (running) return START_NOT_STICKY;
    running = true; test = i.getBooleanExtra(TEST, false); status = "Starting"; history = "";
    NotificationManager m = getSystemService(NotificationManager.class);
    m.createNotificationChannel(new NotificationChannel("v", "Viewfinder", NotificationManager.IMPORTANCE_LOW));
    note = new Notification.Builder(this, "v").setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Watch viewfinder").setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, Main.class), PendingIntent.FLAG_IMMUTABLE))
        .addAction(new Notification.Action.Builder(null, "Stop", PendingIntent.getService(this, 1, new Intent(this, Capture.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build());
    startForeground(1, note.build(), test ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
    thread = new HandlerThread("viewfinder", android.os.Process.THREAD_PRIORITY_DISPLAY); thread.start(); h = new Handler(thread.getLooper());
    link = new Link(this, h, this, new Link.Listener() {
      @Override public void status(String s) { status = s; m.notify(1, note.setContentText(s).build()); }
      @Override public void ended(String s) { android.util.Log.i("VIEWFINDER", "ended, " + s); remember(s); }
    });
    if (test) makePattern(); else if (!startCapture(i.getParcelableExtra(RESULT, Intent.class))) { stopSelf(); return START_NOT_STICKY; }
    link.open();
    return START_NOT_STICKY;
  }

  /** keeps the last few events for the start screen */
  private static void remember(String s) { String all = history + "\n" + s; history = all.split("\n").length <= 9 ? all : all.substring(all.indexOf('\n', 1)); }

  private boolean startCapture(Intent consent) {
    projection = consent == null ? null : getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK, consent);
    if (projection == null) return false;
    projection.registerCallback(new MediaProjection.Callback() { @Override public void onStop() { stopSelf(); } }, h);
    android.graphics.Rect r = getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
    // The system shrinks the screen for us; this is still twice what the watch shows
    w = 360; height = Math.round(360f * Math.max(r.width(), r.height()) / Math.min(r.width(), r.height()));
    screen = new byte[w * height];
    reader = ImageReader.newInstance(w, height, PixelFormat.RGBA_8888, 3);
    reader.setOnImageAvailableListener(x -> { Image n = x.acquireLatestImage(); if (n != null) { if (latest != null) latest.close(); latest = n; link.pump(); } }, h);
    display = projection.createVirtualDisplay("viewfinder", w, height, DisplayMetrics.DENSITY_MEDIUM, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, h);
    return true;
  }

  private boolean once;
  @Override public long next(byte[] grey, boolean again) {
    if (test) return testPicture(grey);
    if (latest != null) {
      Image.Plane p = latest.getPlanes()[0]; ByteBuffer b = p.getBuffer(); int row = p.getRowStride(), px = p.getPixelStride(); byte[] line = new byte[w * px];
      for (int y = 0; y < height; y++) {
        b.position(y * row); b.get(line, 0, w * px);
        for (int x = 0, i = 0; x < w; x++, i += px) screen[y * w + x] = (byte) ((line[i] & 255) * 77 + (line[i + 1] & 255) * 150 + (line[i + 2] & 255) * 29 >> 8);
      }
      long at = latest.getTimestamp(); latest.close(); latest = null; once = true;
      int t = preview.top, e = preview.bottom; preview.find(screen, w, height);
      if (t != preview.top || e != preview.bottom) android.util.Log.i("VIEWFINDER", "preview rows " + preview.top + " to " + preview.bottom + " of " + height);
      preview.shrink(screen, w, grey);
      return at;
    }
    if (!again || !once) return 0;
    preview.shrink(screen, w, grey);           // nothing moved: repeat, so the watch knows the phone is still there
    return System.nanoTime();
  }

  /* Test without a camera: textured scenery sliding sideways, about as hard to code as a real picture */
  private void makePattern() {
    pattern = new byte[512 * Encoder.H]; java.util.Random r = new java.util.Random(1); float[] v = new float[512 * Encoder.H];
    for (int s = 64, a = 90; s >= 2; s /= 2, a = a * 4 / 5) {
      int gw = 512 / s, gh = Encoder.H / s + 2; float[] g = new float[gw * gh]; for (int i = 0; i < g.length; i++) g[i] = (r.nextFloat() - 0.5f) * 2 * a;
      for (int y = 0; y < Encoder.H; y++) for (int x = 0; x < 512; x++) {
        int gx = x / s, gy = y / s; float fx = x % s / (float) s, fy = y % s / (float) s;
        v[y * 512 + x] += (g[gy * gw + gx] * (1 - fx) + g[gy * gw + (gx + 1) % gw] * fx) * (1 - fy) + (g[(gy + 1) * gw + gx] * (1 - fx) + g[(gy + 1) * gw + (gx + 1) % gw] * fx) * fy; } }
    for (int i = 0; i < v.length; i++) pattern[i] = (byte) Math.max(0, Math.min(255, 120 + v[i]));
  }
  private long testPicture(byte[] grey) {
    long now = System.nanoTime(); int shift = (int) (now / 20000000 % 512), bar = (int) (now / 10000000 % Encoder.H);
    for (int y = 0; y < Encoder.H; y++) for (int x = 0; x < Encoder.W; x++) grey[y * Encoder.W + x] = Math.abs(y - bar) < 3 ? -1 : pattern[y * 512 + (x + shift) % 512];
    return now;
  }

  @Override public void shutter() { shutter(3); }
  private void shutter(int tries) {
    String wrong = test ? "Shutter tapped on the watch" : Shutter.press();
    // the camera may still be opening or saving the photo before this one
    if (!test && wrong != null && Shutter.enabled() && tries > 1) { h.postDelayed(() -> { if (running) shutter(tries - 1); }, 300); return; }
    if (!test && wrong != null) remember("Photo: " + wrong + Shutter.seen.replace('\n', ' '));
    if (test) android.util.Log.i("VIEWFINDER", wrong);
    if (wrong != null) new Handler(Looper.getMainLooper()).post(() -> android.widget.Toast.makeText(this, wrong, android.widget.Toast.LENGTH_LONG).show());
  }

  @Override public void onDestroy() {
    running = false; status = "Stopped";
    if (link != null) link.close();
    if (display != null) display.release();
    if (projection != null) projection.stop();
    if (h != null) h.post(() -> { if (latest != null) latest.close(); if (reader != null) reader.close(); thread.quitSafely(); });
    super.onDestroy();
  }
}
