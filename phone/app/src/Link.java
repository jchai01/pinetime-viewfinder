package local.viewfinder;

import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import android.util.Log;
import java.nio.*;
import java.util.*;

/** Bluetooth side: finds the watch (or the PC standing in for it) and sends pictures as described in the watch's
 *  ViewfinderService.h. Everything runs on one thread, the given handler's. */
final class Link {
  interface Source { /** next picture into grey, or its capture time 0 if there is nothing new */ long next(byte[] grey, boolean again); /** the watch's shutter button was tapped */ void shutter(); }
  interface Listener { void status(String s); /** one line about a connection that ended */ void ended(String s); }
  // Ways to connect, fastest first. A link that keeps breaking soon after it starts moves on to the next one.
  private static final int FAST = 0, NORMAL = 1, SMALL = 2, STABLE_MS = 30000;
  private static final String[] MODES = {"fast (2M)", "normal speed (1M)", "small packets (1M)"};
  private static int mode = FAST, breaks;      // kept until the app is closed, so that Stop and Start do not begin again with the one that fails
  private static final UUID SERVICE = id(0x11), DATA = id(0x12), STATUS = id(0x13), CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
  private static UUID id(int n) { return UUID.fromString(String.format("7a1e00%02x-5b1d-4c6e-9f00-70696e657631", n)); }
  private static final int RING = 6144;

  private final Context context; private final Handler h; private final Source source; private final Listener listener;
  private final Encoder encoder = new Encoder();
  private final byte[] grey = new byte[Encoder.W * Encoder.H], frame = new byte[60000];
  private BluetoothLeScanner scanner; private BluetoothGatt gatt; private BluetoothGattCharacteristic data;
  private boolean closed, scanning, ready, writing;
  private int payload, seq, quality = 72, misses, allPictures; private long connectedAt, readyAt, heardAt, allBytes;
  // stream positions, as in the watch: a frame takes its length + 2
  private int end, start, consumed, shown = -1, dropped, shutter; private int length, offset; private boolean have, needKey;
  private long sentAt, keyAt, pictureAt, shownAt;
  private final ArrayDeque<long[]> flying = new ArrayDeque<>();      // {end position, capture time}
  private int pictures; private long bytes, encodeNs, statsAt; private int encoded; private final ArrayList<Long> delays = new ArrayList<>();

  Link(Context c, Handler h, Source s, Listener l) { context = c; this.h = h; source = s; listener = l; }

  void open() { h.post(this::scan); h.postDelayed(tick, 100); }
  void close() { h.post(() -> { closed = true; drop(); }); }

  private void say(String s) { Log.i("VIEWFINDER", s); listener.status(s); }

