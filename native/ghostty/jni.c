// JNI for me.leaver.rexpocket.terminal.GhosttyVt: a libghostty-vt terminal per handle.
//
// The handle is a JniTerminal* wrapping an RpTerminal* and its per-row frame cache. A terminal is
// not thread-safe: the Kotlin side serializes every call on one handle. Errors are reported as
// non-zero libghostty result codes (or null/0 for calls that return data); nothing here throws.
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "shim.h"

typedef struct {
  int32_t *words;
  size_t len, cap;
  size_t cell_count;
  uint64_t dirty_gen;
  int failed;
} Packed;

typedef struct {
  RpTerminal *term;
  Packed *row_cache;
  uint16_t cached_rows;
  uint64_t frame_gen;
  int cache_valid;
  Packed cached_images;
  uint64_t images_gen;
  int images_valid;
} JniTerminal;

#define FN(name) Java_me_leaver_rexpocket_terminal_GhosttyVt_##name
#define JNI_TERM(h) ((JniTerminal *)(intptr_t)(h))
#define TERM(h) (JNI_TERM(h)->term)

// ---- PNG -------------------------------------------------------------------------------------
// libghostty-vt ships no PNG decoder, and rejects a PNG image without one. Programs such as pi send
// PNG, so the platform's decoder is lent to it: GhosttyVt.decodePng, Android's BitmapFactory. It is
// called on the thread that is writing to the terminal, which is a Java thread, so it has a JNIEnv.
static JavaVM *vm;
static jclass vt_class;
static jmethodID decode_png_method;
static jmethodID clipboard_write_method;
static jmethodID clipboard_read_method;
static jmethodID clipboard_reply_method;

