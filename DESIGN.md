# Design: Metro Lines

Each repo is a station on its own metro line. Native Android framework views; no UI libraries.

## Colour (`res/values/colors.xml`, `res/values-night/colors.xml`)

| Token | Light | Dark | Use |
|---|---|---|---|
| `header` | #111111 | #000000 | Header and status bar, white text and icons |
| `paper` / `ink` | #FFFFFF / #111111 | #121212 / #F2F2F2 | Ground and main text; the bottom action inverts them |
| `muted` | #555555 | #B5B5B5 | Secondary text |
| `rule` / `soft` | #E4E4E4 / #F0F0F0 | #333333 / #2A2A2A | Dividers and secondary buttons |
| `line_orange`, `line_blue`, `line_green`, `line_purple`, `line_amber` | #C4401C #1F6FBF #0F7F57 #7446C2 #8F6200 | same | A repo's line and its Sync button, white text |
| `error` | #B3261E | #FF9B93 | Failed states only |

## Type

System sans. Setup title 28sp bold, repo name 22sp bold, section heading 20sp bold, body 16-17sp,
secondary 14sp. Monospace only for the sign-in code.

## Components (`res/values/styles.xml`)

`Btn` (line colour), `Btn.Soft` (secondary), `Btn.Ink` (one full-width bottom action). 10dp corners, 48dp
minimum touch targets. Icons are authored 24dp vectors with a 2dp round stroke.

## Signature

`RailView`: a 10dp line with a ringed station beside each repo; a dot runs down it while that repo syncs
(static dot when system animations are off). `StepsView`: the same line, horizontal, for the three setup steps.

## Logo

`drawable/ic_logo.xml`: orange trunk, blue branch, ringed station on a white tile.
`drawable/ic_launcher_foreground.xml` is the same mark inside the adaptive-icon safe circle.
