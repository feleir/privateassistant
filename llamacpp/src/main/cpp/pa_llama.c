// JNI bridge to llama.cpp's C API (llama.h) for dev.privateassistant.llamacpp.LlamaNative.
//
// Plain C on purpose: it needs only llama.h, ggml-backend.h, jni.h and a few libc functions, so it builds both
// with the NDK (CMakeLists.txt next to this file, llama.cpp compiled in) and, for measurements without an NDK,
// against the official prebuilt Android libraries (llamacpp/tools/build-jni-prebuilt.sh).
//
// Handles are raw pointers passed to Kotlin as jlong. Nothing here is thread-safe: the Kotlin engine calls it from
// one thread at a time (SerialRunner), except pa_set_abort, which only writes an atomic flag that llama.cpp's
// abort callback reads between graph computations.

#include <jni.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>

#include "ggml-backend.h"
#include "llama.h"

#define FN(name) Java_dev_privateassistant_llamacpp_LlamaNative_##name

typedef struct {
    struct llama_context *ctx;
    const struct llama_model *model;
    struct llama_batch_ext *batch;
    int32_t n_batch;
    atomic_int abort;
} pa_ctx;

typedef struct {
    size_t size;
    uint8_t data[];
} pa_blob;

static bool pa_abort_cb(void *data) { return atomic_load(&((pa_ctx *) data)->abort) != 0; }

static void pa_log_quiet(enum ggml_log_level level, const char *text, void *user) {
    (void) user;
    // llama.cpp logs every tensor at load; keep only warnings and errors (they reach logcat through stderr only
    // when a debugger is attached, so this mainly saves the formatting work).
    if (level >= GGML_LOG_LEVEL_WARN) fputs(text, stderr);
}

JNIEXPORT void JNICALL FN(backendInit)(JNIEnv *env, jclass cls, jstring libDir) {
    (void) cls;
    llama_log_set(pa_log_quiet, NULL);
    if (libDir != NULL) {
        const char *dir = (*env)->GetStringUTFChars(env, libDir, NULL);
        ggml_backend_load_all_from_path(dir); // dynamic CPU variants (official prebuilt libraries)
        (*env)->ReleaseStringUTFChars(env, libDir, dir);
    }
    llama_backend_init();
}

JNIEXPORT jlong JNICALL FN(modelLoad)(JNIEnv *env, jclass cls, jstring path, jboolean mmap, jboolean repack) {
    (void) cls;
    struct llama_model_params p = llama_model_default_params();
    p.n_gpu_layers = 0;
    p.load_mode = mmap ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE;
    p.use_extra_bufts = repack ? true : false;
    const char *s = (*env)->GetStringUTFChars(env, path, NULL);
    struct llama_model *m = llama_model_load_from_file(s, p);
    (*env)->ReleaseStringUTFChars(env, path, s);
    return (jlong) (intptr_t) m;
}

/**
 * Drops this process's resident pages of every mapping of [path] (madvise MADV_DONTNEED) and returns the bytes
 * advised. For a model loaded with mmap: llama.cpp reads the whole file in (MAP_POPULATE) and repacks most tensors
 * into its own memory, but keeps their source pages mapped and counted in RSS and PSS. They are clean file pages, so
 * nothing is lost: what is still read from the mapping (the embedding's rows) comes back from the page cache when
 * touched. [path] must be the canonical path, as /proc/self/maps shows it.
 */
JNIEXPORT jlong JNICALL FN(dropMappedPages)(JNIEnv *env, jclass cls, jstring path) {
    (void) cls;
    const char *s = (*env)->GetStringUTFChars(env, path, NULL);
    size_t len = strlen(s);
    jlong total = 0;
    FILE *f = fopen("/proc/self/maps", "r");
    if (f) {
        char line[1024];
        while (fgets(line, sizeof line, f)) {
            char *name = strchr(line, '/');
            if (!name || strcspn(name, "\n") != len || memcmp(name, s, len) != 0) continue;
            char *end = NULL;
            unsigned long from = strtoul(line, &end, 16);
            unsigned long to = (end && *end == '-') ? strtoul(end + 1, NULL, 16) : 0;
            if (to > from && madvise((void *) from, to - from, MADV_DONTNEED) == 0) total += (jlong) (to - from);
        }
        fclose(f);
    }
    (*env)->ReleaseStringUTFChars(env, path, s);
    return total;
}

JNIEXPORT void JNICALL FN(modelFree)(JNIEnv *env, jclass cls, jlong model) {
    (void) env; (void) cls;
    if (model) llama_model_free((struct llama_model *) (intptr_t) model);
}

