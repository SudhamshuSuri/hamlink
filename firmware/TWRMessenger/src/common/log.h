#pragma once

namespace twrm {
// Timestamped line on the USB serial port. Never blocks when no terminal reads.
void logLine(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
}  // namespace twrm