static bool decode_png(void *userdata, const GhosttyAllocator *allocator, const uint8_t *data,
                       size_t data_len, GhosttySysImage *out) {
  (void)userdata;
  JNIEnv *env = NULL;
  if (!vm || data_len > 0x7fffffff || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return false;
  jbyteArray png = (*env)->NewByteArray(env, (jsize)data_len);
  if (!png) { (*env)->ExceptionClear(env); return false; }
  (*env)->SetByteArrayRegion(env, png, 0, (jsize)data_len, (const jbyte *)data);
  jintArray decoded = (*env)->CallStaticObjectMethod(env, vt_class, decode_png_method, png);
  (*env)->DeleteLocalRef(env, png);
  if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return false; }
  if (!decoded) return false;
  bool ok = false;
  jsize words = (*env)->GetArrayLength(env, decoded);
  jint *argb = words >= 2 ? (*env)->GetIntArrayElements(env, decoded, NULL) : NULL;
  if (!argb && words >= 2 && (*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
  if (argb) {
    uint32_t width = (uint32_t)argb[0], height = (uint32_t)argb[1];
    uint64_t count64 = (uint64_t)width * (uint64_t)height;
    uint8_t *rgba = NULL;
    if (width && height && count64 <= SIZE_MAX / 4u && count64 == (uint64_t)(words - 2) &&
        (rgba = ghostty_alloc(allocator, (size_t)count64 * 4u))) {
      size_t count = (size_t)count64;
      for (size_t i = 0; i < count; i++) {
        uint32_t c = (uint32_t)argb[2 + i];
        rgba[i * 4] = (uint8_t)(c >> 16);
        rgba[i * 4 + 1] = (uint8_t)(c >> 8);
        rgba[i * 4 + 2] = (uint8_t)c;
        rgba[i * 4 + 3] = (uint8_t)(c >> 24);
      }
      out->width = width;
      out->height = height;
      out->data = rgba;
      out->data_len = count * 4u;
      ok = true;
    }
    (*env)->ReleaseIntArrayElements(env, decoded, argb, JNI_ABORT);
  }
  (*env)->DeleteLocalRef(env, decoded);
  return ok;
}

// Runs once, from System.loadLibrary, before any terminal exists: ghostty_sys_set is process-wide
// and must not race a terminal in use.
JNIEXPORT jint JNI_OnLoad(JavaVM *loaded, void *reserved) {
  (void)reserved;
  JNIEnv *env = NULL;
  if ((*loaded)->GetEnv(loaded, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass local = (*env)->FindClass(env, "me/leaver/rexpocket/terminal/GhosttyVt");
  if (!local) return JNI_ERR;
  vt_class = (*env)->NewGlobalRef(env, local);
  (*env)->DeleteLocalRef(env, local);
  if (!vt_class) return JNI_ERR;
  decode_png_method = (*env)->GetStaticMethodID(env, vt_class, "decodePng", "([B)[I");
  if (!decode_png_method) goto fail;
  jclass bridge_cls = (*env)->FindClass(env, "me/leaver/rexpocket/terminal/GhosttyVt$ClipboardBridge");
  if (!bridge_cls) goto fail;
  clipboard_write_method = (*env)->GetMethodID(env, bridge_cls, "onWrite", "(I[B)Z");
  clipboard_read_method = (*env)->GetMethodID(env, bridge_cls, "onRead", "(IZ)[B");
  clipboard_reply_method = (*env)->GetMethodID(env, bridge_cls, "onReply", "([B)V");
  (*env)->DeleteLocalRef(env, bridge_cls);
  if (!clipboard_write_method || !clipboard_read_method || !clipboard_reply_method) goto fail;
  vm = loaded;
  if (ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, (const void *)decode_png) != 0) goto fail;
  return JNI_VERSION_1_6;
fail:
  (*env)->DeleteGlobalRef(env, vt_class);
  vt_class = NULL;
  return JNI_ERR;
}

static jbyteArray to_bytes(JNIEnv *env, const void *data, size_t len) {
  if (len > 0x7fffffffu || (len > 0 && !data)) return NULL;
  jbyteArray out = (*env)->NewByteArray(env, (jsize)len);
  if (!out) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return NULL;
  }
  if (len) (*env)->SetByteArrayRegion(env, out, 0, (jsize)len, (const jbyte *)data);
  return out;
}

static jlong wrap_terminal(RpTerminal *t) {
  if (!t) return 0;
  JniTerminal *jt = calloc(1, sizeof(*jt));
  if (!jt) { rp_free(t); return 0; }
  jt->term = t;
  return (jlong)(intptr_t)jt;
}

static void free_row_cache(JniTerminal *jt) {
  if (!jt || !jt->row_cache) return;
  for (uint16_t i = 0; i < jt->cached_rows; i++) free(jt->row_cache[i].words);
  free(jt->row_cache);
  jt->row_cache = NULL;
  jt->cached_rows = 0;
  jt->cache_valid = 0;
}

JNIEXPORT jlong JNICALL FN(nativeCreate)(JNIEnv *env, jclass cls, jint cols, jint rows) {
  (void)env; (void)cls;
  RpTerminal *t = NULL;
  if (cols <= 0 || rows <= 0 || cols > 0xffff || rows > 0xffff) return 0;
  return rp_new((uint16_t)cols, (uint16_t)rows, &t) == 0 ? wrap_terminal(t) : 0;
}

// ---- Incremental snapshot decoding ------------------------------------------------------------
#define DECODER(h) ((RpDecoder *)(intptr_t)(h))

JNIEXPORT jlong JNICALL FN(nativeDecoderNew)(JNIEnv *env, jclass cls) {
  (void)env; (void)cls;
  RpDecoder *d = NULL;
  return rp_decoder_new(&d) == 0 ? (jlong)(intptr_t)d : 0;
}

JNIEXPORT jint JNICALL FN(nativeDecoderFeed)(JNIEnv *env, jclass cls, jlong handle,
                                             jbyteArray bytes, jint offset, jint length) {
  (void)cls;
  if (!handle || !bytes) return RP_DECODER_INVALID;
  jsize total = (*env)->GetArrayLength(env, bytes);
  if (offset < 0 || length < 0 || offset > total || length > total - offset) return RP_DECODER_INVALID;
  RpDecoder *d = DECODER(handle);
  int status = rp_decoder_status(d);
  if (length == 0 || status == RP_DECODER_INVALID || status == RP_DECODER_COMPLETE) return status;
  uint8_t *dst = rp_decoder_reserve(d, (size_t)length);
  if (!dst) return RP_DECODER_INVALID;
  (*env)->GetByteArrayRegion(env, bytes, offset, length, (jbyte *)dst);
  if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionClear(env);
    return RP_DECODER_INVALID;
  }
  return rp_decoder_commit(d, (size_t)length);
}

JNIEXPORT jlong JNICALL FN(nativeDecoderReady)(JNIEnv *env, jclass cls, jlong handle) {
  (void)env; (void)cls;
  if (!handle) return 0;
  // Allocate wrapper first so OOM never frees the borrowed RpTerminal while RpDecoder is live.
  JniTerminal *jt = calloc(1, sizeof(*jt));
  if (!jt) return 0;
  // Not a critical region: ready() may decode embedded Kitty PNG images via JNI callback.
  RpTerminal *t = rp_decoder_ready(DECODER(handle));
  if (!t) {
    free(jt);
    return 0;
  }
  jt->term = t;
  return (jlong)(intptr_t)jt;
}

JNIEXPORT jint JNICALL FN(nativeDecoderNext)(JNIEnv *env, jclass cls, jlong handle, jint max_pages) {
  (void)env; (void)cls;
  if (!handle) return RP_HISTORY_FAILED;
  return rp_decoder_next(DECODER(handle), max_pages);
}

JNIEXPORT void JNICALL FN(nativeDecoderFree)(JNIEnv *env, jclass cls, jlong handle) {
  (void)env; (void)cls;
  rp_decoder_free(DECODER(handle));
}

JNIEXPORT void JNICALL FN(nativeFree)(JNIEnv *env, jclass cls, jlong handle) {
  (void)env; (void)cls;
  JniTerminal *jt = JNI_TERM(handle);
  if (!jt) return;
  free_row_cache(jt);
  free(jt->cached_images.words);
  rp_free(jt->term);
  free(jt);
}

typedef struct {
  JNIEnv *env;
  jobject clipboard;
} WriteCtx;

static int jni_clipboard_write(void *userdata, int location, const uint8_t *data, size_t len) {
  WriteCtx *ctx = userdata;
  if (!ctx || !ctx->clipboard || len > 0x7fffffff) return 0;
  JNIEnv *env = ctx->env;
  jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
  if (!arr) { (*env)->ExceptionClear(env); return 0; }
  if (len > 0) (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)data);
  jboolean ok = (*env)->CallBooleanMethod(env, ctx->clipboard, clipboard_write_method, (jint)location, arr);
  (*env)->DeleteLocalRef(env, arr);
  if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return 0; }
  return ok ? 1 : 0;
}

