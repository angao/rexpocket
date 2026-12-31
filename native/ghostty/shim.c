// Public libghostty-vt C ABI only. The JNI-facing ABI (shim.h) is deliberately
// small.
#include <limits.h>
#include <stdlib.h>
#include <string.h>

#include "shim.h"

typedef struct RpTerminal {
  GhosttyTerminal terminal;
  GhosttyRenderState render;
  GhosttyRenderStateRowIterator rows;
  GhosttyRenderStateRowCells cells;
  GhosttyRenderStateImageIterator images;
  GhosttyMouseEncoder mouse_encoder;
  GhosttyMouseEvent mouse_event;
  GhosttyKeyEncoder key_encoder;
  GhosttyKeyEvent key_event;
  RpWriteCallbacks callbacks;
  void *userdata;
  uint16_t last_cols, last_rows;
  uint8_t last_fg[3], last_bg[3];
  uint8_t has_frame;
  GhosttyCell blank_raw;
  uint8_t has_blank_raw;
  uint32_t *graphemes;
  size_t graphemes_cap;
} RpTerminal;

void rp_free(RpTerminal *t) {
  if (!t)
    return;
  free(t->graphemes);
  ghostty_key_event_free(t->key_event);
  ghostty_key_encoder_free(t->key_encoder);
  ghostty_mouse_event_free(t->mouse_event);
  ghostty_mouse_encoder_free(t->mouse_encoder);
  ghostty_render_state_image_iterator_free(t->images);
  ghostty_render_state_row_cells_free(t->cells);
  ghostty_render_state_row_iterator_free(t->rows);
  ghostty_render_state_free(t->render);
  ghostty_terminal_free(t->terminal);
  free(t);
}
static int ascii_eq_ignore_case(const uint8_t *a, size_t len, const char *b) {
  for (size_t i = 0; i < len; i++) {
    uint8_t ca = a[i];
    uint8_t cb = (uint8_t)b[i];
    if (cb == '\0')
      return 0;
    if (ca >= 'A' && ca <= 'Z')
      ca += 'a' - 'A';
    if (cb >= 'A' && cb <= 'Z')
      cb += 'a' - 'A';
    if (ca != cb)
      return 0;
  }
  return b[len] == '\0';
}
static int is_text_plain_mime(GhosttyString mime) {
  if (!mime.ptr || mime.len < 10)
    return 0;
  if (!ascii_eq_ignore_case(mime.ptr, 10, "text/plain"))
    return 0;
  return mime.len == 10 || mime.ptr[10] == ';';
}
static int wants_text_plain_mime(const GhosttyString *mimes, size_t mimes_len) {
  if (mimes_len == 0 || !mimes)
    return 1;
  for (size_t i = 0; i < mimes_len; i++) {
    GhosttyString m = mimes[i];
    if (is_text_plain_mime(m))
      return 1;
    if (m.ptr && (ascii_eq_ignore_case(m.ptr, m.len, "text/*") ||
                  ascii_eq_ignore_case(m.ptr, m.len, "*") ||
                  ascii_eq_ignore_case(m.ptr, m.len, "*/*"))) {
      return 1;
    }
  }
  return 0;
}
static int is_clipboard_pty_reply(const uint8_t *bytes, size_t len) {
  if (!bytes)
    return 0;
  if (len >= 5 && memcmp(bytes, "\x1b]52;", 5) == 0)
    return 1;
  if (len >= 7 && memcmp(bytes, "\x1b]5522;", 7) == 0)
    return 1;
  return 0;
}
static void on_write_pty(GhosttyTerminal terminal, void *userdata,
                         const uint8_t *bytes, size_t len) {
  (void)terminal;
  RpTerminal *t = userdata;
  if (t && t->callbacks.pty_reply && is_clipboard_pty_reply(bytes, len)) {
    t->callbacks.pty_reply(t->userdata, bytes, len);
  }
}
static void on_clipboard_write(GhosttyTerminal terminal, void *userdata,
                               const GhosttyClipboardWrite *write) {
  (void)terminal;
  RpTerminal *t = userdata;
  if (!t || !write || !t->callbacks.clipboard_write)
    return;
  GhosttyClipboardWriteReply reply =
      GHOSTTY_INIT_SIZED(GhosttyClipboardWriteReply);
  if (write->location != GHOSTTY_CLIPBOARD_LOCATION_STANDARD &&
      write->location != GHOSTTY_CLIPBOARD_LOCATION_SELECTION) {
    reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_UNSUPPORTED;
  } else if (write->contents_len == 0) {
    // Ignore clear requests on mobile so remote programs don't wipe the user's
    // clipboard.
    reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
  } else {
    const GhosttyClipboardContent *text = NULL;
    for (size_t i = 0; i < write->contents_len; i++) {
      if (is_text_plain_mime(write->contents[i].mime)) {
        text = &write->contents[i];
        break;
      }
    }
    if (!text) {
      reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_UNSUPPORTED;
    } else if (text->data.len > RP_CLIPBOARD_MAX_BYTES) {
      reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_INVALID_DATA;
    } else if (text->data.len == 0) {
      reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
    } else {
      t->callbacks.clipboard_write(t->userdata, text->data.ptr, text->data.len);
      reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
    }
  }
  write->reply(write, &reply);
}
static void on_clipboard_read(GhosttyTerminal terminal, void *userdata,
                              const GhosttyClipboardRead *read) {
  (void)terminal;
  RpTerminal *t = userdata;
  if (!t || !read || !t->callbacks.clipboard_read)
    return;
  GhosttyClipboardReadReply reply =
      GHOSTTY_INIT_SIZED(GhosttyClipboardReadReply);
  uint8_t *owned = NULL;
  size_t owned_len = 0;
  GhosttyString text_mime = {.ptr = (const uint8_t *)"text/plain", .len = 10};
  GhosttyClipboardContent content;
  if (read->location != GHOSTTY_CLIPBOARD_LOCATION_STANDARD &&
      read->location != GHOSTTY_CLIPBOARD_LOCATION_SELECTION) {
    reply.result = GHOSTTY_CLIPBOARD_READ_RESULT_UNSUPPORTED;
  } else if (!read->list &&
             !wants_text_plain_mime(read->mimes, read->mimes_len)) {
    reply.result = GHOSTTY_CLIPBOARD_READ_RESULT_UNSUPPORTED;
  } else {
    int ok = t->callbacks.clipboard_read(t->userdata, read->list ? 1 : 0,
                                         &owned, &owned_len);
    if (owned && owned_len > RP_CLIPBOARD_MAX_BYTES) {
      reply.result = GHOSTTY_CLIPBOARD_READ_RESULT_IO_ERROR;
    } else if (read->list) {
      reply.result = GHOSTTY_CLIPBOARD_READ_RESULT_SUCCESS;
      if (ok) {
        reply.available = &text_mime;
        reply.available_len = 1;
      }
    } else {
      reply.result = GHOSTTY_CLIPBOARD_READ_RESULT_SUCCESS;
      if (ok && owned && owned_len > 0) {
        content.mime = text_mime;
        content.data.ptr = owned;
        content.data.len = owned_len;
        reply.contents = &content;
        reply.contents_len = 1;
      }
    }
  }
  read->reply(read, &reply);
  free(owned);
}
static int configure(RpTerminal *t) {
  size_t clip_limit = RP_CLIPBOARD_MAX_BYTES;
  int r = ghostty_terminal_set(t->terminal, GHOSTTY_TERMINAL_OPT_USERDATA, t);
  // WRITE_PTY only forwards clipboard protocol replies (OSC 52 read, OSC 5522);
  // all other terminal queries remain answered by the server's canonical
  // terminal.
  if (r == 0)
    r = ghostty_terminal_set(t->terminal, GHOSTTY_TERMINAL_OPT_WRITE_PTY,
                             (const void *)on_write_pty);
  if (r == 0)
    r = ghostty_terminal_set(t->terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE,
                             (const void *)on_clipboard_write);
  if (r == 0)
    r = ghostty_terminal_set(t->terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_READ,
                             (const void *)on_clipboard_read);
  if (r == 0)
    r = ghostty_terminal_set(t->terminal,
                             GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE_MAX_BYTES,
                             &clip_limit);
  const GhosttyTerminalData defaults[] = {
      GHOSTTY_TERMINAL_DATA_COLOR_FOREGROUND_DEFAULT,
      GHOSTTY_TERMINAL_DATA_COLOR_BACKGROUND_DEFAULT};
  const GhosttyTerminalOption color_options[] = {
      GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND,
      GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND};
  for (int i = 0; r == 0 && i < 2; i++) {
    GhosttyColorRgb value;
    int present = ghostty_terminal_get(t->terminal, defaults[i], &value);
    if (present == GHOSTTY_NO_VALUE) {
      value = (GhosttyColorRgb){i == 0 ? 255 : 0, i == 0 ? 255 : 0,
                                i == 0 ? 255 : 0};
      r = ghostty_terminal_set(t->terminal, color_options[i], &value);
    } else if (present != 0)
      r = present;
  }
  if (r == 0)
    r = ghostty_render_state_new(NULL, &t->render);
  if (r == 0)
    r = ghostty_render_state_row_iterator_new(NULL, &t->rows);
  if (r == 0)
    r = ghostty_render_state_row_cells_new(NULL, &t->cells);
  if (r == 0)
    r = ghostty_render_state_image_iterator_new(NULL, &t->images);
  return r;
}
int rp_new(uint16_t cols, uint16_t rows, RpTerminal **out) {
  *out = NULL;
  RpTerminal *t = calloc(1, sizeof(*t));
  if (!t)
    return GHOSTTY_OUT_OF_MEMORY;
  int r = ghostty_terminal_new(NULL, &t->terminal, cols, rows);
  if (r == 0)
    r = configure(t);
  if (r != 0) {
    rp_free(t);
    return r;
  }
  *out = t;
  return 0;
}
// ---- Incremental snapshot decoding
// ------------------------------------------------------------ Rex streams
// GHOSTSNP snapshots in arbitrary network chunks: envelope ("GHOSTSNP" + u16
// version), followed by records of [u16 tag, u32 payload_len, u32 crc,
// payload...]. Records before READY carry the active screen and VT state;
// records after READY carry scrollback newest-first until FINISH. We scan
// record boundaries as chunks arrive so libghostty decodes the screen as soon
// as READY lands, then restores scrollback pages incrementally once FINISH
// arrives.
enum {
  RP_SNAPSHOT_VERSION = 1,
  RP_TAG_READY = 5,
  RP_TAG_FINISH = 6,
  RP_ENVELOPE = 10,
  RP_RECORD_HEADER = 10,
};
#define RP_SNAPSHOT_MAX_RECORD (64u * 1024u * 1024u)