/** "description|parameters|bytes|recurrent|hybrid". */
JNIEXPORT jstring JNICALL FN(modelInfo)(JNIEnv *env, jclass cls, jlong model) {
    (void) cls;
    const struct llama_model *m = (const struct llama_model *) (intptr_t) model;
    char desc[128];
    char out[256];
    llama_model_desc(m, desc, sizeof desc);
    snprintf(out, sizeof out, "%s|%llu|%llu|%d|%d", desc, (unsigned long long) llama_model_n_params(m),
             (unsigned long long) llama_model_size(m), llama_model_is_recurrent(m) ? 1 : 0, llama_model_is_hybrid(m) ? 1 : 0);
    return (*env)->NewStringUTF(env, out);
}

/** The GGUF's chat template as UTF-8 bytes, or null. */
JNIEXPORT jbyteArray JNICALL FN(chatTemplate)(JNIEnv *env, jclass cls, jlong model) {
    (void) cls;
    const char *t = llama_model_chat_template((const struct llama_model *) (intptr_t) model, NULL);
    if (t == NULL) return NULL;
    jsize n = (jsize) strlen(t);
    jbyteArray a = (*env)->NewByteArray(env, n);
    (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *) t);
    return a;
}

JNIEXPORT jlong JNICALL FN(contextNew)(JNIEnv *env, jclass cls, jlong model, jint nCtx, jint nBatch, jint nUbatch, jint nThreads) {
    (void) env; (void) cls;
    struct llama_context_params p = llama_context_default_params();
    p.n_ctx = (uint32_t) nCtx;
    p.n_batch = (uint32_t) nBatch;
    p.n_ubatch = (uint32_t) nUbatch;
    p.n_seq_max = 1;
    p.n_threads = nThreads;
    p.n_threads_batch = nThreads;
    p.no_perf = false;
    pa_ctx *h = calloc(1, sizeof(pa_ctx));
    if (h == NULL) return 0;
    atomic_init(&h->abort, 0);
    p.abort_callback = pa_abort_cb;
    p.abort_callback_data = h;
    h->model = (const struct llama_model *) (intptr_t) model;
    h->ctx = llama_init_from_model((struct llama_model *) (intptr_t) model, p);
    if (h->ctx == NULL) {
        free(h);
        return 0;
    }
    h->n_batch = nBatch;
    h->batch = llama_batch_ext_init(h->ctx);
    return (jlong) (intptr_t) h;
}

JNIEXPORT void JNICALL FN(contextFree)(JNIEnv *env, jclass cls, jlong handle) {
    (void) env; (void) cls;
    pa_ctx *h = (pa_ctx *) (intptr_t) handle;
    if (h == NULL) return;
    if (h->batch) llama_batch_ext_free(h->batch);
    if (h->ctx) llama_free(h->ctx);
    free(h);
}

JNIEXPORT jintArray JNICALL FN(tokenize)(JNIEnv *env, jclass cls, jlong model, jbyteArray utf8, jboolean addSpecial, jboolean parseSpecial) {
    (void) cls;
    const struct llama_vocab *v = llama_model_get_vocab((const struct llama_model *) (intptr_t) model);
    jsize n = (*env)->GetArrayLength(env, utf8);
    jbyte *text = (*env)->GetByteArrayElements(env, utf8, NULL);
    int32_t cap = n + 8;
    llama_token *toks = malloc(sizeof(llama_token) * (size_t) cap);
    int32_t got = llama_tokenize(v, (const char *) text, n, toks, cap, addSpecial, parseSpecial);
    if (got < 0 && got != INT32_MIN) {
        cap = -got;
        toks = realloc(toks, sizeof(llama_token) * (size_t) cap);
        got = llama_tokenize(v, (const char *) text, n, toks, cap, addSpecial, parseSpecial);
    }
    (*env)->ReleaseByteArrayElements(env, utf8, text, JNI_ABORT);
    if (got < 0) {
        free(toks);
        return NULL;
    }
    jintArray out = (*env)->NewIntArray(env, got);
    (*env)->SetIntArrayRegion(env, out, 0, got, (const jint *) toks);
    free(toks);
    return out;
}

/** The token's text as UTF-8 bytes (possibly part of a character); special tokens render as nothing. */
JNIEXPORT jbyteArray JNICALL FN(tokenPiece)(JNIEnv *env, jclass cls, jlong model, jint token) {
    (void) cls;
    const struct llama_vocab *v = llama_model_get_vocab((const struct llama_model *) (intptr_t) model);
    char buf[256];
    int32_t n = llama_token_to_piece(v, token, buf, sizeof buf, 0, false);
    if (n < 0) n = 0;
    jbyteArray a = (*env)->NewByteArray(env, n);
    (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *) buf);
    return a;
}

