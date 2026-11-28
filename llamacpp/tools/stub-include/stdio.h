/* Minimal libc declarations for tools/build-jni-prebuilt.sh (no NDK sysroot); bionic has all of these. */
#pragma once
#include <stdarg.h>
#include <stddef.h>
typedef struct __sFILE FILE;
extern FILE *stdin;
extern FILE *stdout;
extern FILE *stderr;
FILE *fopen(const char *path, const char *mode);
int fclose(FILE *f);
size_t fread(void *dst, size_t size, size_t n, FILE *f);
size_t fwrite(const void *src, size_t size, size_t n, FILE *f);
int fputs(const char *s, FILE *f);
int fprintf(FILE *f, const char *fmt, ...);
int vfprintf(FILE *f, const char *fmt, va_list ap);
int snprintf(char *dst, size_t n, const char *fmt, ...);
int vsnprintf(char *dst, size_t n, const char *fmt, va_list ap);
char *fgets(char *dst, int n, FILE *f);