typedef enum {
  SCAN_MORE = 0,
  SCAN_READY,
  SCAN_COMPLETE,
  SCAN_INVALID,
} RpScanPhase;

typedef enum {
  HIST_PENDING = 0,
  HIST_ACTIVE,
  HIST_DONE,
  HIST_FAILED,
} RpHistoryPhase;

struct RpDecoder {
  uint8_t *bytes;
  size_t len, cap;
  size_t read;    // cursor consumed by libghostty's reader callback
  size_t scanned; // start of the next record whose full payload has not yet arrived
  GhosttySnapshotDecoder decoder;
  size_t limit;          // restored terminal's primary scrollback row limit (0 = unlimited)
  size_t primary_rows;   // primary scrollback rows restored so far
  int can_stop_at_limit; // 1 when no Kitty image pixels or alternate-screen history remain
  RpScanPhase scan;
  RpHistoryPhase history;
};

static bool decoder_read(void *userdata, uint8_t *buf, size_t len,
                         size_t *out_len) {
  RpDecoder *d = userdata;
  size_t avail = d->len - d->read;
  size_t n = avail < len ? avail : len;
  if (n > 0) {
    memcpy(buf, d->bytes + d->read, n);
    d->read += n;
  }
  *out_len = n;
  return true;
}

static void scan_snapshot_records(RpDecoder *d) {
  static const uint8_t magic[8] = {'G', 'H', 'O', 'S', 'T', 'S', 'N', 'P'};
  if (d->scanned == 0) {
    size_t check = d->len < sizeof(magic) ? d->len : sizeof(magic);
    if (check > 0 && memcmp(d->bytes, magic, check) != 0) {
      d->scan = SCAN_INVALID;
      return;
    }
    if (d->len < RP_ENVELOPE)
      return;
    uint16_t version =
        (uint16_t)((uint16_t)d->bytes[8] | ((uint16_t)d->bytes[9] << 8));
    if (version != RP_SNAPSHOT_VERSION) {
      d->scan = SCAN_INVALID;
      return;
    }
    d->scanned = RP_ENVELOPE;
  }
  while (d->scan != SCAN_COMPLETE && d->scan != SCAN_INVALID &&
         d->len - d->scanned >= RP_RECORD_HEADER) {
    const uint8_t *p = d->bytes + d->scanned;
    uint16_t tag = (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
    uint32_t payload = (uint32_t)p[2] | ((uint32_t)p[3] << 8) |
                       ((uint32_t)p[4] << 16) | ((uint32_t)p[5] << 24);
    if (payload > RP_SNAPSHOT_MAX_RECORD ||
        (size_t)payload > SIZE_MAX - RP_RECORD_HEADER - d->scanned) {
      d->scan = SCAN_INVALID;
      return;
    }
    size_t end = d->scanned + RP_RECORD_HEADER + (size_t)payload;
    if (end > d->len)
      return;
    d->scanned = end;
    if (tag == RP_TAG_READY && d->scan == SCAN_MORE) {
      d->scan = SCAN_READY;
    } else if (tag == RP_TAG_FINISH) {
      d->scan = (d->scan == SCAN_READY) ? SCAN_COMPLETE : SCAN_INVALID;
    }
  }
}

int rp_decoder_new(RpDecoder **out) {
  *out = NULL;
  RpDecoder *d = calloc(1, sizeof(*d));
  if (!d)
    return GHOSTTY_OUT_OF_MEMORY;
  GhosttyReader reader = {.read = decoder_read, .userdata = d};
  int r = ghostty_snapshot_decoder_new(NULL, &d->decoder, reader);
  if (r != 0) {
    free(d);
    return r;
  }
  bool compress = true;
  ghostty_snapshot_decoder_set(
      d->decoder, GHOSTTY_SNAPSHOT_DECODER_OPT_COMPRESS_HISTORY, &compress);
  *out = d;
  return 0;
}

int rp_decoder_status(const RpDecoder *d) {
  if (!d || d->scan == SCAN_INVALID || d->history == HIST_FAILED)
    return RP_DECODER_INVALID;
  if (d->scan == SCAN_COMPLETE)
    return RP_DECODER_COMPLETE;
  if (d->scan == SCAN_READY)
    return RP_DECODER_READY;
  return RP_DECODER_MORE;
}

uint8_t *rp_decoder_reserve(RpDecoder *d, size_t len) {
  if (!d || d->scan == SCAN_INVALID || d->scan == SCAN_COMPLETE ||
      d->history == HIST_FAILED)
    return NULL;
  if (len > SIZE_MAX - d->len) {
    d->scan = SCAN_INVALID;
    return NULL;
  }
  size_t needed = d->len + len;
  if (needed > d->cap) {
    size_t cap = d->cap ? d->cap : 64u * 1024u;
    while (cap < needed) {
      cap = (cap > SIZE_MAX / 2u) ? needed : cap * 2u;
    }
    uint8_t *grown = realloc(d->bytes, cap);
    if (!grown) {
      d->scan = SCAN_INVALID;
      return NULL;
    }
    d->bytes = grown;
    d->cap = cap;
  }
  return d->bytes + d->len;
}

int rp_decoder_commit(RpDecoder *d, size_t len) {
  if (!d || d->scan == SCAN_INVALID || d->history == HIST_FAILED)
    return RP_DECODER_INVALID;
  d->len += len;
  scan_snapshot_records(d);
  return rp_decoder_status(d);
}

RpTerminal *rp_decoder_ready(RpDecoder *d) {
  if (!d || d->scan == SCAN_INVALID || d->scan == SCAN_MORE ||
      d->history != HIST_PENDING)
    return NULL;
  d->history = HIST_ACTIVE;
  RpTerminal *t = calloc(1, sizeof(*t));
  if (!t) {
    d->history = HIST_FAILED;
    return NULL;
  }
  if (ghostty_snapshot_decoder_ready(d->decoder, &t->terminal) != 0 ||
      !t->terminal) {
    d->history = HIST_FAILED;
    rp_free(t);
    return NULL;
  }
  if (configure(t) != 0) {
    // Release the decoder before freeing the terminal it now borrows.
    ghostty_snapshot_decoder_free(d->decoder);
    d->decoder = NULL;
    d->history = HIST_FAILED;
    rp_free(t);
    return NULL;
  }
  size_t limit = 0;
  if (ghostty_terminal_get(t->terminal,
                           GHOSTTY_TERMINAL_DATA_SCROLLBACK_MAX_LINES,
                           &limit) != 0) {
    limit = 0;
  }
  uint64_t kitty_primary = 0, kitty_alt = 0, alt_rows = 0;
  // Querying alternate-screen metadata returns GHOSTTY_NO_VALUE when the snapshot has no alternate
  // screen; treat that absence as 0 so primary-only snapshots honor the scrollback limit early-stop.
  int r_kp = ghostty_snapshot_decoder_get(
      d->decoder, GHOSTTY_SNAPSHOT_DECODER_DATA_KITTY_PENDING_BYTES_PRIMARY,
      &kitty_primary);
  int r_ka = ghostty_snapshot_decoder_get(
      d->decoder,
      GHOSTTY_SNAPSHOT_DECODER_DATA_KITTY_PENDING_BYTES_ALTERNATE,
      &kitty_alt);
  int r_ar = ghostty_snapshot_decoder_get(
      d->decoder, GHOSTTY_SNAPSHOT_DECODER_DATA_HISTORY_ROWS_ALTERNATE,
      &alt_rows);
  int can_stop =
      (r_kp == GHOSTTY_NO_VALUE || (r_kp == 0 && kitty_primary == 0)) &&
      (r_ka == GHOSTTY_NO_VALUE || (r_ka == 0 && kitty_alt == 0)) &&
      (r_ar == GHOSTTY_NO_VALUE || (r_ar == 0 && alt_rows == 0));
  d->limit = limit;
  d->can_stop_at_limit = can_stop;
  return t;
}

int rp_decoder_next(RpDecoder *d, int max_pages) {
  if (!d)
    return RP_HISTORY_FAILED;
  if (d->history == HIST_DONE)
    return RP_HISTORY_DONE;
  if (d->scan != SCAN_COMPLETE || d->history != HIST_ACTIVE)
    return RP_HISTORY_FAILED;
  if (max_pages <= 0)
    return 0;
  int rows = 0;
  for (int i = 0; i < max_pages; i++) {
    int r = ghostty_snapshot_decoder_next(d->decoder);
    if (r == GHOSTTY_NO_VALUE) {
      d->history = HIST_DONE;
      return rows > 0 ? rows : RP_HISTORY_DONE;
    }
    if (r != 0) {
      d->history = HIST_FAILED;
      return rows > 0 ? rows : RP_HISTORY_FAILED;
    }
    GhosttySnapshotDecoderProgressKind kind =
        GHOSTTY_SNAPSHOT_DECODER_PROGRESS_KIND_PAGE;
    ghostty_snapshot_decoder_get(
        d->decoder, GHOSTTY_SNAPSHOT_DECODER_DATA_PROGRESS_KIND, &kind);
    if (kind != GHOSTTY_SNAPSHOT_DECODER_PROGRESS_KIND_PAGE)
      continue;
    size_t n = 0;
    GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
    ghostty_snapshot_decoder_get(
        d->decoder, GHOSTTY_SNAPSHOT_DECODER_DATA_PROGRESS_ROWS, &n);
    ghostty_snapshot_decoder_get(
        d->decoder, GHOSTTY_SNAPSHOT_DECODER_DATA_PROGRESS_SCREEN, &screen);
    if (n > (size_t)(INT_MAX - rows))
      rows = INT_MAX;
    else
      rows += (int)n;
    if (screen == GHOSTTY_TERMINAL_SCREEN_PRIMARY)
      d->primary_rows += n;
    if (d->limit && d->can_stop_at_limit && d->primary_rows >= d->limit) {
      d->history = HIST_DONE;
      return rows;
    }
  }
  return rows;
}

void rp_decoder_free(RpDecoder *d) {
  if (!d)
    return;
  ghostty_snapshot_decoder_free(d->decoder);
  free(d->bytes);
  free(d);
}
void rp_write(RpTerminal *t, const uint8_t *bytes, size_t len,
              const RpWriteCallbacks *callbacks, void *userdata) {
  if (callbacks)
    t->callbacks = *callbacks;
  else
    memset(&t->callbacks, 0, sizeof(t->callbacks));
  t->userdata = userdata;
  ghostty_terminal_vt_write(t->terminal, bytes, len);
  memset(&t->callbacks, 0, sizeof(t->callbacks));
  t->userdata = NULL;
}
int rp_resize(RpTerminal *t, uint16_t cols, uint16_t rows, uint32_t cw,
              uint32_t ch) {
  return ghostty_terminal_resize(t->terminal, cols, rows, cw, ch);
}
int rp_color(RpTerminal *t, int which, const uint8_t *rgb) {
  const GhosttyTerminalOption options[] = {
      GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND,
      GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND};
  if (which < 0 || which > 1 || !rgb)
    return GHOSTTY_INVALID_VALUE;
  GhosttyColorRgb color = {rgb[0], rgb[1], rgb[2]};
  return ghostty_terminal_set(t->terminal, options[which], &color);
}

int rp_palette(RpTerminal *t, const uint8_t *rgb, size_t count) {
  if (!rgb || count == 0) {
    return ghostty_terminal_set(t->terminal, GHOSTTY_TERMINAL_OPT_COLOR_PALETTE,
                                NULL);
  }
  if (count > 256)
    count = 256;
  GhosttyColorRgb palette[256];
  ghostty_color_palette_default(palette);
  for (size_t i = 0; i < count; i++) {
    palette[i] = (GhosttyColorRgb){rgb[i * 3], rgb[i * 3 + 1], rgb[i * 3 + 2]};
  }
  return ghostty_terminal_set(t->terminal, GHOSTTY_TERMINAL_OPT_COLOR_PALETTE,
                              palette);
}

int rp_cursor_defaults(RpTerminal *t, int style, int blink) {
  GhosttyCursorStyle s;
  switch (style) {
  case GHOSTTY_CURSOR_STYLE_BAR:
  case GHOSTTY_CURSOR_STYLE_BLOCK:
  case GHOSTTY_CURSOR_STYLE_UNDERLINE:
  case GHOSTTY_CURSOR_STYLE_BLOCK_HOLLOW:
    s = (GhosttyCursorStyle)style;
    break;
  default:
    return GHOSTTY_INVALID_VALUE;
  }
  bool b = blink != 0;
  int r = ghostty_terminal_set(t->terminal,
                               GHOSTTY_TERMINAL_OPT_DEFAULT_CURSOR_STYLE, &s);
  if (r == 0)
    r = ghostty_terminal_set(t->terminal,
                             GHOSTTY_TERMINAL_OPT_DEFAULT_CURSOR_BLINK, &b);
  return r;
}

void rp_scroll(RpTerminal *t, int32_t lines, int bottom) {
  GhosttyTerminalScrollViewport behavior = {0};
  behavior.tag = bottom ? GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM
                        : GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA;
  behavior.value.delta = lines;
  ghostty_terminal_scroll_viewport(t->terminal, behavior);
}
void rp_scroll_prompt(RpTerminal *t, int32_t delta) {
  if (delta == 0)
    return;
  GhosttyTerminalScrollViewport behavior = {0};
  behavior.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA_PROMPT;
  behavior.value.delta_prompt = delta;
  ghostty_terminal_scroll_viewport(t->terminal, behavior);
}
int rp_focus(RpTerminal *t, int gained, uint8_t *out, size_t capacity,
             size_t *len) {
  *len = 0;
  GhosttyTerminalModeConfig focus = {.mode = GHOSTTY_MODE_FOCUS_EVENT};
  int r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_MODE, &focus);
  if (r != 0 || !focus.value)
    return r;
  return ghostty_focus_encode(
      gained ? GHOSTTY_FOCUS_GAINED : GHOSTTY_FOCUS_LOST, out, capacity, len);
}
static int rp_input_flags(RpTerminal *t, uint8_t *flags) {
  bool mouse = false;
  GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
  GhosttyTerminalModeConfig alt = {.mode = GHOSTTY_MODE_MOUSE_ALTERNATE_SCROLL};
  GhosttyTerminalModeConfig btn = {.mode = GHOSTTY_MODE_MOUSE_EVENT_BUTTON};
  GhosttyTerminalModeConfig any = {.mode = GHOSTTY_MODE_MOUSE_EVENT_ANY};
  int r = ghostty_terminal_get(t->terminal,
                               GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &mouse);
  if (r == 0)
    r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN,
                             &screen);
  if (r == 0)
    r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_MODE, &alt);
  if (r == 0 && mouse)
    r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_MODE, &btn);
  if (r == 0 && mouse && !btn.value)
    r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_MODE, &any);
  *flags =
      (mouse ? RP_INPUT_MOUSE : 0) |
      (screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE ? RP_INPUT_ALT_SCREEN : 0) |
      (alt.value ? RP_INPUT_ALT_SCROLL : 0) |
      ((mouse && (btn.value || any.value)) ? RP_INPUT_MOUSE_MOTION : 0);
  return r;
}
static int is_valid_utf8(const uint8_t *s, size_t len) {
  size_t i = 0;
  while (i < len) {
    uint8_t b0 = s[i];
    if (b0 < 0x80) {
      i += 1;
    } else if (b0 >= 0xC2 && b0 <= 0xDF) {
      if (i + 1 >= len || (s[i + 1] & 0xC0) != 0x80)
        return 0;
      i += 2;
    } else if (b0 >= 0xE0 && b0 <= 0xEF) {
      if (i + 2 >= len || (s[i + 1] & 0xC0) != 0x80 || (s[i + 2] & 0xC0) != 0x80)
        return 0;
      if ((b0 == 0xE0 && s[i + 1] < 0xA0) || (b0 == 0xED && s[i + 1] >= 0xA0))
        return 0;
      i += 3;
    } else if (b0 >= 0xF0 && b0 <= 0xF4) {
      if (i + 3 >= len || (s[i + 1] & 0xC0) != 0x80 ||
          (s[i + 2] & 0xC0) != 0x80 || (s[i + 3] & 0xC0) != 0x80)
        return 0;
      if ((b0 == 0xF0 && s[i + 1] < 0x90) || (b0 == 0xF4 && s[i + 1] >= 0x90))
        return 0;
      i += 4;
    } else {
      return 0;
    }
  }
  return 1;
}
static int rp_mouse_setup(RpTerminal *t, int col, int row, uint32_t cw,
                          uint32_t ch, bool any_button_pressed) {
  uint16_t cols = 0, rows = 0;
  int r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_COLS, &cols);
  if (r == 0)
    r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_ROWS, &rows);
  if (r == 0 && !t->mouse_encoder) {
    r = ghostty_mouse_encoder_new(NULL, &t->mouse_encoder);
    if (r == 0) {
      bool track_last_cell = true;
      r = ghostty_mouse_encoder_set(
          t->mouse_encoder, GHOSTTY_MOUSE_ENCODER_OPT_TRACK_LAST_CELL,
          &track_last_cell);
    }
  }
  if (r == 0 && !t->mouse_event)
    r = ghostty_mouse_event_new(NULL, &t->mouse_event);
  if (r != 0)
    return r;
  if (cols == 0 || rows == 0)
    return GHOSTTY_NO_VALUE;
  if (col < 0)
    col = 0;
  if (col >= cols)
    col = cols - 1;
  if (row < 0)
    row = 0;
  if (row >= rows)
    row = rows - 1;
  if (cw == 0)
    cw = 1;
  if (ch == 0)
    ch = 1;
  GhosttyMouseEncoderSize geometry =
      GHOSTTY_INIT_SIZED(GhosttyMouseEncoderSize);
  geometry.screen_width = cols * cw;
  geometry.screen_height = rows * ch;
  geometry.cell_width = cw;
  geometry.cell_height = ch;
  r = ghostty_mouse_encoder_set_from_terminal(t->mouse_encoder, t->terminal);
  if (r == 0)
    r = ghostty_mouse_encoder_set(t->mouse_encoder,
                                  GHOSTTY_MOUSE_ENCODER_OPT_SIZE, &geometry);
  if (r == 0)
    r = ghostty_mouse_encoder_set(
        t->mouse_encoder, GHOSTTY_MOUSE_ENCODER_OPT_ANY_BUTTON_PRESSED,
        &any_button_pressed);
  if (r == 0)
    r = ghostty_mouse_event_set_position(
        t->mouse_event,
        (GhosttyMousePosition){(col + .5f) * cw, (row + .5f) * ch});
  return r;
}
static int rp_mouse(RpTerminal *t, GhosttyMouseButton button, int release,
                    int col, int row, uint32_t cw, uint32_t ch, uint8_t *out,
                    size_t capacity, size_t *len) {
  *len = 0;
  int r = rp_mouse_setup(t, col, row, cw, ch, false);
  if (r == 0)
    r = ghostty_mouse_event_set_action(t->mouse_event,
                                       GHOSTTY_MOUSE_ACTION_PRESS);
  if (r == 0)
    r = ghostty_mouse_event_set_button(t->mouse_event, button);
  if (r == 0)
    r = ghostty_mouse_encoder_encode(t->mouse_encoder, t->mouse_event, out,
                                     capacity, len);
  if (r == 0 && release && *len <= capacity) {
    size_t tail = 0;
    r = ghostty_mouse_event_set_action(t->mouse_event,
                                       GHOSTTY_MOUSE_ACTION_RELEASE);
    if (r == 0)
      r = ghostty_mouse_encoder_encode(t->mouse_encoder, t->mouse_event,
                                       out + *len, capacity - *len, &tail);
    if (r == 0)
      *len += tail;
  }
  if (r == 0 && !is_valid_utf8(out, *len)) {
    // Rex's com.superlogical.terminal.write sends UTF-8 JSON strings. Legacy
    // X10 reports for cols/rows >= 95 emit raw bytes >= 0x80 that UTF-8
    // decoding would corrupt into U+FFFD + stray PTY bytes; drop them instead.
    *len = 0;
  }
  return r;
}
int rp_mouse_event(RpTerminal *t, int action, int col, int row, uint32_t cw,
                   uint32_t ch, uint8_t *out, size_t capacity, size_t *len) {
  *len = 0;
  GhosttyMouseAction ghostty_action;
  bool any_pressed;
  switch (action) {
  case RP_MOUSE_PRESS:
    ghostty_action = GHOSTTY_MOUSE_ACTION_PRESS;
    any_pressed = true;
    break;
  case RP_MOUSE_RELEASE:
    ghostty_action = GHOSTTY_MOUSE_ACTION_RELEASE;
    any_pressed = false;
    break;
  case RP_MOUSE_MOTION:
    ghostty_action = GHOSTTY_MOUSE_ACTION_MOTION;
    any_pressed = true;
    break;
  default:
    return GHOSTTY_INVALID_VALUE;
  }
  int r = rp_mouse_setup(t, col, row, cw, ch, any_pressed);
  if (r == 0 && action == RP_MOUSE_PRESS)
    r = ghostty_mouse_encoder_reset(t->mouse_encoder);
  if (r == 0)
    r = ghostty_mouse_event_set_action(t->mouse_event, ghostty_action);
  if (r == 0)
    r = ghostty_mouse_event_set_button(t->mouse_event,
                                       GHOSTTY_MOUSE_BUTTON_LEFT);
  if (r == 0)
    r = ghostty_mouse_encoder_encode(t->mouse_encoder, t->mouse_event, out,
                                     capacity, len);
  if (r == 0 && action == RP_MOUSE_RELEASE)
    ghostty_mouse_encoder_reset(t->mouse_encoder);
  if (r == 0 && !is_valid_utf8(out, *len))
    *len = 0;
  return r;
}
int rp_wheel(RpTerminal *t, int down, int col, int row, uint32_t cw,
             uint32_t ch, uint8_t *out, size_t capacity, size_t *len) {
  return rp_mouse(t,
                  down ? GHOSTTY_MOUSE_BUTTON_FIVE : GHOSTTY_MOUSE_BUTTON_FOUR,
                  0, col, row, cw, ch, out, capacity, len);
}
int rp_click(RpTerminal *t, int col, int row, uint32_t cw, uint32_t ch,
             uint8_t *out, size_t capacity, size_t *len) {
  return rp_mouse(t, GHOSTTY_MOUSE_BUTTON_LEFT, 1, col, row, cw, ch, out,
                  capacity, len);
}
// Every Kitty image the last update put on screen, in no particular order.
static int rp_images(RpTerminal *t, ImageFn callback, void *userdata) {
  int r = ghostty_render_state_get(
      t->render, GHOSTTY_RENDER_STATE_DATA_IMAGE_ITERATOR, &t->images);
  if (r != 0)
    return r;
  while (ghostty_render_state_image_iterator_next(t->images)) {
    GhosttyImageProtocol protocol = 0;
    r = ghostty_render_state_image_get(
        t->images, GHOSTTY_RENDER_STATE_IMAGE_DATA_PROTOCOL, &protocol);
    if (r != 0)
      return r;
    // A protocol a later libghostty adds is skipped, not drawn wrongly.
    if (protocol != GHOSTTY_IMAGE_PROTOCOL_KITTY)
      continue;
    RpImage image = {0};
    GhosttyImageLayer layer = 0;
    const GhosttyRenderStateImageData keys[] = {
        GHOSTTY_RENDER_STATE_IMAGE_DATA_IMAGE_ID,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_IMAGE_GENERATION,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_LAYER,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_Z,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_COL,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_ROW,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_CELL_OFFSET_X,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_CELL_OFFSET_Y,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_WIDTH,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_HEIGHT,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_X,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_Y,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_WIDTH,
        GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_HEIGHT,
    };
    void *values[] = {
        &image.image_id,
        &image.generation,
        &layer,
        &image.z,
        &image.column,
        &image.row,
        &image.offset_x,
        &image.offset_y,
        &image.width,
        &image.height,
        &image.source_x,
        &image.source_y,
        &image.source_width,
        &image.source_height,
    };
    r = ghostty_render_state_image_get_multi(
        t->images, sizeof(keys) / sizeof(keys[0]), keys, values, NULL);
    if (r != 0)
      return r;
    image.layer = (int32_t)layer;
    callback(userdata, &image);
  }
  return 0;
}

