/* Minimal libc declarations for tools/build-jni-prebuilt.sh (no NDK sysroot). */
#pragma once
#include <stddef.h>
#define MADV_DONTNEED 4
int madvise(void *addr, size_t length, int advice);
