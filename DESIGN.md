# Design contract — ocria-android

## Who and what for

A developer or analyst standing at a desk with a phone, checking what a 8.1M-parameter document
parser reads off a page **on the device, offline**. Primary task: get a page in, see what the
model read and how sure it is, and how long each stage took. Secondary: copy the Markdown out.

## The category's default page, and its opposite

Default for "AI document parser" demos: a dark gradient hero, a sparkle icon, a dashed upload box,
a "Ask the document" chat bubble, and a row of metric cards with invented percentages.
The predictable opposite: a bare monospaced text dump with a "Choose file" button.

Neither shows what this product actually is: **the page raster and the boxes the model drew on it**
are the evidence. The screen is a bench, not a chat.

What we do that neither does:

- the parsed page **is** the hero, with the detected line boxes drawn over it, toggled in place;
- output is **typeset as a document** (headings, paragraphs, tables), not as chat or raw logs;
- the instrument strip reports **real measured** per-stage times — no invented numbers;
- every result states where the text came from (OCR lines, confidence, tables, blocks).

## States (all built)

| State | What shows |
|---|---|
| Empty | authored page glyph, one line of copy, primary action + three sample chips |
| Loading | stage label from the engine ("detecting lines", "reading text", "building tables"), progress bar, page preview behind it |
| Success | page + boxes, segmented control (Markdown / Text / JSON), instrument strip, counts |
| Multi-page | a quiet row under the page card: `‹ previous` · `page 2 of 5` · `next ›`, disabled at the ends |
| Empty result | "No text found on this page" + what to try, page still visible |
| Error | inline card with the failure and a retry that repeats the last input |

## Tokens

- **Colour**: paper `#F6F5F2`, surface `#FFFFFF`, ink `#121317`, muted `#6B6E76`, hairline `#E4E1DA`,
  accent `#1F5AE0` (also confident boxes), caution `#B47500` (low-confidence boxes), danger `#B3261E`.
  One accent hue; semantic colours only for meaning, never decoration.
- **Radius scale**: 4, 10, 16, and pills (999). Nothing else.
- **Spacing scale**: 4, 8, 12, 16, 24, 32.
- **Type**: system sans; 17 (app bar title), 15 (body / document text), 13 (secondary, controls), 11 (labels, chips).
  Document headings step up from body at 1.06–1.35x, relative to the reader, not absolute sizes.
  Monospace only for JSON and the timing strip — it is data.
- **Icons**: authored, single weight, drawn with Canvas (the page glyph, the mark). No emoji, no
  Unicode stand-ins, no icon font.
- **Motion**: 160 ms cross-fade between states, 120 ms ripple on press, no entrance animation, no
  bounce. Listens to the system animator scale.

## Native behaviour kept

Platform ripple, selectable text in results, `ACTION_OPEN_DOCUMENT` picker, back handling, insets,
large-font support (all sizes in `sp`, layout wraps), rotation keeps the parsed document.