int rp_image_pixels(RpTerminal *t, uint32_t image_id, uint32_t *width,
                    uint32_t *height, GhosttyKittyImageFormat *format,
                    const uint8_t **pixels, size_t *len) {
  GhosttyKittyGraphics graphics = NULL;
  int r = ghostty_terminal_get(t->terminal,
                               GHOSTTY_TERMINAL_DATA_KITTY_GRAPHICS, &graphics);
  if (r != 0)
    return r;
  if (!graphics)
    return GHOSTTY_NO_VALUE;
  GhosttyKittyGraphicsImage image =
      ghostty_kitty_graphics_image(graphics, image_id);
  if (!image)
    return GHOSTTY_NO_VALUE;
  GhosttyString data = {0};
  r = ghostty_kitty_graphics_image_get(
      image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_WIDTH, width);
  if (r == 0)
    r = ghostty_kitty_graphics_image_get(
        image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_HEIGHT, height);
  if (r == 0)
    r = ghostty_kitty_graphics_image_get(
        image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_FORMAT, format);
  if (r == 0)
    r = ghostty_kitty_graphics_image_get(
        image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_PIXELS, &data);
  if (r != 0)
    return r;
  *pixels = data.ptr;
  *len = data.len;
  return 0;
}

static int select_row_cell(RpTerminal *t, int *row_cells_loaded,
                           int *cell_selected, uint16_t x) {
  if (!*row_cells_loaded) {
    int r = ghostty_render_state_row_get(
        t->rows, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS, &t->cells);
    if (r != 0)
      return r;
    *row_cells_loaded = 1;
  }
  if (!*cell_selected) {
    int r = ghostty_render_state_row_cells_select(t->cells, x);
    if (r != 0)
      return r;
    *cell_selected = 1;
  }
  return 0;
}

