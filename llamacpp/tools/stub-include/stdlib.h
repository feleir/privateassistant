/* Minimal libc declarations for tools/build-jni-prebuilt.sh (no NDK sysroot). */
#pragma once
#include <stddef.h>
void *malloc(size_t n);
void *calloc(size_t n, size_t size);
void *realloc(void *p, size_t n);
void free(void *p);
void abort(void) __attribute__((noreturn));
unsigned long strtoul(const char *s, char **end, int base);
