package local.viewfinder;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.*;

/** Presses the camera app's own shutter button when the watch asks. Android has no other way for one app to operate another;
 *  sending a volume key is reserved for the system. The user switches this on in the accessibility settings. */
public class Shutter extends AccessibilityService {
  private static volatile Shutter on;
  static boolean enabled() { return on != null; }

  @Override protected void onServiceConnected() { on = this; }
  @Override public void onDestroy() { on = null; super.onDestroy(); }
  @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
  @Override public void onInterrupt() { }

  /** null if the photo was asked for, otherwise what went wrong */
  static String press() {
    Shutter s = on;
    if (s == null) return "Tap \"Allow photos from the watch\" first";
    AccessibilityNodeInfo root = s.getRootInActiveWindow(), b = root == null ? null : find(root);
    String r = b == null ? "No shutter button on the screen" : b.performAction(AccessibilityNodeInfo.ACTION_CLICK) ? null : "The camera did not take the photo";
    Log.i("VIEWFINDER", "shutter: " + (r == null ? "pressed " + b.getViewIdResourceName() : r));
    return r;
  }
  private static AccessibilityNodeInfo find(AccessibilityNodeInfo n) {
    String id = n.getViewIdResourceName();
    if (id != null && id.endsWith(":id/shutter_button") && n.isClickable() && n.isEnabled() && n.isVisibleToUser()) return n;      // Pixel Camera
    for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i), f = c == null ? null : find(c); if (f != null) return f; }
    return null;
  }
}