int rp_frame(RpTerminal *t, RpFrame *frame, int force_full, int *out_dirty,
             RowBeginFn on_row, CellFn callback, int images_cached,
             uint64_t cached_images_gen, ImageFn images, void *userdata) {
  int r = ghostty_render_state_update(t->render, t->terminal);
  if (r != 0)
    return r;
  GhosttyColorRgb default_fg = {255, 255, 255}, default_bg = {0, 0, 0};
  GhosttyRenderStateCursor cursor =
      GHOSTTY_INIT_SIZED(GhosttyRenderStateCursor);
  GhosttyRenderStateDirty dirty = GHOSTTY_RENDER_STATE_DIRTY_FULL;
  uint64_t images_gen = 0;
#define GET(key, out)                                                          \
  do {                                                                         \
    r = ghostty_render_state_get(t->render, key, out);                         \
    if (r != 0)                                                                \
      return r;                                                                \
  } while (0)
  GET(GHOSTTY_RENDER_STATE_DATA_COLS, &frame->columns);
  GET(GHOSTTY_RENDER_STATE_DATA_ROWS, &frame->rows);
  GET(GHOSTTY_RENDER_STATE_DATA_COLOR_FOREGROUND, &default_fg);
  GET(GHOSTTY_RENDER_STATE_DATA_COLOR_BACKGROUND, &default_bg);
  GET(GHOSTTY_RENDER_STATE_DATA_CURSOR, &cursor);
  GET(GHOSTTY_RENDER_STATE_DATA_DIRTY, &dirty);
  GET(GHOSTTY_RENDER_STATE_DATA_IMAGE_PLACEMENTS_GENERATION, &images_gen);
  frame->images_generation = images_gen;
  GhosttyTerminalScrollbar scrollbar = {0};
  r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR,
                           &scrollbar);
  if (r != 0)
    return r;
  frame->scroll_total = scrollbar.total;
  frame->scroll_offset = scrollbar.offset;
  frame->scroll_visible = scrollbar.len;
  r = rp_input_flags(t, &frame->input_flags);
  if (r != 0)
    return r;
  frame->cursor_x = cursor.viewport_x;
  frame->cursor_y = cursor.viewport_y;
  frame->cursor_visible = cursor.visible && cursor.viewport_has_value;
  frame->cursor_style = (uint8_t)cursor.visual_style;
  frame->cursor_blinking = cursor.blinking ? 1 : 0;
  uint32_t width_px = 0, height_px = 0;
  r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_WIDTH_PX,
                           &width_px);
  if (r != 0)
    return r;
  r = ghostty_terminal_get(t->terminal, GHOSTTY_TERMINAL_DATA_HEIGHT_PX,
                           &height_px);
  if (r != 0)
    return r;
  frame->cell_width_px = frame->columns ? width_px / frame->columns : 0;
  frame->cell_height_px = frame->rows ? height_px / frame->rows : 0;
  memcpy(frame->foreground, &default_fg, 3);
  memcpy(frame->background, &default_bg, 3);

  if (force_full || !t->has_frame || t->last_cols != frame->columns ||
      t->last_rows != frame->rows ||
      memcmp(t->last_fg, frame->foreground, 3) != 0 ||
      memcmp(t->last_bg, frame->background, 3) != 0) {
    dirty = GHOSTTY_RENDER_STATE_DIRTY_FULL;
  }
  if (out_dirty)
    *out_dirty = (int)dirty;

  if (dirty != GHOSTTY_RENDER_STATE_DIRTY_FALSE) {
    GhosttyColorRgb palette[256];
    int palette_loaded = 0;
    GET(GHOSTTY_RENDER_STATE_DATA_ROW_ITERATOR, &t->rows);
    uint16_t y = 0;
    int full = (dirty == GHOSTTY_RENDER_STATE_DIRTY_FULL);
    while (full ? ghostty_render_state_row_iterator_next(t->rows)
                : ghostty_render_state_row_iterator_next_dirty(t->rows, &y)) {
      if (on_row)
        on_row(userdata, y);
      GhosttyRow raw_row = 0;
      bool wrapped = false, row_has_link = false, row_styled = true;
      r = ghostty_render_state_row_get(
          t->rows, GHOSTTY_RENDER_STATE_ROW_DATA_RAW, &raw_row);
      if (r != 0)
        break;
      r = ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_WRAP, &wrapped);
      if (r != 0)
        break;
      r = ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_HYPERLINK, &row_has_link);
      if (r != 0)
        break;
      r = ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_STYLED, &row_styled);
      if (r != 0)
        break;
      uint32_t row_flags = wrapped ? RP_CELL_WRAPPED : 0u;
      GhosttyCellsView raw_cells = {0};
      r = ghostty_render_state_row_get(
          t->rows, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS_RAW, &raw_cells);
      if (r != 0)
        break;
      int row_cells_loaded = 0;
      int has_cached_style = 0;
      GhosttyStyleId cached_style_id = 0;
      GhosttyColorRgb cached_fg = default_fg, cached_bg = default_bg,
                      cached_ul_rgb = {0};
      int cached_has_ul = 0;
      uint32_t cached_sflags = 0;
      for (size_t xi = 0; xi < raw_cells.len; xi++) {
        uint16_t x = (uint16_t)xi;
        GhosttyCell raw = raw_cells.ptr[xi];
        // Fast-skip canonical empty cells in one compare without hardcoding bit positions.
        if (t->has_blank_raw && raw == t->blank_raw && !(x == 0 && wrapped)) {
          continue;
        }
        GhosttyCellContentTag content_tag = GHOSTTY_CELL_CONTENT_CODEPOINT;
        GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW;
        bool has_styling = false;
        bool has_link = false;
        uint32_t single_cp = 0;
        uint8_t width = 1;
        r = ghostty_cell_get(raw, GHOSTTY_CELL_DATA_CONTENT_TAG, &content_tag);
        if (r != 0)
          goto done;
        if (row_styled) {
          r = ghostty_cell_get(raw, GHOSTTY_CELL_DATA_HAS_STYLING, &has_styling);
          if (r != 0)
            goto done;
        }
        r = ghostty_cell_get(raw, GHOSTTY_CELL_DATA_WIDE, &wide);
        if (r != 0)
          goto done;
        width = wide == GHOSTTY_CELL_WIDE_WIDE
                    ? 2
                    : (wide == GHOSTTY_CELL_WIDE_SPACER_TAIL ||
                               wide == GHOSTTY_CELL_WIDE_SPACER_HEAD
                           ? 0
                           : 1);
        if (row_has_link && width > 0) {
          r = ghostty_cell_get(raw, GHOSTTY_CELL_DATA_HAS_HYPERLINK, &has_link);
          if (r != 0)
            goto done;
        }
        if (content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT) {
          r = ghostty_cell_get(raw, GHOSTTY_CELL_DATA_CODEPOINT, &single_cp);
          if (r != 0)
            goto done;
        }
        if (content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT && !has_styling &&
            single_cp == 0 && width == 1 && !has_link) {
          if (!t->has_blank_raw) {
            GhosttyCellSemanticContent semantic = GHOSTTY_CELL_SEMANTIC_OUTPUT;
            bool is_protected = false;
            if (ghostty_cell_get(raw, GHOSTTY_CELL_DATA_SEMANTIC_CONTENT,
                                 &semantic) == 0 &&
                ghostty_cell_get(raw, GHOSTTY_CELL_DATA_PROTECTED,
                                 &is_protected) == 0 &&
                semantic == GHOSTTY_CELL_SEMANTIC_OUTPUT && !is_protected) {
              t->blank_raw = raw;
              t->has_blank_raw = 1;
            }
          }
          if (!(x == 0 && wrapped))
            continue;
        }
        int cell_selected = 0;
        uint32_t count = 0;
        const uint32_t *graphemes = NULL;
        if (content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT) {
          if (single_cp != 0) {
            count = 1;
            graphemes = &single_cp;
          }
        } else if (content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT_GRAPHEME) {
          r = select_row_cell(t, &row_cells_loaded, &cell_selected, x);
          if (r != 0)
            goto done;
          r = ghostty_render_state_row_cells_get(
              t->cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_LEN,
              &count);
          if (r != 0)
            goto done;
          if (count > 4096) {
            r = GHOSTTY_LIMIT_EXCEEDED;
            goto done;
          }
          if (count > t->graphemes_cap) {
            uint32_t *next =
                realloc(t->graphemes, count * sizeof(*t->graphemes));
            if (!next) {
              r = GHOSTTY_OUT_OF_MEMORY;
              goto done;
            }
            t->graphemes = next;
            t->graphemes_cap = count;
          }
          if (count) {
            GhosttyCodepointBuffer text = {.ptr = t->graphemes, .cap = count};
            r = ghostty_render_state_row_cells_get(
                t->cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_BUF,
                &text);
            if (r != 0)
              goto done;
            graphemes = t->graphemes;
          }
        }
        GhosttyColorRgb fg = default_fg, bg = default_bg, ul_rgb = {0};
        const uint8_t *ul_ptr = NULL;
        uint32_t flags = row_flags;
        if (!has_styling) {
          int bg_default = 1;
          if (content_tag == GHOSTTY_CELL_CONTENT_BG_COLOR_PALETTE ||
              content_tag == GHOSTTY_CELL_CONTENT_BG_COLOR_RGB) {
            r = select_row_cell(t, &row_cells_loaded, &cell_selected, x);
            if (r != 0)
              goto done;
            bg_default =
                ghostty_render_state_row_cells_get(
                    t->cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_BG_COLOR,
                    &bg) != 0;
          }
          flags |= RP_CELL_FG_DEFAULT | (bg_default ? RP_CELL_BG_DEFAULT : 0u);
        } else {
          GhosttyStyleId style_id = 0;
          int can_cache_style =
              content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT ||
              content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT_GRAPHEME;
          if (can_cache_style) {
            r = ghostty_cell_get(raw, GHOSTTY_CELL_DATA_STYLE_ID, &style_id);
            if (r != 0)
              goto done;
          }
          if (can_cache_style && has_cached_style &&
              style_id == cached_style_id) {
            fg = cached_fg;
            bg = cached_bg;
            if (cached_has_ul) {
              ul_rgb = cached_ul_rgb;
              ul_ptr = (const uint8_t *)&ul_rgb;
            }
            flags |= cached_sflags;
          } else {
            r = select_row_cell(t, &row_cells_loaded, &cell_selected, x);
            if (r != 0)
              goto done;
            GhosttyStyle style = {0};
            r = ghostty_render_state_row_cells_get(
                t->cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_STYLE, &style);
            if (r != 0)
              goto done;
            // No explicit color is reported as NO_VALUE/INVALID_VALUE; retain
            // resolved defaults.
            int fg_default =
                ghostty_render_state_row_cells_get(
                    t->cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_FG_COLOR,
                    &fg) != 0;
            int bg_default =
                ghostty_render_state_row_cells_get(
                    t->cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_BG_COLOR,
                    &bg) != 0;
            uint32_t ul_style = (uint32_t)GHOSTTY_STYLE_UNDERLINE(style) & 0x7u;
            uint32_t ul_flag = 0u;
            if (ul_style != GHOSTTY_SGR_UNDERLINE_NONE) {
              if (style.underline_color.tag == GHOSTTY_STYLE_COLOR_RGB) {
                ul_rgb = style.underline_color.value.rgb;
                ul_ptr = (const uint8_t *)&ul_rgb;
                ul_flag = RP_CELL_HAS_UL_COLOR;
              } else if (style.underline_color.tag ==
                         GHOSTTY_STYLE_COLOR_PALETTE) {
                if (!palette_loaded) {
                  ghostty_color_palette_default(palette);
                  ghostty_render_state_get(
                      t->render, GHOSTTY_RENDER_STATE_DATA_COLOR_PALETTE,
                      palette);
                  palette_loaded = 1;
                }
                ul_rgb = palette[style.underline_color.value.palette];
                ul_ptr = (const uint8_t *)&ul_rgb;
                ul_flag = RP_CELL_HAS_UL_COLOR;
              }
            }
            uint32_t sflags =
                ul_flag |
                ((style.flags & GHOSTTY_STYLE_FLAG_BOLD) ? RP_CELL_BOLD : 0) |
                ((style.flags & GHOSTTY_STYLE_FLAG_ITALIC) ? RP_CELL_ITALIC
                                                           : 0) |
                ((style.flags & GHOSTTY_STYLE_FLAG_FAINT) ? RP_CELL_FAINT : 0) |
                ((style.flags & GHOSTTY_STYLE_FLAG_BLINK) ? RP_CELL_BLINK : 0) |
                ((style.flags & GHOSTTY_STYLE_FLAG_INVERSE) ? RP_CELL_INVERSE
                                                            : 0) |
                ((style.flags & GHOSTTY_STYLE_FLAG_INVISIBLE)
                     ? RP_CELL_INVISIBLE
                     : 0) |
                ((style.flags & GHOSTTY_STYLE_FLAG_STRIKETHROUGH)
                     ? RP_CELL_STRIKETHROUGH
                     : 0) |
                ((style.flags & GHOSTTY_STYLE_FLAG_OVERLINE) ? RP_CELL_OVERLINE
                                                             : 0) |
                (ul_style != GHOSTTY_SGR_UNDERLINE_NONE ? RP_CELL_UNDERLINE
                                                        : 0) |
                (ul_style << RP_CELL_UNDERLINE_STYLE_SHIFT) |
                (fg_default ? RP_CELL_FG_DEFAULT : 0u) |
                (bg_default ? RP_CELL_BG_DEFAULT : 0u);
            flags |= sflags;
            if (can_cache_style) {
              has_cached_style = 1;
              cached_style_id = style_id;
              cached_fg = fg;
              cached_bg = bg;
              cached_ul_rgb = ul_rgb;
              cached_has_ul = ul_ptr != NULL;
              cached_sflags = sflags;
            }
          }
        }
        // TerminalFrame.parse pre-fills the viewport with default blank cells, so omit unchanged ones.
        if (count == 0 && width == 1 && !has_link &&
            (flags & RP_CELL_STYLE_MASK) == RP_CELL_DEFAULT_STYLE &&
            (x != 0 || (flags & RP_CELL_WRAPPED) == 0)) {
          continue;
        }
        callback(userdata, x, y, graphemes, count, (const uint8_t *)&fg,
                 (const uint8_t *)&bg, ul_ptr, flags, width, has_link ? 1 : 0);
      }
      if (full)
        y++;
    }
  }