  private void scan() {
    if (closed || scanning || gatt != null) return;
    BluetoothManager m = context.getSystemService(BluetoothManager.class);
    if (m.getAdapter() == null || !m.getAdapter().isEnabled()) { say("Bluetooth is off"); h.postDelayed(this::scan, 2000); return; }
    // a watch that is already connected to another app no longer advertises
    for (BluetoothDevice d : m.getConnectedDevices(BluetoothProfile.GATT)) if ("InfiniTime".equals(d.getName())) { connect(d); return; }
    scanner = m.getAdapter().getBluetoothLeScanner(); scanning = true;
    say("Looking for the watch");
    scanner.startScan(Arrays.asList(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build(), new ScanFilter.Builder().setDeviceName("InfiniTime").build()),
        new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), found);
  }
  private void stopScan() { if (scanning) { scanning = false; try { scanner.stopScan(found); } catch (Exception e) { /* Bluetooth went off */ } } }
  private final ScanCallback found = new ScanCallback() {
    @Override public void onScanResult(int type, ScanResult r) { h.post(() -> { if (scanning && gatt == null) { stopScan(); connect(r.getDevice()); } }); }
    @Override public void onScanFailed(int e) { h.post(() -> { scanning = false; say("Search failed (" + e + ")"); h.postDelayed(Link.this::scan, 5000); }); }
  };
  private void connect(BluetoothDevice d) { if (closed) return; say("Connecting, " + MODES[mode]); connectedAt = readyAt = 0; gatt = d.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, h); }
  private void drop() { stopScan(); ready = writing = have = false; data = null; if (gatt != null) { gatt.disconnect(); gatt.close(); gatt = null; } }
  /** the link broke: note how it went and choose how to connect next */
  private void lost(int status) {
    long now = SystemClock.elapsedRealtime();
    if (connectedAt != 0) {
      double s = readyAt == 0 ? 0 : (heardAt - readyAt) / 1000.0;      // up to the last answer; the phone notices seconds later
      boolean early = now - connectedAt < STABLE_MS;
      listener.ended(String.format(Locale.US, "%s: lost after %.0f s (%d)", MODES[mode], (now - connectedAt) / 1000.0, status)
          + (s < 1 ? ", no pictures sent" : String.format(Locale.US, ", %.1f pictures/s, %.0f KB/s", allPictures / s, allBytes / s / 1000)));
      breaks = early ? breaks + 1 : 0;
      if (mode < SMALL && breaks >= (mode == FAST ? 1 : 2)) { mode++; breaks = 0; }
    }
    retry("Connection lost (" + status + "), trying " + MODES[mode]);
  }
  private int finest() { return mode == SMALL ? 100 : 72; }     // small packets carry less, so send coarser pictures
  private void setPhy(BluetoothGatt g) { int p = mode == FAST ? BluetoothDevice.PHY_LE_2M_MASK : BluetoothDevice.PHY_LE_1M_MASK; g.setPreferredPhy(p, p, BluetoothDevice.PHY_OPTION_NO_PREFERRED); }
  private void retry(String why) { drop(); if (!closed) { say(why); h.postDelayed(this::scan, 1500); } }

  /** Android remembers a watch's services, so after new firmware it can miss ours. Clear that and look again, then reconnect once. */
  private void missing(BluetoothGatt g, int status) {
    boolean cleared = false;
    try { cleared = (Boolean) BluetoothGatt.class.getMethod("refresh").invoke(g); } catch (Exception e) { Log.w("VIEWFINDER", "refresh", e); }   // not a public method
    Log.i("VIEWFINDER", "service missing, status " + status + ", " + g.getServices().size() + " services, cache cleared " + cleared);
    misses++;
    if (misses == 1) { say("Refreshing the watch's services"); h.postDelayed(() -> { if (g == gatt && !g.discoverServices()) retry("Reconnecting"); }, 1000); }
    else if (misses == 2) retry("Reconnecting");
    else { closed = true; say("Viewfinder service not found. If the firmware is on the watch, forget the watch in the phone's Bluetooth settings, turn Bluetooth off and on, and try again"); drop(); }
  }

  // The callbacks run on h. Android allows one request at a time, so each step starts the next.
  private final BluetoothGattCallback callback = new BluetoothGattCallback() {
    private boolean asked, looking; private int phyTries;
    @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
      if (g != gatt) return;
      if (state == BluetoothProfile.STATE_CONNECTED) {
        asked = looking = false; phyTries = 0; connectedAt = SystemClock.elapsedRealtime();
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
        if (mode != FAST) setPhy(g);
        // Android also allows long radio packets once a bigger MTU is agreed, so for small packets it is not asked for
        h.postDelayed(() -> { if (g != gatt) return; asked = true; if (mode == SMALL) { payload = 20; looking = true; g.discoverServices(); } else g.requestMtu(247); }, 300);
      } else lost(status);
    }
    @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) { payload = mode == SMALL ? 20 : Math.min(mtu - 3, 244); if (asked && !looking) { looking = true; g.discoverServices(); } }
    @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
      BluetoothGattService s = g.getService(SERVICE);
      if (s == null) { missing(g, status); return; }
      misses = 0;
      data = s.getCharacteristic(DATA);
      BluetoothGattCharacteristic c = s.getCharacteristic(STATUS);
      g.setCharacteristicNotification(c, true);
      g.writeDescriptor(c.getDescriptor(CCCD), BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
    }
    @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) { g.readCharacteristic(g.getService(SERVICE).getCharacteristic(STATUS)); }
    @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v, int status) {
      if (v.length < 8) { retry("The watch sent no status"); return; }
      ByteBuffer b = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN);
      end = consumed = b.getInt(); shown = b.getShort() & 0xffff; dropped = b.getShort() & 0xffff;
      shutter = v.length < 12 ? 0 : b.getInt();
      flying.clear(); have = false; needKey = true; sentAt = statsAt = shownAt = SystemClock.elapsedRealtime(); pictures = encoded = 0; bytes = encodeNs = 0; delays.clear();
      readyAt = heardAt = sentAt; allPictures = 0; allBytes = 0; quality = Math.max(quality, finest());
      if (mode == FAST) setPhy(g);
      ready = true; say("Connected, " + MODES[mode]); pump();
    }
    @Override public void onPhyUpdate(BluetoothGatt g, int tx, int rx, int status) {
      Log.i("VIEWFINDER", "phy " + tx + " status " + status);
      if (g == gatt && mode != FAST && (tx != 1 || rx != 1) && phyTries++ < 3) setPhy(g);      // the phone or the watch chose 2M by itself
    }
    @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v) { if (ready && v.length >= 8) heard(v); }
    @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { writing = false; pump(); }
  };

  private void heard(byte[] v) {
    heardAt = SystemClock.elapsedRealtime();
    ByteBuffer b = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN);
    consumed = b.getInt(); int s = b.getShort() & 0xffff, d = b.getShort() & 0xffff;
    if (v.length >= 12) { int n = b.getInt(); if (n != shutter) { shutter = n; source.shutter(); } }
    int fresh = s - shown & 0xffff; shown = s;
    if (d != dropped) { dropped = d; needKey = true; }
    if (fresh > 0) { pictures += fresh; allPictures += fresh; shownAt = SystemClock.elapsedRealtime(); }
    long at = 0;
    while (!flying.isEmpty() && consumed - (int) flying.peek()[0] >= 0) at = flying.poll()[1];
    if (fresh > 0 && at != 0) delays.add(System.nanoTime() - at);
    pump();
  }

  /** Called by the source when it has a new picture, and after every event here */
  void pump() {
    if (!ready || writing) return;
    long now = SystemClock.elapsedRealtime();
    if (!have) {
      // At most two pictures on the way: small ones would otherwise fill the ring and arrive a second old.
      // The second is coded while the watch still draws the first, and waits below until it fits.
      boolean room = flying.size() < 2, late = now - sentAt > 500;
      boolean watching = now - shownAt < 1500;          // app closed on the watch: only try now and then
      if (!(watching ? room || late : late)) return;
      if (late) { needKey = true; flying.clear(); }
      long at = source.next(grey, now - pictureAt > 1000);
      if (at == 0) return;
      long t = System.nanoTime();
      boolean key = needKey || now - keyAt >= 1000;
      length = encoder.encode(grey, key, quality, frame);
      encodeNs += System.nanoTime() - t; encoded++;
      if (length + 2 > RING) { needKey = true; quality = Math.min(127, quality + 10); return; }   // very noisy picture
      // two pictures have to fit in the ring, or the link stands idle while the watch draws
      if (length > RING / 2 - 60) quality = Math.min(120, quality + 4); else if (length < RING / 2 - 400) quality = Math.max(finest(), quality - 2);
      if (key) { keyAt = now; needKey = false; }
      pictureAt = now; start = end; end += length + 2; offset = 0; have = true;
      flying.add(new long[] {end, at}); while (flying.size() > 20) flying.poll();
    }
    if (offset == 0 && end - consumed > RING && now - sentAt <= 500) return;    // does not fit yet
    int head = offset == 0 ? 8 : 4, n = Math.min(length - offset, payload - head);
    ByteBuffer p = ByteBuffer.allocate(head + n).order(ByteOrder.LITTLE_ENDIAN);
    p.put((byte) seq).put((byte) (offset == 0 ? 1 : 0)).putShort((short) (offset == 0 ? length : offset));
    if (offset == 0) p.putInt(start);
    p.put(frame, offset, n);
    if (gatt.writeCharacteristic(data, p.array(), BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) != BluetoothStatusCodes.SUCCESS) { h.postDelayed(this::pump, 2); return; }
    writing = true; seq++; offset += n; bytes += head + n; allBytes += head + n; sentAt = now;
    if (offset >= length) have = false;
  }

  private final Runnable tick = new Runnable() { @Override public void run() {
    if (closed) return;
    long now = SystemClock.elapsedRealtime();
    if (ready) {
      pump();
      if (now - statsAt >= 1000) {
        double s = (now - statsAt) / 1000.0; Collections.sort(delays);
        if (pictures == 0) say(now - heardAt > 1500 ? "The watch does not answer" : now - shownAt > 1500 ? "Open the Viewfinder app on the watch" : "Connected, " + MODES[mode]);
        else say(String.format(Locale.US, "%.1f pictures/s, delay %d ms, %.0f KB/s, coding %.1f ms, quality %d, dropped %d, " + MODES[mode], pictures / s,
            delays.isEmpty() ? 0 : delays.get(delays.size() / 2) / 1000000, bytes / s / 1000, encoded == 0 ? 0 : encodeNs / 1e6 / encoded, quality, dropped));
        statsAt = now; pictures = encoded = 0; bytes = encodeNs = 0; delays.clear();
      }
    }
    h.postDelayed(this, 100);
  } };
}