static int jni_clipboard_read(void *userdata, int location, int list_only,
                              uint8_t **out_data, size_t *out_len) {
  WriteCtx *ctx = userdata;
  *out_data = NULL;
  *out_len = 0;
  if (!ctx || !ctx->clipboard) return 0;
  JNIEnv *env = ctx->env;
  jbyteArray arr = (jbyteArray)(*env)->CallObjectMethod(
      env, ctx->clipboard, clipboard_read_method, (jint)location, list_only ? JNI_TRUE : JNI_FALSE);
  if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return 0; }
  if (!arr) return 0;
  if (list_only) {
    (*env)->DeleteLocalRef(env, arr);
    return 1;
  }
  jsize len = (*env)->GetArrayLength(env, arr);
  if (len <= 0 || (size_t)len > RP_CLIPBOARD_MAX_BYTES) {
    (*env)->DeleteLocalRef(env, arr);
    return 0;
  }
  uint8_t *buf = malloc((size_t)len);
  if (!buf) {
    (*env)->DeleteLocalRef(env, arr);
    return 0;
  }
  (*env)->GetByteArrayRegion(env, arr, 0, len, (jbyte *)buf);
  (*env)->DeleteLocalRef(env, arr);
  if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionClear(env);
    free(buf);
    return 0;
  }
  *out_data = buf;
  *out_len = (size_t)len;
  return 1;
}

static void jni_pty_reply(void *userdata, const uint8_t *bytes, size_t len) {
  WriteCtx *ctx = userdata;
  if (!ctx || !ctx->clipboard || !bytes || len == 0 || len > 0x7fffffff) return;
  JNIEnv *env = ctx->env;
  jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
  if (!arr) { (*env)->ExceptionClear(env); return; }
  (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)bytes);
  (*env)->CallVoidMethod(env, ctx->clipboard, clipboard_reply_method, arr);
  (*env)->DeleteLocalRef(env, arr);
  if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

JNIEXPORT jint JNICALL FN(nativeWrite)(JNIEnv *env, jclass cls, jlong handle, jbyteArray data,
                                       jint offset, jint length, jobject clipboard) {
  (void)cls;
  if (!handle || !data) return GHOSTTY_INVALID_VALUE;
  jsize total = (*env)->GetArrayLength(env, data);
  if (offset < 0 || length < 0 || offset > total || length > total - offset) {
    return GHOSTTY_INVALID_VALUE;
  }
  if (length == 0) return 0;
  // Copy only the requested slice so chunked feedOutput cannot copy the full array per chunk, and
  // avoid pinning the JVM array while rp_write may call back into Java for PNG decode or clipboard.
  uint8_t stack_buf[16384];
  uint8_t *buf = stack_buf;
  uint8_t *heap_buf = NULL;
  if ((size_t)length > sizeof(stack_buf)) {
    heap_buf = (uint8_t *)malloc((size_t)length);
    if (!heap_buf) return GHOSTTY_OUT_OF_MEMORY;
    buf = heap_buf;
  }
  (*env)->GetByteArrayRegion(env, data, offset, length, (jbyte *)buf);
  if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionClear(env);
    free(heap_buf);
    return GHOSTTY_INVALID_VALUE;
  }
  WriteCtx ctx = {.env = env, .clipboard = clipboard};
  RpWriteCallbacks cb = {0};
  if (clipboard) {
    cb.clipboard_write = jni_clipboard_write;
    cb.clipboard_read = jni_clipboard_read;
    cb.pty_reply = jni_pty_reply;
  }
  rp_write(TERM(handle), buf, (size_t)length, clipboard ? &cb : NULL, &ctx);
  free(heap_buf);
  return 0;
}

JNIEXPORT jint JNICALL FN(nativeResize)(JNIEnv *env, jclass cls, jlong handle, jint cols, jint rows, jint cw, jint ch) {
  (void)env; (void)cls;
  if (!handle || cols <= 0 || rows <= 0 || cols > 0xffff || rows > 0xffff) return GHOSTTY_INVALID_VALUE;
  return rp_resize(TERM(handle), (uint16_t)cols, (uint16_t)rows, cw > 0 ? (uint32_t)cw : 1, ch > 0 ? (uint32_t)ch : 1);
}

// which: 0 foreground, 1 background; argb's alpha is ignored.
JNIEXPORT jint JNICALL FN(nativeSetColor)(JNIEnv *env, jclass cls, jlong handle, jint which, jint argb) {
  (void)env; (void)cls;
  if (!handle) return GHOSTTY_INVALID_VALUE;
  uint8_t rgb[3] = {(uint8_t)(argb >> 16), (uint8_t)(argb >> 8), (uint8_t)argb};
  return rp_color(TERM(handle), which, rgb);
}

