/* Minimal libc declarations for tools/build-jni-prebuilt.sh (no NDK sysroot). */
#pragma once
#include <stddef.h>
void *memcpy(void *dst, const void *src, size_t n);
void *memset(void *dst, int c, size_t n);
int memcmp(const void *a, const void *b, size_t n);
size_t strlen(const char *s);
char *strchr(const char *s, int c);
size_t strcspn(const char *s, const char *reject);
