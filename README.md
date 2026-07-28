# Pawtrack — Potty & Crate Tracker

A small, fast web app for tracking your dog's potty breaks, accidents, and
crate training progress. Built for exactly the kind of tracking a trainer
asks for: how long can she hold it, is that time increasing, and how is
crate training going.

No backend, no account, no build step. Everything is stored locally in
your browser (`localStorage`), and you can export a backup anytime.

## Features

- **Live "time since last potty" timer** with a color-coded ring (green →
  amber → red) based on a target hold time you set.
- **One-tap quick log**: pee/poo/both outside, accidents, walks, water,
  food, and a crate start/end toggle — each logged with the current time.
- **Custom / backfill entries** if you forgot to log something in the
  moment, with an editable date & time.
- **Full history** with filters (successes, accidents, food & water,
  walks), grouped by day, editable and deletable.
- **Crate training tracker**: start/stop sessions, record whether she was
  calm, whined, barked, or had an accident, a settable goal (minutes), a
  progress bar, and your all-time best calm session.
- **Insights**: success rate, average hold time trend (the key metric for
  "is she learning to hold it longer"), accidents per day, and a
  breakdown of where she goes.
- **Reminders** (optional, via browser notifications) before she's likely
  due for a break.
- **Light / dark / auto theme**, CSV and full JSON export/import, and a
  reset option.

## Running it

No install needed — it's static HTML/CSS/JS.

```bash
# Option 1: just open it
open index.html        # macOS
xdg-open index.html    # Linux

# Option 2: serve it locally (recommended, avoids some browser file:// quirks)
npx serve .
# or
python3 -m http.server 8080
```

Then open the printed URL in your browser (works great on your phone too
— on iOS/Android you can "Add to Home Screen" for an app-like icon).

## Deploying

Since it's just static files, you can host it anywhere:

- **GitHub Pages**: enable Pages for this repo (Settings → Pages → deploy
  from branch), pointing at the root.
- **Netlify / Vercel / Cloudflare Pages**: drag-and-drop the folder or
  connect the repo — no build command needed.

## Data & privacy

All data lives in your browser's `localStorage` under the key
`pawtrack:v1`. Nothing is sent anywhere. Because it's local to one
browser, use **Settings → Export full backup (JSON)** if you want to move
your history to another device, and **Import backup** there to restore
it.

## Project structure

```
index.html     Markup for all screens (onboarding, today, history, crate,
               insights, settings) plus modal/toast containers.
styles.css     Design system: warm color palette, typography, components.
app.js         All app logic: state, timers, logging, charts, storage.
manifest.json  Web app manifest (for "Add to Home Screen").
```
