package local.viewfinder;

import android.app.Activity;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.*;
import android.provider.MediaStore;
import android.widget.*;

/** Start screen. Also:  adb shell am start -n local.viewfinder/.Main --ez test true */
public class Main extends Activity {
  private static final String[] PERMISSIONS = {"android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT", "android.permission.POST_NOTIFICATIONS"};
  private final Handler h = new Handler(Looper.getMainLooper());
  private TextView text; private Button photos; private boolean test;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    try { setTitle(getTitle() + " " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName); } catch (PackageManager.NameNotFoundException e) { /* own package, always there */ }
    LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(48, 160, 48, 48);
    TextView help = new TextView(this); help.setTextSize(16);
    help.setText("Shows your camera app on a PineTime.\n\n1. Open the Viewfinder app on the watch.\n2. Tap Start and allow screen sharing. Android asks every time. Choose the camera app only, "
        + "so that nothing else on the screen is sent.\n3. The camera opens. Prop up the phone and look at the watch.\n4. To take a photo, tap the white button on the watch. This has to be allowed once, below.\n\nThe picture goes to the watch only and is not saved.");
    l.addView(help);
    button(l, "Start", () -> begin(false)); button(l, "Test without the camera", () -> begin(true)); button(l, "Stop", () -> stopService(new Intent(this, Capture.class)));
    photos = new Button(this); photos.setOnClickListener(v -> startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))); l.addView(photos);
    text = new TextView(this); text.setTextSize(18); text.setTextIsSelectable(true); text.setPadding(0, 40, 0, 0); l.addView(text);
    ScrollView all = new ScrollView(this); all.addView(l); setContentView(all); onNewIntent(getIntent());
  }
  private void button(LinearLayout l, String s, Runnable r) { Button b = new Button(this); b.setText(s); b.setOnClickListener(v -> r.run()); l.addView(b); }
  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); if (i.getBooleanExtra("test", false)) { i.removeExtra("test"); begin(true); } }
  @Override protected void onResume() { super.onResume(); show.run(); }
  @Override protected void onPause() { super.onPause(); h.removeCallbacks(show); }
  private final Runnable show = new Runnable() { @Override public void run() { String s = Capture.status + (Capture.history.isEmpty() ? "" : "\n\nEarlier:" + Capture.history); if (!s.contentEquals(text.getText())) text.setText(s); photos.setText(Shutter.enabled() ? "Photos from the watch: allowed" : "Allow photos from the watch"); h.postDelayed(this, 500); } };

  private void begin(boolean t) {
    test = t;
    for (int i = 0; i < 2; i++) if (checkSelfPermission(PERMISSIONS[i]) != PackageManager.PERMISSION_GRANTED) { requestPermissions(PERMISSIONS, 1); return; }
    BluetoothAdapter a = getSystemService(BluetoothManager.class).getAdapter();
    if (a == null) { Toast.makeText(this, "No Bluetooth", Toast.LENGTH_LONG).show(); return; }
    if (!a.isEnabled()) { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 1); return; }
    if (t) startForegroundService(new Intent(this, Capture.class).putExtra(Capture.TEST, true));
    else startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), 2);
  }
  @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) {
    if (r.length > 1 && r[0] == PackageManager.PERMISSION_GRANTED && r[1] == PackageManager.PERMISSION_GRANTED) begin(test);
    else Toast.makeText(this, "Nearby devices permission is needed to reach the watch", Toast.LENGTH_LONG).show();
  }
  @Override protected void onActivityResult(int request, int result, Intent d) {
    if (result != RESULT_OK) return;
    if (request == 1) { begin(test); return; }
    startForegroundService(new Intent(this, Capture.class).putExtra(Capture.RESULT, d));
    startActivity(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA));
  }
}