// Sets default palette entries 0..n-1 (ARGB, alpha ignored); null or empty resets to built-in defaults.
JNIEXPORT jint JNICALL FN(nativeSetPalette)(JNIEnv *env, jclass cls, jlong handle, jintArray argb) {
  (void)cls;
  if (!handle) return GHOSTTY_INVALID_VALUE;
  if (!argb) return rp_palette(TERM(handle), NULL, 0);
  jsize len = (*env)->GetArrayLength(env, argb);
  if (len <= 0) return rp_palette(TERM(handle), NULL, 0);
  size_t count = (size_t)len > 256 ? 256 : (size_t)len;
  uint8_t rgb[256 * 3];
  jint *elems = (*env)->GetIntArrayElements(env, argb, NULL);
  if (!elems) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return GHOSTTY_OUT_OF_MEMORY;
  }
  for (size_t i = 0; i < count; i++) {
    uint32_t c = (uint32_t)elems[i];
    rgb[i * 3] = (uint8_t)(c >> 16);
    rgb[i * 3 + 1] = (uint8_t)(c >> 8);
    rgb[i * 3 + 2] = (uint8_t)c;
  }
  (*env)->ReleaseIntArrayElements(env, argb, elems, JNI_ABORT);
  return rp_palette(TERM(handle), rgb, count);
}

JNIEXPORT jint JNICALL FN(nativeSetCursorDefaults)(JNIEnv *env, jclass cls, jlong handle, jint style, jboolean blink) {
  (void)env; (void)cls;
  if (!handle) return GHOSTTY_INVALID_VALUE;
  return rp_cursor_defaults(TERM(handle), style, blink ? 1 : 0);
}

JNIEXPORT void JNICALL FN(nativeScroll)(JNIEnv *env, jclass cls, jlong handle, jint lines) {
  (void)env; (void)cls;
  if (!handle) return;
  rp_scroll(TERM(handle), lines, 0);
}

JNIEXPORT void JNICALL FN(nativeScrollToBottom)(JNIEnv *env, jclass cls, jlong handle) {
  (void)env; (void)cls;
  if (!handle) return;
  rp_scroll(TERM(handle), 0, 1);
}

JNIEXPORT void JNICALL FN(nativeScrollPrompt)(JNIEnv *env, jclass cls, jlong handle, jint delta) {
  (void)env; (void)cls;
  if (!handle || delta == 0) return;
  rp_scroll_prompt(TERM(handle), delta);
}

JNIEXPORT jbyteArray JNICALL FN(nativeFocus)(JNIEnv *env, jclass cls, jlong handle, jboolean gained) {
  (void)cls;
  if (!handle) return NULL;
  uint8_t out[16];
  size_t len = 0;
  if (rp_focus(TERM(handle), gained ? 1 : 0, out, sizeof(out), &len) != 0 || len == 0) return NULL;
  jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
  if (!arr) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return NULL;
  }
  (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)out);
  return arr;
}

// ---- Frame -------------------------------------------------------------------------------------
// One int[]: HEADER words, then per emitted cell CELL_WORDS + codepoints, then IMAGE_WORDS per
// image. Cells come row by row, left to right, omitting default blank cells (pre-filled on parse).
// The layout is read by TerminalFrame.kt.
#define HEADER 17
#define CELL_WORDS 5
#define IMAGE_WORDS 15
#define MAX_IMAGE_PIXELS (4u * 1000u * 1000u)

static int reserve(Packed *p, size_t n) {
  if (p->failed) return 0;
  size_t max_words = SIZE_MAX / sizeof(int32_t);
  if (n > max_words - p->len) { p->failed = 1; return 0; }
  size_t needed = p->len + n;
  if (needed > p->cap) {
    size_t cap = p->cap ? p->cap : 256;
    while (cap < needed) {
      cap = (cap > max_words / 2u) ? needed : cap * 2u;
    }
    int32_t *next = realloc(p->words, cap * sizeof(*next));
    if (!next) { p->failed = 1; return 0; }
    p->words = next;
    p->cap = cap;
  }
  return 1;
}

static int push(Packed *p, const int32_t *v, size_t n) {
  if (!reserve(p, n)) return 0;
  memcpy(p->words + p->len, v, n * sizeof(*v));
  p->len += n;
  return 1;
}

typedef struct {
  JniTerminal *jt;
  const RpFrame *frame;
  Packed *active_row;
  int images_rebuilt;
  int failed;
} FrameOut;

#define RP_CELL_STYLE_MASK (RP_CELL_BOLD | RP_CELL_ITALIC | RP_CELL_FAINT | RP_CELL_INVERSE | \
                            RP_CELL_INVISIBLE | RP_CELL_STRIKETHROUGH | RP_CELL_UNDERLINE | \
                            RP_CELL_OVERLINE | RP_CELL_BLINK | RP_CELL_UNDERLINE_STYLE_MASK | \
                            RP_CELL_HAS_UL_COLOR | RP_CELL_FG_DEFAULT | RP_CELL_BG_DEFAULT)
#define RP_CELL_DEFAULT_STYLE (RP_CELL_FG_DEFAULT | RP_CELL_BG_DEFAULT)

static int32_t argb(const uint8_t *c) { return (int32_t)(0xff000000u | (uint32_t)c[0] << 16 | (uint32_t)c[1] << 8 | c[2]); }