done:
  if (r == 0 && images && (!images_cached || images_gen != cached_images_gen)) {
    r = rp_images(t, images, userdata);
  }
  if (r == 0) {
    r = ghostty_render_state_clean(t->render);
    if (r == 0) {
      t->last_cols = frame->columns;
      t->last_rows = frame->rows;
      memcpy(t->last_fg, frame->foreground, 3);
      memcpy(t->last_bg, frame->background, 3);
      t->has_frame = 1;
    }
  }
  return r;
}

int rp_hyperlink(RpTerminal *t, int col, int row, uint8_t *out, size_t capacity,
                 size_t *len) {
  *len = 0;
  if (col < 0 || col > 0xffff || row < 0)
    return GHOSTTY_INVALID_VALUE;
  GhosttyGridRef ref = {0};
  GhosttyPoint point = {.tag = GHOSTTY_POINT_TAG_VIEWPORT};
  point.value.coordinate.x = (uint16_t)col;
  point.value.coordinate.y = (uint32_t)row;
  int r = ghostty_terminal_grid_ref(t->terminal, point, &ref);
  if (r != 0)
    return r;
  return ghostty_grid_ref_hyperlink_uri(&ref, out, capacity, len);
}

// Android KeyEvent key codes (android.view.KeyEvent) to the W3C-style keys
// libghostty-vt names.
static int android_key(int code, GhosttyKey *key) {
  if (code >= 29 && code <= 54) {
    *key = GHOSTTY_KEY_A + (code - 29);
    return 1;
  } // KEYCODE_A..Z
  if (code >= 7 && code <= 16) {
    *key = GHOSTTY_KEY_DIGIT_0 + (code - 7);
    return 1;
  } // KEYCODE_0..9
  if (code >= 131 && code <= 142) {
    *key = GHOSTTY_KEY_F1 + (code - 131);
    return 1;
  } // KEYCODE_F1..F12
  switch (code) {
  case 66:
    *key = GHOSTTY_KEY_ENTER;
    return 1;
  case 160:
    *key = GHOSTTY_KEY_NUMPAD_ENTER;
    return 1;
  case 67:
    *key = GHOSTTY_KEY_BACKSPACE;
    return 1;
  case 112:
    *key = GHOSTTY_KEY_DELETE;
    return 1;
  case 61:
    *key = GHOSTTY_KEY_TAB;
    return 1;
  case 62:
    *key = GHOSTTY_KEY_SPACE;
    return 1;
  case 111:
    *key = GHOSTTY_KEY_ESCAPE;
    return 1;
  case 19:
    *key = GHOSTTY_KEY_ARROW_UP;
    return 1;
  case 20:
    *key = GHOSTTY_KEY_ARROW_DOWN;
    return 1;
  case 21:
    *key = GHOSTTY_KEY_ARROW_LEFT;
    return 1;
  case 22:
    *key = GHOSTTY_KEY_ARROW_RIGHT;
    return 1;
  case 92:
    *key = GHOSTTY_KEY_PAGE_UP;
    return 1;
  case 93:
    *key = GHOSTTY_KEY_PAGE_DOWN;
    return 1;
  case 122:
    *key = GHOSTTY_KEY_HOME;
    return 1;
  case 123:
    *key = GHOSTTY_KEY_END;
    return 1;
  case 124:
    *key = GHOSTTY_KEY_INSERT;
    return 1;
  case 55:
    *key = GHOSTTY_KEY_COMMA;
    return 1;
  case 56:
    *key = GHOSTTY_KEY_PERIOD;
    return 1;
  case 68:
    *key = GHOSTTY_KEY_BACKQUOTE;
    return 1;
  case 69:
    *key = GHOSTTY_KEY_MINUS;
    return 1;
  case 70:
    *key = GHOSTTY_KEY_EQUAL;
    return 1;
  case 71:
    *key = GHOSTTY_KEY_BRACKET_LEFT;
    return 1;
  case 72:
    *key = GHOSTTY_KEY_BRACKET_RIGHT;
    return 1;
  case 73:
    *key = GHOSTTY_KEY_BACKSLASH;
    return 1;
  case 74:
    *key = GHOSTTY_KEY_SEMICOLON;
    return 1;
  case 75:
    *key = GHOSTTY_KEY_QUOTE;
    return 1;
  case 76:
    *key = GHOSTTY_KEY_SLASH;
    return 1;
  }
  return 0;
}