JNIEXPORT jboolean JNICALL FN(isEog)(JNIEnv *env, jclass cls, jlong model, jint token) {
    (void) env; (void) cls;
    return llama_vocab_is_eog(llama_model_get_vocab((const struct llama_model *) (intptr_t) model), token);
}

/**
 * Feeds [tokens] to sequence [seq] from position [startPos], n_batch at a time; logits only for the last token
 * when [logitsLast]. Returns 0, or llama_process's code (2 = aborted, 1 = no room in the context).
 */
JNIEXPORT jint JNICALL FN(decode)(JNIEnv *env, jclass cls, jlong handle, jintArray tokens, jint startPos, jint seq, jboolean logitsLast) {
    (void) cls;
    pa_ctx *h = (pa_ctx *) (intptr_t) handle;
    jsize n = (*env)->GetArrayLength(env, tokens);
    jint *t = (*env)->GetIntArrayElements(env, tokens, NULL);
    jint rc = 0;
    for (jsize i = 0; i < n && rc == 0; i += h->n_batch) {
        jsize end = i + h->n_batch < n ? i + h->n_batch : n;
        llama_batch_ext_clear(h->batch);
        for (jsize j = i; j < end; j++) {
            int32_t idx = llama_batch_ext_add_token(h->batch, seq, t[j]);
            if (idx < 0) { rc = -100 + idx; break; }
            llama_pos pos = startPos + j;
            llama_batch_ext_set_pos(h->batch, idx, &pos);
            if (logitsLast && j == n - 1) llama_batch_ext_set_output_logits(h->batch, idx, true);
        }
        if (rc == 0) rc = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch);
    }
    (*env)->ReleaseIntArrayElements(env, tokens, t, JNI_ABORT);
    return rc;
}

JNIEXPORT void JNICALL FN(setAbort)(JNIEnv *env, jclass cls, jlong handle, jboolean value) {
    (void) env; (void) cls;
    pa_ctx *h = (pa_ctx *) (intptr_t) handle;
    if (h) atomic_store(&h->abort, value ? 1 : 0);
}

JNIEXPORT void JNICALL FN(memoryClear)(JNIEnv *env, jclass cls, jlong handle) {
    (void) env; (void) cls;
    llama_memory_clear(llama_get_memory(((pa_ctx *) (intptr_t) handle)->ctx), true);
}

/** Removes positions [p0, p1) of [seq] (p1 < 0: to the end). False when the memory cannot (recurrent state). */
JNIEXPORT jboolean JNICALL FN(seqRm)(JNIEnv *env, jclass cls, jlong handle, jint seq, jint p0, jint p1) {
    (void) env; (void) cls;
    return llama_memory_seq_rm(llama_get_memory(((pa_ctx *) (intptr_t) handle)->ctx), seq, p0, p1);
}

JNIEXPORT jint JNICALL FN(seqPosMax)(JNIEnv *env, jclass cls, jlong handle, jint seq) {
    (void) env; (void) cls;
    return llama_memory_seq_pos_max(llama_get_memory(((pa_ctx *) (intptr_t) handle)->ctx), seq);
}

/** Copies [seq]'s state into a new native buffer (llama_state_seq_get_data); 0 on failure. */
JNIEXPORT jlong JNICALL FN(stateGet)(JNIEnv *env, jclass cls, jlong handle, jint seq) {
    (void) env; (void) cls;
    pa_ctx *h = (pa_ctx *) (intptr_t) handle;
    size_t n = llama_state_seq_get_size(h->ctx, seq);
    pa_blob *b = malloc(sizeof(pa_blob) + n);
    if (b == NULL) return 0;
    b->size = llama_state_seq_get_data(h->ctx, b->data, n, seq);
    if (b->size == 0) {
        free(b);
        return 0;
    }
    return (jlong) (intptr_t) b;
}

/** Restores a buffer from stateGet into [seq] (llama_state_seq_set_data); bytes read, 0 on failure. */
JNIEXPORT jlong JNICALL FN(stateSet)(JNIEnv *env, jclass cls, jlong handle, jlong blob, jint seq) {
    (void) env; (void) cls;
    pa_ctx *h = (pa_ctx *) (intptr_t) handle;
    pa_blob *b = (pa_blob *) (intptr_t) blob;
    return (jlong) llama_state_seq_set_data(h->ctx, b->data, b->size, seq);
}

JNIEXPORT jlong JNICALL FN(blobSize)(JNIEnv *env, jclass cls, jlong blob) {
    (void) env; (void) cls;
    return blob ? (jlong) ((pa_blob *) (intptr_t) blob)->size : 0;
}

JNIEXPORT void JNICALL FN(blobFree)(JNIEnv *env, jclass cls, jlong blob) {
    (void) env; (void) cls;
    free((void *) (intptr_t) blob);
}

