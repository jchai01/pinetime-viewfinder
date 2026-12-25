#pragma once
#include <cstdint>
#include <cstring>
#include <cassert>
#include <vector>
struct os_mbuf { std::vector<uint8_t> d; };
#define OS_MBUF_PKTLEN(m) ((m)->d.size())
inline int os_mbuf_copydata(const os_mbuf* m, int o, int n, void* p) { if (o + n > (int) m->d.size()) return -1; memcpy(p, m->d.data() + o, n); return 0; }
inline int os_mbuf_append(os_mbuf* m, const void* p, int n) { auto b = (const uint8_t*) p; m->d.insert(m->d.end(), b, b + n); return 0; }
struct ble_uuid_t { uint8_t type; };
struct ble_uuid128_t { ble_uuid_t u; uint8_t value[16]; };
enum { BLE_UUID_TYPE_128 = 128, BLE_GATT_CHR_F_WRITE_NO_RSP = 4, BLE_GATT_CHR_F_READ = 2, BLE_GATT_SVC_TYPE_PRIMARY = 1,
       BLE_GATT_ACCESS_OP_READ_CHR = 0, BLE_GATT_ACCESS_OP_WRITE_CHR = 1, BLE_ATT_ERR_INSUFFICIENT_RES = 17, BLE_ATT_ERR_UNLIKELY = 14 };
struct ble_gatt_access_ctxt { uint8_t op; os_mbuf* om; };
using cbfn = int(uint16_t, uint16_t, ble_gatt_access_ctxt*, void*);
struct ble_gatt_chr_def { const ble_uuid_t* uuid; cbfn* access_cb; void* arg; uint16_t flags; uint16_t* val_handle; };
struct ble_gatt_svc_def { uint8_t type; const ble_uuid_t* uuid; const ble_gatt_chr_def* characteristics; };
inline ble_gatt_svc_def* gsvc;
inline int ble_gatts_count_cfg(ble_gatt_svc_def*) { return 0; }
inline int ble_gatts_add_svcs(ble_gatt_svc_def* s) { gsvc = s; *s->characteristics[0].val_handle = 10; *s->characteristics[1].val_handle = 12; return 0; }
struct ble_gap_conn_desc { uint16_t conn_itvl; };
inline int ble_gap_conn_find(uint16_t, ble_gap_conn_desc* d) { d->conn_itvl = 12; return 0; }
inline int ble_gap_read_le_phy(uint16_t, uint8_t* t, uint8_t* r) { *t = *r = 2; return 0; }
#define MYNEWT_VAL(x) 1
#define ASSERT assert
