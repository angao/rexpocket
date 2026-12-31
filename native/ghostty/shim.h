// The small C surface between the JNI layer and the public libghostty-vt C ABI.
#ifndef REXPOCKET_SHIM_H
#define REXPOCKET_SHIM_H
#include <ghostty/vt.h>
#include <stddef.h>
#include <stdint.h>

// Maximum clipboard payload size in bytes.
#define RP_CLIPBOARD_MAX_BYTES (512u * 1024u)

// Clipboard write callback: borrowed UTF-8 text bytes.
typedef void (*ClipboardWriteFn)(void *userdata, const uint8_t *data, size_t len);
// Clipboard read callback: sets *out_data (malloc'd, freed by caller) and *out_len; returns non-zero if text is available.
// When list_only is non-zero, returning non-zero indicates text/plain is available (*out_data may remain NULL).
typedef int (*ClipboardReadFn)(void *userdata, int list_only, uint8_t **out_data, size_t *out_len);
// PTY reply bytes produced strictly by clipboard protocol responses (OSC 52 read, OSC 5522).
typedef void (*PtyReplyFn)(void *userdata, const uint8_t *bytes, size_t len);

typedef struct {
  ClipboardWriteFn clipboard_write;
  ClipboardReadFn clipboard_read;
  PtyReplyFn pty_reply;
} RpWriteCallbacks;
typedef void (*RowBeginFn)(void *, uint16_t);
typedef void (*CellFn)(void *, uint16_t, uint16_t, const uint32_t *, size_t,
                       const uint8_t *, const uint8_t *, const uint8_t *, uint32_t, uint8_t, uint8_t);
// One Kitty graphics placement on screen, as the render state works it out. Positions are cells of
// the viewport (they can be negative for an image partly scrolled out); sizes and offsets are in the
// terminal's own pixels, which are cell_width_px by cell_height_px a cell.
typedef struct {
  uint32_t image_id;
  uint64_t generation;
  int32_t layer, z, column, row;
  uint32_t offset_x, offset_y, width, height;
  uint32_t source_x, source_y, source_width, source_height;
} RpImage;
typedef void (*ImageFn)(void *, const RpImage *);

typedef struct {
  uint16_t columns, rows, cursor_x, cursor_y;
  uint8_t cursor_visible, foreground[3], background[3];
  uint64_t scroll_total, scroll_offset, scroll_visible;
  uint8_t input_flags;
  uint8_t cursor_style;  // GhosttyRenderStateCursorVisualStyle
  uint8_t cursor_blinking;
  uint32_t cell_width_px, cell_height_px;  // the cell size images are measured in; 0 before one is set
  uint64_t images_generation;
} RpFrame;
typedef struct RpTerminal RpTerminal;

// Cell flag bits reported to CellFn.
#define RP_CELL_BOLD (1u << 0)
#define RP_CELL_ITALIC (1u << 1)
#define RP_CELL_FAINT (1u << 2)
#define RP_CELL_INVERSE (1u << 3)
#define RP_CELL_INVISIBLE (1u << 4)
#define RP_CELL_STRIKETHROUGH (1u << 5)
#define RP_CELL_UNDERLINE (1u << 6)
#define RP_CELL_FG_DEFAULT (1u << 7)
#define RP_CELL_BG_DEFAULT (1u << 8)
#define RP_CELL_OVERLINE (1u << 9)
#define RP_CELL_BLINK (1u << 10)
#define RP_CELL_UNDERLINE_STYLE_SHIFT 11
#define RP_CELL_UNDERLINE_STYLE_MASK (0x7u << RP_CELL_UNDERLINE_STYLE_SHIFT)
#define RP_CELL_HAS_UL_COLOR (1u << 14)
#define RP_CELL_WRAPPED (1u << 27)
#define RP_CELL_STYLE_MASK (RP_CELL_BOLD | RP_CELL_ITALIC | RP_CELL_FAINT | RP_CELL_INVERSE | \
                            RP_CELL_INVISIBLE | RP_CELL_STRIKETHROUGH | RP_CELL_UNDERLINE | \
                            RP_CELL_OVERLINE | RP_CELL_BLINK | RP_CELL_UNDERLINE_STYLE_MASK | \
                            RP_CELL_HAS_UL_COLOR | RP_CELL_FG_DEFAULT | RP_CELL_BG_DEFAULT)
