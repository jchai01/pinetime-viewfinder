package local.bletest;

import android.app.Activity;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Intent;
import android.os.*;
import android.util.Log;
import android.view.WindowManager;
import android.widget.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Sends numbered packets to the laptop as fast as Android allows (write without response).
 *  adb shell am start -n local.bletest/.Main --ei phy 2 --ei mtu 247 --ei secs 60 */
public class Main extends Activity {
  static final String TAG = "BLETEST";
  static final UUID SVC = UUID.fromString("7a1e0001-5b1d-4c6e-9f00-70696e657631");
  static final UUID CHR = UUID.fromString("7a1e0002-5b1d-4c6e-9f00-70696e657631");
  static final UUID RES = UUID.fromString("7a1e0003-5b1d-4c6e-9f00-70696e657631");  // watch only
  TextView out;
  final Handler ui = new Handler(Looper.getMainLooper());
  BluetoothLeScanner scanner;
  BluetoothGatt gatt;
  BluetoothGattCharacteristic chr;
  int psm;                        // 0 = GATT writes, else L2CAP channel number
  BluetoothSocket sock;
  int phy, mtu, secs, payload, seq, busy;
  long t0;
  boolean running, found, asked, discovering;

  void log(String s) { Log.i(TAG, s); ui.post(() -> out.append(s + "\n")); }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(40, 120, 40, 40);
    Button go = new Button(this);
    go.setText("Start 60 s test (2M PHY)");
    go.setOnClickListener(v -> start(new Intent()));
    out = new TextView(this);
    l.addView(go);
    l.addView(out);
    setContentView(l);
    requestPermissions(new String[]{"android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"}, 1);
    if (getIntent().hasExtra("phy")) start(getIntent());
  }
  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); if (i.hasExtra("phy")) start(i); }
  @Override protected void onDestroy() { stop("closed"); super.onDestroy(); }

  void start(Intent i) {
    stop("restart");
    phy = i.getIntExtra("phy", 2); mtu = i.getIntExtra("mtu", 247); secs = i.getIntExtra("secs", 60); psm = i.getIntExtra("psm", 0);
    boolean watch = i.getBooleanExtra("watch", true);     // false: the laptop receiver
    seq = 0; busy = 0; found = asked = discovering = false; t0 = 0;
    BluetoothAdapter a = getSystemService(BluetoothManager.class).getAdapter();
    if (a == null || !a.isEnabled()) { log("ERROR Bluetooth is off"); return; }
    scanner = a.getBluetoothLeScanner();
    log("scanning: psm=" + psm + " phy=" + phy + " mtu=" + mtu + " secs=" + secs);
    ScanFilter.Builder f = new ScanFilter.Builder();
    if (watch) f.setDeviceName("InfiniTime"); else f.setServiceUuid(new ParcelUuid(SVC));
    scanner.startScan(Collections.singletonList(f.build()),
        new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan);
    ui.postDelayed(noDevice, 20000);
  }
  final Runnable noDevice = () -> { if (!found) stop("ERROR receiver not found"); };

  void stop(String why) {
    ui.removeCallbacks(noDevice);
    running = false;
    try { if (scanner != null) scanner.stopScan(scan); } catch (Exception e) { }
    try { if (sock != null) sock.close(); } catch (Exception e) { }
    sock = null;
    if (gatt != null) { gatt.disconnect(); gatt.close(); gatt = null; log("stopped: " + why); }
    else if (why.startsWith("ERROR")) log(why);
  }

  final ScanCallback scan = new ScanCallback() {
    @Override public void onScanResult(int type, ScanResult r) {
      if (found) return;
      found = true;
      scanner.stopScan(this);
      log("found receiver, rssi " + r.getRssi());
      gatt = r.getDevice().connectGatt(Main.this, false, cb, BluetoothDevice.TRANSPORT_LE);
    }
    @Override public void onScanFailed(int e) { log("ERROR scan failed " + e); }
  };

  final BluetoothGattCallback cb = new BluetoothGattCallback() {
    @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
      log("connection state " + state + " status " + status);
      if (state == BluetoothProfile.STATE_CONNECTED) {
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
        int m = phy == 2 ? BluetoothDevice.PHY_LE_2M_MASK : BluetoothDevice.PHY_LE_1M_MASK;
        g.setPreferredPhy(m, m, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
        ui.postDelayed(() -> { asked = true; if (psm != 0) new Thread(() -> stream(g)).start(); else if (mtu > 23) g.requestMtu(mtu); else { payload = 20; discover(g); } }, 1000);
      } else if (running) { running = false; log("ERROR disconnected mid-test after " + seq + " packets"); }
    }
    @Override public void onPhyUpdate(BluetoothGatt g, int tx, int rx, int st) { log("phy tx=" + tx + " rx=" + rx + " status " + st); }
    @Override public void onMtuChanged(BluetoothGatt g, int m, int st) {
      payload = Math.min(m, mtu) - 3;
      log("mtu " + m + ", payload " + payload);
      if (asked) discover(g);          // Android 14+ also reports its own automatic MTU exchange
    }
    @Override public void onServicesDiscovered(BluetoothGatt g, int st) {
      BluetoothGattService s = g.getService(SVC);
      if (s == null) { log("ERROR service missing"); return; }
      chr = s.getCharacteristic(CHR);
      g.readPhy();
      ui.postDelayed(() -> { running = true; t0 = SystemClock.elapsedRealtime(); log("sending"); send(g); }, 2000);
    }
    @Override public void onPhyRead(BluetoothGatt g, int tx, int rx, int st) { log("in use: phy tx=" + tx + " rx=" + rx); }
    @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v, int st) {
      if (st != 0 || v.length < 44) { log("ERROR reading watch result, status " + st + " length " + v.length); return; }
      ByteBuffer b = ByteBuffer.wrap(v).order(java.nio.ByteOrder.LITTLE_ENDIAN);
      int ver = b.get(), fast = b.get(), rxPhy = b.get(), len = b.get() & 255, m = b.getShort() & 0xffff, itvl = b.getShort() & 0xffff;
      long pk = b.getInt() & 0xffffffffL, by = b.getInt() & 0xffffffffL;
      int lost = b.getInt(), rep = b.getInt(), ms = b.getInt(), slow = b.getInt(), last = b.getInt(), gap = b.getInt(), heap = b.getInt();
      log(String.format(Locale.US, "WATCH %s radio: %.1f KB/s avg, %.1f slowest second, %d packets, lost %d, repeated %d, %d ms, "
          + "longest gap %d ms, phy %dM, link packet %d, mtu %d, interval %.2f ms, min free heap %d", fast == 1 ? "fast" : "stock",
          ms > 0 ? (double) by / ms : 0, slow / 1000., pk, lost, rep, ms, gap, rxPhy, len, m, itvl * 1.25, heap));
    }
    @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
      if (st != 0) log("write status " + st);
      if (running) send(g);
    }
  };

  /** L2CAP channel on the same link: Android may queue many packets, unlike GATT writes. */
  void stream(BluetoothGatt g) {
    try {
      BluetoothSocket k = sock = g.getDevice().createInsecureL2capChannel(psm);
      k.connect();
      int size = mtu - 3;
      log("channel open, max packet " + k.getMaxTransmitPacketSize() + ", using " + size);
      int m = phy == 2 ? BluetoothDevice.PHY_LE_2M_MASK : BluetoothDevice.PHY_LE_1M_MASK;
      g.setPreferredPhy(m, m, BluetoothDevice.PHY_OPTION_NO_PREFERRED);
      Thread.sleep(1500);
      g.readPhy();
      Thread.sleep(500);
      running = true;
      log("sending");
      long s0 = SystemClock.elapsedRealtime(), t;
      int n = 0;
      java.io.OutputStream o = k.getOutputStream();
      while (running && (t = SystemClock.elapsedRealtime() - s0) < secs * 1000L) {
        byte[] p = new byte[size];
        ByteBuffer.wrap(p).putInt(n++).putInt((int) t);
        o.write(p);
      }
      t = SystemClock.elapsedRealtime() - s0;
      running = false;
      log(String.format(Locale.US, "RESULT sent=%d bytes=%d ms=%d KBps=%.1f", n, (long) n * size, t, (double) n * size / t));
      Thread.sleep(2000);
    } catch (Exception e) { log("ERROR " + e); }
    ui.post(() -> stop("done"));
  }

  synchronized void discover(BluetoothGatt g) { if (!discovering) { discovering = true; g.discoverServices(); } }

  synchronized void send(BluetoothGatt g) {
    long t = SystemClock.elapsedRealtime() - t0;
    if (t >= secs * 1000L) {
      running = false;
      log(String.format(Locale.US, "RESULT sent=%d bytes=%d ms=%d KBps=%.1f busy=%d", seq, (long) seq * payload, t, (double) seq * payload / t, busy));
      BluetoothGattService s = g.getService(SVC);
      BluetoothGattCharacteristic res = s == null ? null : s.getCharacteristic(RES);
      ui.postDelayed(() -> { if (res != null && gatt == g) g.readCharacteristic(res); }, 3000);
      ui.postDelayed(() -> { if (gatt == g) stop("done"); }, 6000);
      return;
    }
    byte[] p = new byte[payload];
    ByteBuffer.wrap(p).putInt(seq).putInt((int) t);
    int r = g.writeCharacteristic(chr, p, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
    if (r == BluetoothStatusCodes.SUCCESS) seq++;
    else { busy++; ui.postDelayed(() -> { if (running) send(g); }, 2); }
  }
}
