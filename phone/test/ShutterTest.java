package local.viewfinder;

import java.util.*;

/** Checks that the shutter button is found. The buttons are those of Pixel Camera 10.3 on a Pixel 6a. */
public class ShutterTest {
  static List<Finder.Button> pixel(String id, String label) {
    String p = "com.google.android.GoogleCamera:id/"; List<Finder.Button> l = new ArrayList<>();
    l.add(new Finder.Button(p + "help_button", "Learn about Camera", 880, 41, 1006, 167));
    l.add(new Finder.Button(null, null, 477, 1472, 603, 1598));                 // zoom
    l.add(new Finder.Button(p + "thumbnail_button", "Photo gallery", 141, 1724, 288, 1871));
    l.add(new Finder.Button(id, label, 406, 1664, 674, 1932));                  // 3: the shutter
    l.add(new Finder.Button(p + "camera_switch_button", "Switch to front camera", 792, 1724, 939, 1871));
    l.add(new Finder.Button(null, null, 435, 1964, 645, 2095));                 // mode
    l.add(new Finder.Button("video_supermode", "", 540, 2111, 713, 2284));
    return l;
  }
  static List<Finder.Button> sideways(List<Finder.Button> l) { List<Finder.Button> r = new ArrayList<>(); for (Finder.Button b : l) r.add(new Finder.Button(b.id, b.label, b.top, 1080 - b.right, b.bottom, 1080 - b.left)); return r; }
  static int bad = 0;
  static void check(String what, int want, int got) { if (want != got) { bad++; System.out.println("FAILED " + what + ": " + got); } }

  public static void main(String[] a) {
    check("as on the phone", 3, Finder.pick(pixel("com.google.android.GoogleCamera:id/shutter_button", "Take photo"), 1080, 2400, true));
    check("name without the app", 3, Finder.pick(pixel("shutter_button", ""), 1080, 2400, true));
    check("other name", 3, Finder.pick(pixel("x:id/capture_button", ""), 1080, 2400, true));
    check("label only", 3, Finder.pick(pixel(null, "Take photo"), 1080, 2400, true));
    check("place only", 3, Finder.pick(pixel(null, null), 1080, 2400, true));
    check("place only, sideways", 3, Finder.pick(sideways(pixel(null, null)), 2400, 1080, true));
    check("place only, other app", -1, Finder.pick(pixel(null, "Take photo"), 1080, 2400, false));
    List<Finder.Button> none = pixel(null, null); none.remove(3); check("no shutter", -1, Finder.pick(none, 1080, 2400, true));
    List<Finder.Button> speed = pixel(null, null); speed.set(0, new Finder.Button("x:id/shutter_speed", "Shutter speed", 0, 0, 100, 100)); check("shutter speed is not it", 3, Finder.pick(speed, 1080, 2400, true));
    System.out.println(bad == 0 ? "shutter button: ok" : "shutter button: FAILED"); if (bad > 0) System.exit(1);
  }
}
