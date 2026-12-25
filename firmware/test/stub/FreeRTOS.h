#pragma once
#include <cstdint>
inline uint32_t tick; inline uint32_t xTaskGetTickCount() { return tick; }
inline uint32_t xPortGetMinimumEverFreeHeapSize() { return 12345; }
#define configTICK_RATE_HZ 1024
#define taskENTER_CRITICAL()
#define taskEXIT_CRITICAL()