int rp_key(RpTerminal *t, int android_keycode, int repeat, int android_meta,
           const char *utf8, size_t utf8_len, uint8_t *out, size_t capacity,
           size_t *len) {
  *len = 0;
  GhosttyKey key;
  if (!android_key(android_keycode, &key))
    return GHOSTTY_NO_VALUE;
  int r = 0;
  if (!t->key_encoder)
    r = ghostty_key_encoder_new(NULL, &t->key_encoder);
  if (r == 0 && !t->key_event)
    r = ghostty_key_event_new(NULL, &t->key_event);
  if (r == 0) {
    GhosttyMods mods = 0;
    if (android_meta & 0x1)
      mods |= GHOSTTY_MODS_SHIFT;
    if (android_meta & 0x2)
      mods |= GHOSTTY_MODS_ALT;
    if (android_meta & 0x1000)
      mods |= GHOSTTY_MODS_CTRL;
    if (android_meta & 0x10000)
      mods |= GHOSTTY_MODS_SUPER;
    // Ghostty keeps macOS's Option for typing symbols unless told otherwise. A
    // phone has no Option key: Alt is Alt, and the unit tests that build this
    // for macOS must see what Android sees. It is set after the terminal's
    // state, which resets it.
    GhosttyOptionAsAlt option_as_alt = GHOSTTY_OPTION_AS_ALT_TRUE;
    GhosttyString text = {.ptr = (const uint8_t *)utf8, .len = utf8_len};
    GhosttyMods consumed =
        (utf8_len && (mods & GHOSTTY_MODS_SHIFT)) ? GHOSTTY_MODS_SHIFT : 0;
    r = ghostty_key_encoder_set_from_terminal(t->key_encoder, t->terminal);
    if (r == 0)
      r = ghostty_key_encoder_set(t->key_encoder,
                                  GHOSTTY_KEY_ENCODER_OPT_MACOS_OPTION_AS_ALT,
                                  &option_as_alt);
    if (r == 0)
      r = ghostty_key_event_set_action(t->key_event,
                                       repeat ? GHOSTTY_KEY_ACTION_REPEAT
                                              : GHOSTTY_KEY_ACTION_PRESS);
    if (r == 0)
      r = ghostty_key_event_set_key(t->key_event, key);
    if (r == 0)
      r = ghostty_key_event_set_mods(t->key_event, mods);
    // The shift that made an uppercase letter or a symbol is part of the text,
    // not of the chord.
    if (r == 0)
      r = ghostty_key_event_set_consumed_mods(t->key_event, consumed);
    if (r == 0)
      r = ghostty_key_event_set_utf8(t->key_event,
                                     utf8_len ? text : (GhosttyString){0});
    if (r == 0)
      r = ghostty_key_encoder_encode(t->key_encoder, t->key_event, out,
                                     capacity, len);
  }
  return r;
}

