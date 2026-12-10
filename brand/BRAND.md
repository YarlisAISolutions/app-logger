# App Logger brand guide

<p>
  <img src="png/logo-horizontal-dark.png" alt="App Logger logo for dark backgrounds" height="80">
</p>

**App Logger** — *Tail any log. Any app. Any OS.*
Part of the Yarlis open-source portfolio: dark, technical, confident.

## The mark

<img src="png/logo-mark-512.png" alt="App Logger mark" width="160">

The mark is **the tail of a log file**: stacked log lines in a rounded tile. Older
lines fade toward the top. The newest line, at the bottom, is the hero. It is
thicker and in Tail Amber, and ends in a Signal Cyan dot, the live cursor.
That is what the product does: it shows the end of a log, kept current.

### Why this variation

We tried three options:

| | Idea | Verdict |
|---|---|---|
| A | Three history lines fading by age, amber hero line, cyan dot | **Chosen.** The fade tells the story (old → new) without extra detail. The dot reads as "live" at every size. |
| B | Equal grey lines, amber hero, square cyan block cursor | The block cursor reads as "terminal" in general, not "tail". Flat greys lose the time direction. |
| C | Two lines only, heavier bars | Clean at 16 px but generic at 512 px. It became the basis for the favicon. |

Geometry: 512 grid, everything on multiples of 8. History bars are 40 tall, the
hero bar is 64, and the dot has radius 32. Tile radius is 112. Flat colours only.
The **favicon** is a separate drawing on a 16-px grid (1 px = 32 units): two
history lines, the hero line and the dot, each on whole pixels, so it stays sharp
at 16 and 32 px.

<img src="png/favicon-32.png" alt="favicon at 32 px" width="32"> <img src="png/logo-mark-128.png" alt="mark at 128 px" width="64">

## Files

| File | Use |
|---|---|
| `logo-mark.svg` | Primary icon: app icon, avatars, docs, anywhere square. |
| `logo-mark-mono.svg` | Single colour (`currentColor`, no tile). Use for print, embossing, one-colour UI and watermarks. Set the colour with CSS `color`. |
| `logo-horizontal-dark.svg` | Mark and wordmark on dark backgrounds (light text, transparent background). Use it for the README header and slides. |
| `logo-horizontal-light.svg` | The same on light backgrounds (ink text). |
| `favicon.svg` | Browser tab and any use at 32 px or smaller. Do not use it above 64 px. |
| `social-preview.svg` | 1280×640 GitHub repository social card. |
| `png/*` | Raster renders of the above, made with `rsvg-convert`. |
| `screenshots/*` | Dashboard screenshots for the README. |

The wordmark is set in Inter Bold with −0.02em tracking and HarfBuzz kerning, then
**converted to outlines**, so it renders the same without the font installed.
The social card's code and log lines are outlined DejaVu Sans Mono, which stands in
for JetBrains Mono because that font is not available in the build environment.
No SVG contains scripts, raster images or external references.

<img src="png/logo-horizontal-light.png" alt="App Logger logo on light" height="56">

<img src="png/social-preview.png" alt="Social preview card" width="640">

### Clear space and minimum size

- **Clear space:** keep a margin of at least **¼ of the mark's height** on every
  side of the mark or lockup. That is 128 units on the 512 grid. No text, edges or
  other logos may enter it.
- **Minimum size:** mark at 24 px (use `favicon.svg` below 32 px). The horizontal
  lockup must be at least **20 px tall** on screen and 8 mm in print. Below that,
  use the mark alone.
- In the lockup, the gap between the mark and the wordmark is fixed at about 0.2 × the
  mark's height, and the cap height is centred on the tile. Do not rebuild the lockup by hand. Use the files.

### Don't

- Recolour the hero line or dot, or swap amber and cyan.
- Add gradients, glows, shadows or outlines to the mark.
- Stretch, rotate or re-space the lines, or add or remove lines.
- Set "App Logger" in another typeface, or write it as "AppLogger", "Applogger" or "APP LOGGER".
- Put the horizontal dark lockup on a light background, or the reverse.

## Colour

| Name | Hex | Use |
|---|---|---|
| **Tail Amber** | `#FFB020` | Primary. Hero line, primary buttons, the selected item, the newest log line. Text on amber is `#0A0A0F`. |
| **Signal Cyan** | `#00D9FF` | Accent, meaning "live". Cursor dot, live and OK indicators, focus rings on dark. Use it sparingly. |
| Yarlis BG | `#0A0A0F` | Page background (dark). |
| Yarlis Card | `#1E293B` | Cards and raised surfaces. |
| Yarlis Border | `#334155` | Borders and dividers. |
| Yarlis Text | `#F8FAFC` | Primary text on dark. |
| Yarlis Muted | `#94A3B8` | Secondary text and labels. |
| Tile | `#141B2D` | Mark tile fill. It sits between BG and Card, so the tile reads on both. |
| Ink | `#0B1220` | Wordmark and text on light backgrounds. |

### Log levels

| Level | Tokens matched | Dark | Light (AA on white) |
|---|---|---|---|
| error | `ERROR` `SEVERE` `FATAL` `CRITICAL` | `#F87171` | `#C81E1E` |
| warn | `WARN` `WARNING` | `#FBBF24` | `#A35200` |
| info | `INFO` | `#38BDF8` | `#0369A1` |
| debug | `DEBUG` `TRACE` `FINE*` | `#94A3B8` | `#5B6B80` |

On light surfaces, amber as *text* becomes `#A35F00` and cyan becomes `#0E7490`, so
both pass WCAG AA. Amber *fills*, such as buttons, stay `#FFB020`.

## Typography

- **UI and wordmark:** Inter, with fallbacks `"Segoe UI", system-ui, -apple-system, Helvetica, Arial, sans-serif`.
  Headlines are bold with −0.02em tracking. Small labels are uppercase, 11 px, semibold, with +0.08em tracking.
- **Logs and code:** JetBrains Mono, with fallbacks `ui-monospace, "SF Mono", "Cascadia Mono", Menlo, Consolas, monospace`.
- The dashboard loads **no web fonts**. It uses Inter or JetBrains Mono when they
  are installed and falls back to system fonts otherwise.
- Write the command `applogger` in monospace. Write the product name as **App Logger**:
  two words, title case.

## Voice

Direct, technical and confident. Say what happened and what to do next. Skip filler.

| Do | Don't |
|---|---|
| "Waiting for the file to appear. App Logger checks again in 48s." | "Oops! We couldn't find your file 😕 Please try again later!" |
| "Token required." | "Authentication is needed in order to proceed with viewing this content." |
| "Scan limit reached: showing the 37 complete lines inside `max-scan-bytes`." | "Some data may be missing." |
| "Tail any log. Any app. Any OS." | "The ultimate next-generation log observability experience." |

## Dashboard

<img src="screenshots/dashboard-dark.png" alt="Dashboard, dark theme" width="720">

<img src="screenshots/dashboard-light.png" alt="Dashboard, light theme" width="720">

<img src="screenshots/dashboard-mobile.png" alt="Dashboard on a phone" width="240">
