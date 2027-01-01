package local.viewfinder;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.provider.MediaStore;
import android.util.Log;
import android.view.accessibility.*;
import java.util.*;

/** Presses the camera app's own shutter button when the watch asks. Android has no other way for one app to operate another;
 *  sending a volume key is reserved for the system. The user switches this on in the accessibility settings. */
public class Shutter extends AccessibilityService {
  private static volatile Shutter on;
  /** what was on the screen when no button was found: app and names of its buttons, never any text */
  static volatile String seen = "";
  static boolean enabled() { return on != null; }

  @Override protected void onServiceConnected() { on = this; }
  @Override public void onDestroy() { on = null; super.onDestroy(); }
  @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
  @Override public void onInterrupt() { }

  /** null if the photo was asked for, otherwise what went wrong */
  static String press() {
    Shutter s = on; seen = "";
    if (s == null) return "Tap \"Allow photos from the watch\" first";
    String r = s.tryAll(); Log.i("VIEWFINDER", "shutter: " + (r == null ? "pressed" : r + seen));
    return r;
  }

  private String tryAll() {
    Set<String> cameras = new HashSet<>();
    for (ResolveInfo i : getPackageManager().queryIntentActivities(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), 0)) cameras.add(i.activityInfo.packageName);
    // the window in use first, then the others: with a message or panel in front, the camera is not the one in use
    List<AccessibilityNodeInfo> roots = new ArrayList<>(); roots.add(getRootInActiveWindow());
    for (AccessibilityWindowInfo w : getWindows()) roots.add(w.getRoot());
    StringBuilder log = new StringBuilder(); boolean camera = false;
    for (AccessibilityNodeInfo root : roots) {
      String app = root == null ? "" : String.valueOf(root.getPackageName());
      if (root == null || app.equals(getPackageName())) continue;
      List<AccessibilityNodeInfo> nodes = new ArrayList<>(); List<Finder.Button> buttons = new ArrayList<>(); collect(root, nodes, buttons);
      Rect screen = getSystemService(android.view.WindowManager.class).getMaximumWindowMetrics().getBounds(); boolean known = cameras.contains(app);
      int at = Finder.pick(buttons, screen.width(), screen.height(), known);
      if (at >= 0) return nodes.get(at).performAction(AccessibilityNodeInfo.ACTION_CLICK) ? null : "The camera did not take the photo";
      if (!known) continue;
      camera = true; log.append("\n").append(app).append(":");
      for (Finder.Button b : buttons) log.append(" ").append(b.id.isEmpty() ? "?" : b.id).append("@").append(b.left).append(",").append(b.top).append(",").append(b.width()).append("x").append(b.height());
    }
    seen = log.toString();
    return camera ? "No shutter button found in the camera app" : "The camera app is not on the phone's screen";
  }

  private static void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> nodes, List<Finder.Button> buttons) {
    if (n.isClickable() && n.isEnabled() && n.isVisibleToUser()) {
      Rect r = new Rect(); n.getBoundsInScreen(r); CharSequence label = n.getContentDescription(); nodes.add(n);
      buttons.add(new Finder.Button(n.getViewIdResourceName(), label == null ? null : label.toString(), r.left, r.top, r.right, r.bottom));
    }
    for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) collect(c, nodes, buttons); }
  }
}
