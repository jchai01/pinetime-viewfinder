package local.viewfinder;

import java.util.*;

/** Picks the shutter button among the buttons of a camera app. Plain Java, so that it can be tested on a PC. */
final class Finder {
  static final class Button {
    final String id, label; final int left, top, right, bottom;
    Button(String id, String label, int left, int top, int right, int bottom) { this.id = id == null ? "" : id.substring(id.lastIndexOf('/') + 1); this.label = label == null ? "" : label; this.left = left; this.top = top; this.right = right; this.bottom = bottom; }
    int width() { return right - left; }
    int height() { return bottom - top; }
  }

  /** position in the list, or -1. By name, then by label (English), then by place: the biggest round button, low in the middle.
   *  The last two are guesses, so they are only used if the app is known to be a camera. */
  static int pick(List<Button> all, int width, int height, boolean camera) {
    for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals("shutter_button")) return i;
    if (!camera) return -1;
    for (int i = 0; i < all.size(); i++) if (all.get(i).id.toLowerCase(Locale.ROOT).matches("(.*_)?(shutter|capture)(_?(button|btn))?")) return i;
    for (int i = 0; i < all.size(); i++) if (all.get(i).label.toLowerCase(Locale.ROOT).matches("(take (a )?(photo|picture|selfie)|shutter( button)?|capture( button)?)")) return i;
    int best = -1, across = Math.min(width, height);
    for (int i = 0; i < all.size(); i++) {
      Button b = all.get(i); int w = b.width(), h = b.height();
      boolean round = w * 5 >= h * 4 && h * 5 >= w * 4, big = w * 100 >= across * 15 && w * 100 <= across * 40;
      // the camera controls are at the bottom, or at the right if the phone is held sideways
      boolean middle = width <= height ? Math.abs(b.left + b.right - width) * 100 <= width * 10 && b.top + b.bottom >= height * 11 / 10
          : Math.abs(b.top + b.bottom - height) * 100 <= height * 10 && (b.left + b.right >= width * 11 / 10 || b.left + b.right <= width * 9 / 10);
      if (round && big && middle && (best < 0 || w > all.get(best).width())) best = i;
    }
    return best;
  }
}