#define RP_CELL_DEFAULT_STYLE (RP_CELL_FG_DEFAULT | RP_CELL_BG_DEFAULT)
// RpFrame.input_flags bits.
#define RP_INPUT_MOUSE 1
#define RP_INPUT_ALT_SCREEN 2
#define RP_INPUT_ALT_SCROLL 4
#define RP_INPUT_MOUSE_MOTION 8

// Mouse actions for rp_mouse_event (left button).
#define RP_MOUSE_PRESS 0
#define RP_MOUSE_RELEASE 1
#define RP_MOUSE_MOTION 2

typedef struct RpDecoder RpDecoder;

// Return codes for rp_decoder_status and rp_decoder_commit.
#define RP_DECODER_MORE     0
#define RP_DECODER_READY    1
#define RP_DECODER_COMPLETE 2
#define RP_DECODER_INVALID -1

// Return codes for rp_decoder_next (non-negative values are restored rows).
#define RP_HISTORY_DONE   -1
#define RP_HISTORY_FAILED -2

int rp_new(uint16_t cols, uint16_t rows, RpTerminal **out);
int rp_decoder_new(RpDecoder **out);
int rp_decoder_status(const RpDecoder *d);
uint8_t *rp_decoder_reserve(RpDecoder *d, size_t len);
int rp_decoder_commit(RpDecoder *d, size_t len);
RpTerminal *rp_decoder_ready(RpDecoder *d);
int rp_decoder_next(RpDecoder *d, int max_pages);
void rp_decoder_free(RpDecoder *d);
void rp_free(RpTerminal *t);
void rp_write(RpTerminal *t, const uint8_t *bytes, size_t len,
              const RpWriteCallbacks *callbacks, void *userdata);
int rp_resize(RpTerminal *t, uint16_t cols, uint16_t rows, uint32_t cw, uint32_t ch);
int rp_color(RpTerminal *t, int which, const uint8_t *rgb);
int rp_palette(RpTerminal *t, const uint8_t *rgb, size_t count);
int rp_cursor_defaults(RpTerminal *t, int style, int blink);
void rp_scroll(RpTerminal *t, int32_t lines, int bottom);
void rp_scroll_prompt(RpTerminal *t, int32_t delta);
int rp_focus(RpTerminal *t, int gained, uint8_t *out, size_t capacity, size_t *len);
int rp_wheel(RpTerminal *t, int down, int col, int row, uint32_t cw, uint32_t ch, uint8_t *out, size_t capacity, size_t *len);
int rp_click(RpTerminal *t, int col, int row, uint32_t cw, uint32_t ch, uint8_t *out, size_t capacity, size_t *len);
int rp_mouse_event(RpTerminal *t, int action, int col, int row, uint32_t cw, uint32_t ch, uint8_t *out, size_t capacity, size_t *len);
int rp_frame(RpTerminal *t, RpFrame *frame, int force_full, int *out_dirty,
             RowBeginFn on_row, CellFn callback, int images_cached, uint64_t cached_images_gen,
             ImageFn images, void *userdata);

// The decoded pixels of a stored Kitty image, borrowed until the terminal next changes.
// GHOSTTY_NO_VALUE when there is no such image or its pixels have not all arrived.
int rp_image_pixels(RpTerminal *t, uint32_t image_id, uint32_t *width, uint32_t *height,
                    GhosttyKittyImageFormat *format, const uint8_t **pixels, size_t *len);

// The link under a viewport cell; *len is 0 when there is none, or the size needed on OUT_OF_SPACE.
int rp_hyperlink(RpTerminal *t, int col, int row, uint8_t *out, size_t capacity, size_t *len);
// Formats plain text across screen coordinates (scrollback + active), unwrapped and trimmed.
int rp_format_selection(RpTerminal *t, int start_col, uint32_t start_row, int end_col, uint32_t end_row,
                        uint8_t **out_ptr, size_t *out_len);
void rp_free_formatted(uint8_t *ptr, size_t len);
// Derives an OSC 133 semantic command output range [start_col, start_row, end_col, end_row] in screen coordinates.
int rp_select_output(RpTerminal *t, int col, uint32_t row, uint32_t out_bounds[4]);
// Encodes an Android key event the way the terminal's current modes ask for.
int rp_key(RpTerminal *t, int android_keycode, int repeat, int android_meta,
           const char *utf8, size_t utf8_len, uint8_t *out, size_t capacity, size_t *len);
#endif
