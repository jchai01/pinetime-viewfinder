#include "components/ble/SpeedTestService.h"
#include <FreeRTOS.h>
#include <controller/ble_ll_conn.h>
#include <cstdio>
#undef NDEBUG
#include <cassert>
using namespace Pinetime::Controllers;
extern "C" ble_ll_conn_sm* ble_ll_conn_find_active_conn(uint16_t) { static ble_ll_conn_sm s {251}; return &s; }
static void send(uint32_t n, uint32_t t) {
  tick = t; os_mbuf m; m.d.resize(244);
  for (int i = 0; i < 4; i++) m.d[i] = n >> (24 - 8 * i);
  ble_gatt_access_ctxt c {BLE_GATT_ACCESS_OP_WRITE_CHR, &m};
  auto& d = gsvc->characteristics[0]; assert(d.access_cb(1, 10, &c, d.arg) == 0);
}
static SpeedTestService::Stats read() {
  os_mbuf m; ble_gatt_access_ctxt c {BLE_GATT_ACCESS_OP_READ_CHR, &m}; auto& d = gsvc->characteristics[1];
  assert(d.access_cb(1, 12, &c, d.arg) == 0 && m.d.size() == 44);
  SpeedTestService::Stats s; memcpy(&s, m.d.data(), 44); return s;
}
int main() {
  SpeedTestService svc; svc.Init();
  uint32_t t0 = 0xFFFFFFFF - 2000;                      // tick counter wraps during the run
  for (uint32_t i = 0; i <= 640; i++) send(i, t0 + i * 16); // 64 packets/s for 10 s
  auto s = read();
  assert(s.packets == 641 && s.lost == 0 && s.repeated == 0 && s.elapsedMs == 10000 && s.bytes == 641 * 244);
  assert(s.slowestSecond == 64 * 244 && s.lastSecond == 64 * 244 && s.longestGapMs == 15);
  assert(s.rxPhy == 2 && s.maxRxOctets == 251 && s.mtu == 247 && s.interval == 12 && s.minFreeHeap == 12345 && s.fastBuild == 1);
  send(0, 500); send(1, 510); send(5, 520); send(5, 530); send(6, 540); // new run: 3 lost, 1 repeat
  s = read(); assert(s.packets == 4 && s.lost == 3 && s.repeated == 1);
  send(7, 540 + 3 * 1024);                             // silence must show as a zero second
  s = read(); assert(s.slowestSecond == 0 && s.longestGapMs == 3000);
  puts("counting tests passed");
}