static void on_row(void *userdata, uint16_t y) {
  FrameOut *out = (FrameOut *)userdata;
  JniTerminal *jt = out->jt;
  if (out->failed) return;
  uint16_t need = out->frame->rows > y ? out->frame->rows : (uint16_t)(y + 1);
  if (need > jt->cached_rows) {
    // Grow row cache once to the full viewport height on first visit or expansion.
    Packed *next = realloc(jt->row_cache, (size_t)need * sizeof(*next));
    if (!next) { out->failed = 1; return; }
    memset(next + jt->cached_rows, 0, (size_t)(need - jt->cached_rows) * sizeof(*next));
    jt->row_cache = next;
    jt->cached_rows = need;
  }
  Packed *row = &jt->row_cache[y];
  row->len = 0;
  row->cell_count = 0;
  row->dirty_gen = jt->frame_gen;
  row->failed = 0;
  out->active_row = row;
}

static void on_cell(void *userdata, uint16_t x, uint16_t y, const uint32_t *graphemes, size_t count,
                    const uint8_t *fg, const uint8_t *bg, const uint8_t *ul_color, uint32_t flags,
                    uint8_t width, uint8_t has_link) {
  // TerminalFrame.parse pre-fills the viewport with default blank cells, so omit unchanged ones.
  if (count == 0 && width == 1 && !has_link &&
      (flags & RP_CELL_STYLE_MASK) == RP_CELL_DEFAULT_STYLE &&
      (x != 0 || (flags & RP_CELL_WRAPPED) == 0)) {
    return;
  }
  FrameOut *out = (FrameOut *)userdata;
  Packed *p = out->active_row;
  if (!p || out->failed) return;
  size_t has_ul = (flags & RP_CELL_HAS_UL_COLOR) && ul_color ? 1u : 0u;
  size_t total = CELL_WORDS + has_ul + count;
  if (!reserve(p, total)) { out->failed = 1; return; }
  int32_t *dst = p->words + p->len;
  dst[0] = (int32_t)((uint32_t)x | (uint32_t)y << 16);
  dst[1] = (int32_t)flags;
  dst[2] = argb(fg);
  dst[3] = argb(bg);
  dst[4] = (int32_t)((uint32_t)width | (has_link ? 16u : 0u) | (uint32_t)count << 8);
  size_t cp_off = CELL_WORDS;
  if (has_ul) {
    dst[cp_off++] = argb(ul_color);
  }
  for (size_t i = 0; i < count; i++) dst[cp_off + i] = (int32_t)graphemes[i];
  p->len += total;
  p->cell_count++;
}

// Image: id, generation (low, high), layer, z, column, row, offset x, offset y, width, height,
// source x, y, width, height. See RpImage.
static void on_image(void *userdata, const RpImage *image) {
  FrameOut *out = (FrameOut *)userdata;
  Packed *p = &out->jt->cached_images;
  if (!out->images_rebuilt) {
    p->len = 0;
    p->failed = 0;
    out->images_rebuilt = 1;
  }
  int32_t words[IMAGE_WORDS] = {
      (int32_t)image->image_id, (int32_t)(uint32_t)image->generation, (int32_t)(uint32_t)(image->generation >> 32),
      image->layer, image->z, image->column, image->row,
      (int32_t)image->offset_x, (int32_t)image->offset_y, (int32_t)image->width, (int32_t)image->height,
      (int32_t)image->source_x, (int32_t)image->source_y, (int32_t)image->source_width, (int32_t)image->source_height};
  push(p, words, IMAGE_WORDS);
}