int rp_format_selection(RpTerminal *t, int start_col, uint32_t start_row,
                        int end_col, uint32_t end_row, uint8_t **out_ptr,
                        size_t *out_len) {
  *out_ptr = NULL;
  *out_len = 0;
  if (start_col < 0 || start_col > 0xffff || end_col < 0 || end_col > 0xffff)
    return GHOSTTY_INVALID_VALUE;
  GhosttyPoint p_start = {
      .tag = GHOSTTY_POINT_TAG_SCREEN,
      .value.coordinate = {.x = (uint16_t)start_col, .y = start_row}};
  GhosttyPoint p_end = {
      .tag = GHOSTTY_POINT_TAG_SCREEN,
      .value.coordinate = {.x = (uint16_t)end_col, .y = end_row}};
  GhosttySelection sel = {0}, ordered = {0};
  int r = ghostty_terminal_grid_ref(t->terminal, p_start, &sel.start);
  if (r != 0)
    return r;
  r = ghostty_terminal_grid_ref(t->terminal, p_end, &sel.end);
  if (r != 0)
    return r;
  r = ghostty_terminal_selection_ordered(
      t->terminal, &sel, GHOSTTY_SELECTION_ORDER_FORWARD, &ordered);
  if (r != 0)
    return r;
  GhosttyFormatter fmt = NULL;
  r = ghostty_formatter_terminal_new(NULL, &fmt, t->terminal);
  if (r != 0)
    return r;
  GhosttyFormatterFormat emit = GHOSTTY_FORMATTER_FORMAT_PLAIN;
  bool unwrap = true;
  bool trim = true;
  r = ghostty_formatter_set(fmt, GHOSTTY_FORMATTER_OPT_EMIT, &emit);
  if (r == 0)
    r = ghostty_formatter_set(fmt, GHOSTTY_FORMATTER_OPT_UNWRAP, &unwrap);
  if (r == 0)
    r = ghostty_formatter_set(fmt, GHOSTTY_FORMATTER_OPT_TRIM, &trim);
  if (r == 0)
    r = ghostty_formatter_set(fmt, GHOSTTY_FORMATTER_OPT_SELECTION, &ordered);
  if (r == 0)
    r = ghostty_formatter_format_alloc(fmt, NULL, out_ptr, out_len);
  ghostty_formatter_free(fmt);
  return r;
}

