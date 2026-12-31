#ifdef ARDUINO
#include "log.h"

#include <Arduino.h>
#include <stdarg.h>

namespace twrm {

void logLine(const char* fmt, ...) {
    char buf[256];
    int n = snprintf(buf, sizeof(buf), "[%8lu] ", (unsigned long)millis());
    va_list ap;
    va_start(ap, fmt);
    n += vsnprintf(buf + n, sizeof(buf) - (size_t)n - 2, fmt, ap);
    va_end(ap);
    if (n > (int)sizeof(buf) - 3) n = sizeof(buf) - 3;
    buf[n++] = '\r';
    buf[n++] = '\n';
    Serial.write((const uint8_t*)buf, (size_t)n);  // one call per line keeps tasks from interleaving
}

}  // namespace twrm
#endif