// Header: columns, rows, cursor x, cursor y (-1 when hidden), default fg, default bg, scrollback
// total (rows), offset of the viewport (rows), rows visible, input flags, cell count, cursor style,
// image count (-1 when unchanged and not force_full), cell width px, cell height px, cursor
// blink, dirty mode (0=none, 1=partial with dirty-row list prefix, 2=full).
JNIEXPORT jintArray JNICALL FN(nativeFrame)(JNIEnv *env, jclass cls, jlong handle, jboolean force_full) {
  (void)cls;
  JniTerminal *jt = JNI_TERM(handle);
  if (!jt) return NULL;
  jt->frame_gen++;
  RpFrame frame;
  memset(&frame, 0, sizeof(frame));
  FrameOut out = {0};
  out.jt = jt;
  out.frame = &frame;
  int dirty = 2;
  int want_full = force_full || !jt->cache_valid;
  int r = rp_frame(jt->term, &frame, want_full, &dirty, on_row, on_cell,
                   jt->images_valid, jt->images_gen, on_image, &out);
  if (r != 0 || out.failed || jt->cached_images.failed) {
    jt->cache_valid = 0;
    jt->images_valid = 0;
    jt->cached_images.len = 0;
    jt->cached_images.failed = 0;
    return NULL;
  }
  int images_changed = !jt->images_valid || frame.images_generation != jt->images_gen || want_full;
  if (!jt->images_valid || frame.images_generation != jt->images_gen) {
    if (!out.images_rebuilt) jt->cached_images.len = 0;
    jt->images_gen = frame.images_generation;
    jt->images_valid = 1;
  }
  if (dirty == 2) {
    // Trim any excess cached rows if the viewport shrank.
    for (uint16_t i = frame.rows; i < jt->cached_rows; i++) free(jt->row_cache[i].words);
    jt->cached_rows = frame.rows;
  }
  if (frame.rows > jt->cached_rows || (frame.rows > 0 && !jt->row_cache)) {
    free_row_cache(jt);
    jt->cache_valid = 0;
    jt->images_valid = 0;
    return NULL;
  }
  jt->cache_valid = 1;
  int emit_dirty = want_full ? 2 : dirty;

  size_t dirty_row_count = 0;
  size_t total_cells = 0;
  size_t cell_words = 0;
  if (emit_dirty == 2) {
    for (uint16_t y = 0; y < frame.rows; y++) {
      cell_words += jt->row_cache[y].len;
      total_cells += jt->row_cache[y].cell_count;
    }
  } else if (emit_dirty == 1) {
    for (uint16_t y = 0; y < frame.rows; y++) {
      if (jt->row_cache[y].dirty_gen == jt->frame_gen) {
        dirty_row_count++;
        cell_words += jt->row_cache[y].len;
        total_cells += jt->row_cache[y].cell_count;
      }
    }
    if (dirty_row_count == 0) emit_dirty = 0;
  }
  size_t dirty_prefix = (emit_dirty == 1) ? (1u + dirty_row_count) : 0u;
  size_t image_words = images_changed ? jt->cached_images.len : 0u;
  size_t total_words = HEADER + dirty_prefix + cell_words + image_words;
  int32_t image_count = images_changed ? (int32_t)(jt->cached_images.len / IMAGE_WORDS) : -1;
  int32_t header[HEADER] = {
      frame.columns,
      frame.rows,
      frame.cursor_visible ? frame.cursor_x : -1,
      frame.cursor_visible ? frame.cursor_y : -1,
      argb(frame.foreground),
      argb(frame.background),
      (int32_t)frame.scroll_total,
      (int32_t)frame.scroll_offset,
      (int32_t)frame.scroll_visible,
      frame.input_flags,
      (int32_t)total_cells,
      frame.cursor_style,
      image_count,
      (int32_t)frame.cell_width_px,
      (int32_t)frame.cell_height_px,
      frame.cursor_blinking ? 1 : 0,
      emit_dirty,
  };
  if (total_words > 0x7fffffffu) {
    jt->cache_valid = 0;
    jt->images_valid = 0;
    return NULL;
  }
  jintArray words = (*env)->NewIntArray(env, (jsize)total_words);
  if (!words) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    jt->cache_valid = 0;
    jt->images_valid = 0;
    return NULL;
  }
  int32_t *dst = (int32_t *)(*env)->GetPrimitiveArrayCritical(env, words, NULL);
  if (dst) {
    memcpy(dst, header, HEADER * sizeof(int32_t));
    size_t pos = HEADER;
    if (emit_dirty == 1) {
      dst[pos++] = (int32_t)dirty_row_count;
      for (uint16_t y = 0; y < frame.rows; y++) {
        if (jt->row_cache[y].dirty_gen == jt->frame_gen) dst[pos++] = (int32_t)y;
      }
      for (uint16_t y = 0; y < frame.rows; y++) {
        Packed *row = &jt->row_cache[y];
        if (row->dirty_gen == jt->frame_gen && row->len) {
          memcpy(dst + pos, row->words, row->len * sizeof(int32_t));
          pos += row->len;
        }
      }
    } else if (emit_dirty == 2) {
      for (uint16_t y = 0; y < frame.rows; y++) {
        Packed *row = &jt->row_cache[y];
        if (row->len) {
          memcpy(dst + pos, row->words, row->len * sizeof(int32_t));
          pos += row->len;
        }
      }
    }
    if (image_words) {
      memcpy(dst + pos, jt->cached_images.words, image_words * sizeof(int32_t));
    }
    (*env)->ReleasePrimitiveArrayCritical(env, words, dst, 0);
  } else {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    jsize offset = 0;
    (*env)->SetIntArrayRegion(env, words, offset, HEADER, header);
    offset += HEADER;
    if (emit_dirty == 1) {
      int32_t cnt = (int32_t)dirty_row_count;
      (*env)->SetIntArrayRegion(env, words, offset++, 1, &cnt);
      for (uint16_t y = 0; y < frame.rows; y++) {
        if (jt->row_cache[y].dirty_gen == jt->frame_gen) {
          int32_t row_y = (int32_t)y;
          (*env)->SetIntArrayRegion(env, words, offset++, 1, &row_y);
        }
      }
      for (uint16_t y = 0; y < frame.rows; y++) {
        Packed *row = &jt->row_cache[y];
        if (row->dirty_gen == jt->frame_gen && row->len) {
          (*env)->SetIntArrayRegion(env, words, offset, (jsize)row->len, row->words);
          offset += (jsize)row->len;
        }
      }
    } else if (emit_dirty == 2) {
      for (uint16_t y = 0; y < frame.rows; y++) {
        Packed *row = &jt->row_cache[y];
        if (row->len) {
          (*env)->SetIntArrayRegion(env, words, offset, (jsize)row->len, row->words);
          offset += (jsize)row->len;
        }
      }
    }
    if (image_words) {
      (*env)->SetIntArrayRegion(env, words, offset, (jsize)image_words, jt->cached_images.words);
    }
  }
  return words;
}