/** Writes [header] then the buffer to [path]. */
JNIEXPORT jboolean JNICALL FN(blobSave)(JNIEnv *env, jclass cls, jlong blob, jstring path, jbyteArray header) {
    (void) cls;
    pa_blob *b = (pa_blob *) (intptr_t) blob;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    FILE *f = fopen(p, "wb");
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (f == NULL) return JNI_FALSE;
    jsize hn = (*env)->GetArrayLength(env, header);
    jbyte *hd = (*env)->GetByteArrayElements(env, header, NULL);
    uint64_t size = b->size;
    bool ok = fwrite(hd, 1, (size_t) hn, f) == (size_t) hn && fwrite(&size, sizeof size, 1, f) == 1 &&
              fwrite(b->data, 1, b->size, f) == b->size;
    (*env)->ReleaseByteArrayElements(env, header, hd, JNI_ABORT);
    ok = (fclose(f) == 0) && ok;
    return ok ? JNI_TRUE : JNI_FALSE;
}

/** Reads a file written by blobSave if it starts with exactly [header]; 0 otherwise. */
JNIEXPORT jlong JNICALL FN(blobLoad)(JNIEnv *env, jclass cls, jstring path, jbyteArray header) {
    (void) cls;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    FILE *f = fopen(p, "rb");
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (f == NULL) return 0;
    jsize hn = (*env)->GetArrayLength(env, header);
    jbyte *want = (*env)->GetByteArrayElements(env, header, NULL);
    uint8_t *got = malloc((size_t) hn);
    uint64_t size = 0;
    pa_blob *b = NULL;
    if (got && fread(got, 1, (size_t) hn, f) == (size_t) hn && memcmp(got, want, (size_t) hn) == 0 &&
        fread(&size, sizeof size, 1, f) == 1 && size > 0 && size < ((uint64_t) 1 << 32)) {
        b = malloc(sizeof(pa_blob) + (size_t) size);
        if (b) {
            b->size = (size_t) size;
            if (fread(b->data, 1, b->size, f) != b->size) {
                free(b);
                b = NULL;
            }
        }
    }
    free(got);
    (*env)->ReleaseByteArrayElements(env, header, want, JNI_ABORT);
    fclose(f);
    return (jlong) (intptr_t) b;
}

JNIEXPORT jlong JNICALL FN(samplerNew)(JNIEnv *env, jclass cls, jint topK, jfloat topP, jfloat temp, jint seed) {
    (void) env; (void) cls;
    struct llama_sampler *s = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temp <= 0.0f) {
        llama_sampler_chain_add(s, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(s, llama_sampler_init_top_k(topK));
        llama_sampler_chain_add(s, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(s, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(s, llama_sampler_init_dist((uint32_t) seed));
    }
    return (jlong) (intptr_t) s;
}

JNIEXPORT void JNICALL FN(samplerFree)(JNIEnv *env, jclass cls, jlong sampler) {
    (void) env; (void) cls;
    if (sampler) llama_sampler_free((struct llama_sampler *) (intptr_t) sampler);
}

JNIEXPORT void JNICALL FN(samplerReset)(JNIEnv *env, jclass cls, jlong sampler) {
    (void) env; (void) cls;
    llama_sampler_reset((struct llama_sampler *) (intptr_t) sampler);
}

/** Samples from the last decoded token's logits (and records the choice in the sampler). */
JNIEXPORT jint JNICALL FN(sample)(JNIEnv *env, jclass cls, jlong sampler, jlong handle) {
    (void) env; (void) cls;
    pa_ctx *h = (pa_ctx *) (intptr_t) handle;
    return llama_sampler_sample((struct llama_sampler *) (intptr_t) sampler, h->ctx, -1);
}

/** [prompt ms, prompt tokens, generation ms, generated tokens] since the last perfReset. */
JNIEXPORT jdoubleArray JNICALL FN(perf)(JNIEnv *env, jclass cls, jlong handle) {
    (void) cls;
    struct llama_perf_context_data d = llama_perf_context(((pa_ctx *) (intptr_t) handle)->ctx);
    jdouble v[4] = {d.t_p_eval_ms, (jdouble) d.n_p_eval, d.t_eval_ms, (jdouble) d.n_eval};
    jdoubleArray a = (*env)->NewDoubleArray(env, 4);
    (*env)->SetDoubleArrayRegion(env, a, 0, 4, v);
    return a;
}

JNIEXPORT void JNICALL FN(perfReset)(JNIEnv *env, jclass cls, jlong handle) {
    (void) env; (void) cls;
    llama_perf_context_reset(((pa_ctx *) (intptr_t) handle)->ctx);
}
