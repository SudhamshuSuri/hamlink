// Small fixed-capacity containers for the messaging layer (no heap use).
#pragma once

#include <stddef.h>

namespace twrm {

// FIFO that keeps insertion order and allows removal from the middle.
template <typename T, size_t N>
class BoundedQueue {
  public:
    size_t size() const { return size_; }
    bool empty() const { return size_ == 0; }
    bool full() const { return size_ == N; }
    T& operator[](size_t i) { return items_[i]; }
    const T& operator[](size_t i) const { return items_[i]; }
    bool push(const T& item) {
        if (full()) return false;
        items_[size_++] = item;
        return true;
    }
    // Pushes and evicts the oldest entry when full.
    void pushEvict(const T& item) {
        if (full()) removeAt(0);
        push(item);
    }
    void removeAt(size_t i) {
        if (i >= size_) return;
        for (size_t k = i + 1; k < size_; k++) items_[k - 1] = items_[k];
        size_--;
    }

  private:
    T items_[N];
    size_t size_ = 0;
};

}  // namespace twrm