void rp_free_formatted(uint8_t *ptr, size_t len) {
  ghostty_free(NULL, ptr, len);
}

int rp_select_output(RpTerminal *t, int col, uint32_t row,
                     uint32_t out_bounds[4]) {
  if (col < 0 || col > 0xffff)
    return GHOSTTY_INVALID_VALUE;
  GhosttyPoint pt = {.tag = GHOSTTY_POINT_TAG_SCREEN,
                     .value.coordinate = {.x = (uint16_t)col, .y = row}};
  GhosttyGridRef ref = {0};
  int r = ghostty_terminal_grid_ref(t->terminal, pt, &ref);
  if (r != 0)
    return r;
  GhosttySelection sel = {0}, ordered = {0};
  r = ghostty_terminal_select_output(t->terminal, &ref, &sel);
  if (r != 0)
    return r;
  r = ghostty_terminal_selection_ordered(
      t->terminal, &sel, GHOSTTY_SELECTION_ORDER_FORWARD, &ordered);
  if (r != 0)
    return r;
  GhosttyPointCoordinate start = {0}, end = {0};
  r = ghostty_terminal_point_from_grid_ref(t->terminal, &ordered.start,
                                           GHOSTTY_POINT_TAG_SCREEN, &start);
  if (r != 0)
    return r;
  r = ghostty_terminal_point_from_grid_ref(t->terminal, &ordered.end,
                                           GHOSTTY_POINT_TAG_SCREEN, &end);
  if (r != 0)
    return r;
  out_bounds[0] = start.x;
  out_bounds[1] = start.y;
  out_bounds[2] = end.x;
  out_bounds[3] = end.y;
  return 0;
}