static void convert_pixels_argb(int32_t *dst, const uint8_t *px, size_t count, size_t bpp) {
  switch (bpp) {
    case 4:
      for (size_t i = 0; i < count; i++) {
        const uint8_t *s = px + i * 4;
        dst[i] = (int32_t)((uint32_t)s[3] << 24 | (uint32_t)s[0] << 16 | (uint32_t)s[1] << 8 | s[2]);
      }
      break;
    case 3:
      for (size_t i = 0; i < count; i++) {
        const uint8_t *s = px + i * 3;
        dst[i] = (int32_t)(0xff000000u | (uint32_t)s[0] << 16 | (uint32_t)s[1] << 8 | s[2]);
      }
      break;
    case 2:
      for (size_t i = 0; i < count; i++) {
        const uint8_t *s = px + i * 2;
        uint32_t g = s[0];
        dst[i] = (int32_t)((uint32_t)s[1] << 24 | g << 16 | g << 8 | g);
      }
      break;
    default:
      for (size_t i = 0; i < count; i++) {
        uint32_t g = px[i];
        dst[i] = (int32_t)(0xff000000u | g << 16 | g << 8 | g);
      }
      break;
  }
}

typedef struct {
  uint32_t width;
  uint32_t height;
  size_t bpp;
  size_t count;
  uint8_t pixels[];
} RawImage;

// Copies a stored Kitty image's raw pixel bytes into a standalone native buffer so the caller can
// release TerminalSession.lock before allocating the Java IntArray and swizzling pixels.
// Returns 0 when absent, incomplete, above MAX_IMAGE_PIXELS, or on OOM.
JNIEXPORT jlong JNICALL FN(nativeImageCopy)(JNIEnv *env, jclass cls, jlong handle, jint image_id) {
  (void)env; (void)cls;
  if (!handle) return 0;
  uint32_t width = 0, height = 0;
  GhosttyKittyImageFormat format = 0;
  const uint8_t *px = NULL;
  size_t len = 0;
  if (rp_image_pixels(TERM(handle), (uint32_t)image_id, &width, &height, &format, &px, &len) != 0) return 0;
  size_t bpp = format == GHOSTTY_KITTY_IMAGE_FORMAT_RGBA ? 4 : format == GHOSTTY_KITTY_IMAGE_FORMAT_RGB ? 3
             : format == GHOSTTY_KITTY_IMAGE_FORMAT_GRAY_ALPHA ? 2 : format == GHOSTTY_KITTY_IMAGE_FORMAT_GRAY ? 1 : 0;
  uint64_t count64 = (uint64_t)width * (uint64_t)height;
  if (!bpp || !count64 || count64 > MAX_IMAGE_PIXELS || count64 * (uint64_t)bpp > (uint64_t)len) return 0;
  size_t raw_bytes = (size_t)(count64 * (uint64_t)bpp);
  if (raw_bytes > SIZE_MAX - sizeof(RawImage)) return 0;
  RawImage *raw = (RawImage *)malloc(sizeof(RawImage) + raw_bytes);
  if (!raw) return 0;
  raw->width = width;
  raw->height = height;
  raw->bpp = bpp;
  raw->count = (size_t)count64;
  memcpy(raw->pixels, px, raw_bytes);
  return (jlong)(intptr_t)raw;
}

// Converts a buffer returned by nativeImageCopy into ARGB pixels, writes [width, height] into
// out_dims, and unconditionally frees raw_handle.
JNIEXPORT jintArray JNICALL FN(nativeImageToArgb)(JNIEnv *env, jclass cls, jlong raw_handle, jintArray out_dims) {
  (void)cls;
  RawImage *raw = (RawImage *)(intptr_t)raw_handle;
  if (!raw) return NULL;
  if (!out_dims || (*env)->GetArrayLength(env, out_dims) < 2) {
    free(raw);
    return NULL;
  }
  size_t count = raw->count;
  jintArray out = (*env)->NewIntArray(env, (jsize)count);
  if (!out) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    free(raw);
    return NULL;
  }
  int32_t dims[2] = {(int32_t)raw->width, (int32_t)raw->height};
  (*env)->SetIntArrayRegion(env, out_dims, 0, 2, dims);
  // Convert in bounded chunks outside GetPrimitiveArrayCritical so GC is never paused during a large image.
  int32_t chunk[4096];
  size_t pos = 0;
  while (pos < count) {
    size_t n = count - pos;
    if (n > 4096) n = 4096;
    convert_pixels_argb(chunk, raw->pixels + pos * raw->bpp, n, raw->bpp);
    (*env)->SetIntArrayRegion(env, out, (jsize)pos, (jsize)n, chunk);
    pos += n;
  }
  free(raw);
  return out;
}

// ---- Input -------------------------------------------------------------------------------------
JNIEXPORT jbyteArray JNICALL FN(nativeWheel)(JNIEnv *env, jclass cls, jlong handle, jboolean down,
                                             jint col, jint row, jint cw, jint ch) {
  (void)cls;
  if (!handle) return NULL;
  uint8_t out[64];
  size_t len = 0;
  if (rp_wheel(TERM(handle), down, col, row, (uint32_t)cw, (uint32_t)ch, out, sizeof(out), &len) != 0) return NULL;
  return to_bytes(env, out, len);
}

JNIEXPORT jbyteArray JNICALL FN(nativeClick)(JNIEnv *env, jclass cls, jlong handle, jint col, jint row, jint cw, jint ch) {
  (void)cls;
  if (!handle) return NULL;
  uint8_t out[64];
  size_t len = 0;
  if (rp_click(TERM(handle), col, row, (uint32_t)cw, (uint32_t)ch, out, sizeof(out), &len) != 0) return NULL;
  return to_bytes(env, out, len);
}

// Encodes UTF-16 code units from a Java string into standard RFC-3629 UTF-8 (avoiding JNI's
// Modified UTF-8 surrogates and overlong NUL). Returns bytes written.
static size_t utf16_to_utf8(const jchar *src, jsize src_len, char *dst, size_t cap) {
  size_t out = 0;
  for (jsize i = 0; i < src_len; i++) {
    uint32_t cp = src[i];
    if (cp >= 0xd800u && cp <= 0xdbffu && i + 1 < src_len &&
        src[i + 1] >= 0xdc00u && src[i + 1] <= 0xdfffu) {
      cp = 0x10000u + (((cp - 0xd800u) << 10) | ((uint32_t)src[i + 1] - 0xdc00u));
      i++;
    } else if (cp >= 0xd800u && cp <= 0xdfffu) {
      cp = 0xfffdu;
    }
    if (cp <= 0x7fu) {
      if (out + 1 > cap) break;
      dst[out++] = (char)cp;
    } else if (cp <= 0x7ffu) {
      if (out + 2 > cap) break;
      dst[out++] = (char)(0xc0u | (cp >> 6));
      dst[out++] = (char)(0x80u | (cp & 0x3fu));
    } else if (cp <= 0xffffu) {
      if (out + 3 > cap) break;
      dst[out++] = (char)(0xe0u | (cp >> 12));
      dst[out++] = (char)(0x80u | ((cp >> 6) & 0x3fu));
      dst[out++] = (char)(0x80u | (cp & 0x3fu));
    } else {
      if (out + 4 > cap) break;
      dst[out++] = (char)(0xf0u | (cp >> 18));
      dst[out++] = (char)(0x80u | ((cp >> 12) & 0x3fu));
      dst[out++] = (char)(0x80u | ((cp >> 6) & 0x3fu));
      dst[out++] = (char)(0x80u | (cp & 0x3fu));
    }
  }
  return out;
}

// Null when the key is not one the terminal encodes; empty when it encodes to nothing.
JNIEXPORT jbyteArray JNICALL FN(nativeKey)(JNIEnv *env, jclass cls, jlong handle, jint keycode,
                                           jboolean repeat, jint meta, jstring text) {
  (void)cls;
  if (!handle) return NULL;
  char utf8[64];
  size_t utf8_len = 0;
  if (text) {
    jsize chars_len = (*env)->GetStringLength(env, text);
    if (chars_len > 0) {
      const jchar *chars = (*env)->GetStringChars(env, text, NULL);
      if (!chars) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return NULL;
      }
      utf8_len = utf16_to_utf8(chars, chars_len, utf8, sizeof(utf8));
      (*env)->ReleaseStringChars(env, text, chars);
    }
  }
  uint8_t out[128];
  size_t len = 0;
  if (rp_key(TERM(handle), keycode, repeat, meta, utf8, utf8_len, out, sizeof(out), &len) != 0) return NULL;
  return to_bytes(env, out, len);
}

// The link under a viewport cell, UTF-8; null when there is none.
JNIEXPORT jbyteArray JNICALL FN(nativeHyperlinkAt)(JNIEnv *env, jclass cls, jlong handle, jint col, jint row) {
  (void)cls;
  if (!handle) return NULL;
  uint8_t small[512];
  size_t len = 0;
  int r = rp_hyperlink(TERM(handle), col, row, small, sizeof(small), &len);
  if (r == 0) return len ? to_bytes(env, small, len) : NULL;
  if (r != GHOSTTY_OUT_OF_SPACE || len == 0 || len > 65536) return NULL;
  uint8_t *big = malloc(len);
  if (!big) return NULL;
  jbyteArray out = NULL;
  if (rp_hyperlink(TERM(handle), col, row, big, len, &len) == 0 && len) out = to_bytes(env, big, len);
  free(big);
  return out;
}

JNIEXPORT jbyteArray JNICALL FN(nativeFormatSelection)(JNIEnv *env, jclass cls, jlong handle,
                                                       jint start_col, jint start_row, jint end_col, jint end_row) {
  (void)cls;
  if (!handle || start_row < 0 || end_row < 0) return NULL;
  uint8_t *ptr = NULL;
  size_t len = 0;
  int r = rp_format_selection(TERM(handle), start_col, (uint32_t)start_row, end_col, (uint32_t)end_row, &ptr, &len);
  jbyteArray out = (r == 0) ? to_bytes(env, ptr, len) : NULL;
  if (ptr) rp_free_formatted(ptr, len);
  return out;
}

JNIEXPORT jintArray JNICALL FN(nativeSelectOutput)(JNIEnv *env, jclass cls, jlong handle, jint col, jint row) {
  (void)cls;
  if (!handle || row < 0) return NULL;
  uint32_t bounds[4] = {0};
  if (rp_select_output(TERM(handle), col, (uint32_t)row, bounds) != 0) return NULL;
  jint out_vals[4] = {(jint)bounds[0], (jint)bounds[1], (jint)bounds[2], (jint)bounds[3]};
  jintArray out = (*env)->NewIntArray(env, 4);
  if (!out) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return NULL;
  }
  (*env)->SetIntArrayRegion(env, out, 0, 4, out_vals);
  return out;
}
