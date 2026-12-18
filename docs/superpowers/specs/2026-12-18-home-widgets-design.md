# Home widgets: contextual tiles that know what you did (design, 18 Dec 2026)

Owner direction, 18 Dec: shortcuts are what is **always** on Home. Everything else on Home is **contextual**: it shows because of what is happening now, and leaves when it is no longer useful. The next-up tile is already one such thing (the next trip, call or place from the calendar). This spec lets Home treat it as the first **widget** (sharing space and presentation, its rules untouched) and adds the second: a **habit widget** that knows whether you did a daily thing (example: a daily meditation in an audio app), without a tap.

Owner-approved mockup (private plans folder `habit-widget-2026-12-18`): ask → one or two questions → pick a size (three sizes in a carousel) → the tile on Home → it ticks itself once you listened.

## 1. What a widget is

A widget is three rules and a look, never code:

- **When it shows** (its window): from the rules of its kind. Next-up: from shortly before the event until it is over (unchanged, decisions log 8 Dec). Habit: a daily window the owner chose ("mornings until done", "all day"), and only until it is done (or, if the owner chose a tick, until the window ends).
- **What it shows**: a fixed layout per size, built from Misura's own parts (label, title, line, one button). Never generated UI.
- **When it counts as done** (habits only): a rule checked by code (§4).
- **How urgent it is**: a time. Next-up: its estimated start, or its estimated end once under way (delays included; `nextUp()` exposes the times it already computes, its event selection unchanged). Habit: the end of its window. Sooner = more urgent.

No general widget framework (Astra, 18 Dec): `nextUp()` stays independent; Home shares only a small **candidate** type (id, urgency, done, the sizes it can take and their heights) between next-up and habits, for space and presentation.

Deciding whether a widget shows is **rules only, no model call** (as the next-up tile): instant, free, the same every time, and explainable. The model's only job is at creation: turning the owner's words into these rules (§6).

## 2. Kinds and sizes

| Kind | Source of truth | Sizes |
|---|---|---|
| Next-up (exists) | calendar + trip facts | tile only (as today) |
| Habit (new) | the habit's rules + what the phone reports (§4) | small (a line), medium (tile), large (tile + this week) |

**Small** is a Home line like a shortcut: the app's mark, the title, a ring at the end; done = title in text-2 and the done mark. **Medium**: app mark + app name (label), title, one line, Play (opens the app or the saved target). **Large**: medium plus this week as seven dots (filled = done, ring = today) and "N of M days this week". Done: the same tile, cover drained to grey, line "Done today at 7:40 · 12 min", the done mark in place of the button. **Done mark** (18 Dec, owner-approved): drawn, never the stock ✓; Misura = an orange cut tick on line and tile; Nothing = DONE in dot capitals on the line, a seven-dot tick on the tile (design-system §13).

**Cover image**: a habit tile's background is the cover the app itself gives its media session (the image the system player shows), cropped to its largest fully opaque rectangle so it fills the tile edge to edge, with a dark fade from the text side so text reads; the last cover is kept so the tile has it before today's first play. No cover: the app's mark on the plain card surface. Both looks through tokens (design-system §13).

## 3. Home: one order for the space

One pure allocator decides Home's room, from measured heights **and** the six-line budget (replacing `shortcutsBesideTile`; measurement stays in Compose):

1. **Reserve** what is reserved today: the header, tasks (yours, failed, running), the first three shortcuts that fit, and a line holding an inline failure or a rename.
2. **Unfinished widgets by urgency**: prefer showing both jobs over showing one bigger, so a habit shrinks to its line before it can push the next-up tile off. **One slot** (owner, 18 Dec, after the phone run): Home has one tile, in the next-up tile's place under the clock: next-up whenever it has something; else the most urgent unfinished habit that has a tile size (at its size: large → medium → its line); else a done habit's tile; else nothing. Every other widget is a line directly under the slot (unfinished by urgency, then done), above the tasks and shortcuts. No carousel; when next-up goes, the habit takes the slot back at its own size.
3. **Fill** what is left with shortcuts 4–6, then **done** habits (only those set to tick; "hide when done" ones are gone).
4. Trip facts last from spare room, as today.

- **Shrink before vanish, but lines can vanish too.** A habit that doesn't fit as a tile becomes its line; when tasks already fill the six lines, a habit line disappears like a shortcut does (Earlier counts tasks, not widgets). Next-up has no line size and disappears when it doesn't fit, as today.
- **Nothing reorders while you look**: recomputed on resume, the minute tick and a widget's state change, never mid-gesture. Headline and clock rules unchanged.
- With only next-up present, every layout is exactly today's: the existing height-sweep tests (`HomeTileShortcutsTest`, `HomeNextUpTest.tileBeatsShortcutsFourToSixButNotTheFirstThree`) are extended, not replaced.

## 4. Done detection (habits)

The phone already reports what plays: an audio app's media session (title, how far in, playing or paused), which Misura can read through the notification access it already has (`MediaSessionManager.getActiveSessions` with the listener component). Rules, per kind of evidence, never per app:

- **Finished a session** (`finish`, owner decision 18 Dec after the phone run and an Astra check; replaces the minutes rule, whose length did not fit sessions of varying length): one item of the habit's app was played to the end today, i.e. that item's playing time in today's accounting day reached 90 % of its length. Items are told apart per app by a hash of the media id, else of the title (not the length, which can arrive late); hashes only, in the sealed store. An item is finished whenever its time today is at least 90 % of its known length, also when the length is learned after the time was played. Only time spent playing counts: seeking to the end adds nothing; half yesterday and half today is not a finish; switching items while playing splits the time between them; a finish stays when the next item starts. An item without a length can't tick by itself (the tile says so; Mark done works). Not refused at creation for missing metadata (an idle app may have no session to look at).
- **Tapped** (`tap`): the owner ticks it on the tile (long-press menu "Mark done"). v1, the fallback for anything the phone can't see.
- Later, only when a real habit needs it: app open for N minutes (needs usage access), a notification from the app with given words.

Counting: callbacks report changes only, never periodically, so the counter stores which item began playing and when, and closes the interval at the next change (a pause, a stop, or another item); an open interval is evaluated on Home's refresh and on changes (no polling service). Initial state is read when the listener connects. Kept per app per item per **accounting day** in app-private storage (item hashes, never media titles). The accounting day is one fixed boundary for all habits, 04:00 local, so a session after midnight counts for the evening before; a habit's window is separate (when it shows), and "all day" means 04:00–04:00.

Accepted limits (v1): **playback proves playback, not the habit** (a short clip from the same app played to its end ticks it; Mark done and swipe stay). Replaying half of an item twice in one day also ticks it. An app that doesn't publish a media session, or an item without a length, can't tick by itself; use tap or Mark done. Audio left playing in a pocket counts. If Misura's listener is disconnected (after an update), time is counted from when it reconnects. Descriptions written with the old minutes rule are read as `finish`.

## 5. Gestures and Settings

- **Swipe** (as the next-up tile and task lines): hides that widget **until its next window** (habit: tomorrow; next-up: that event, unchanged).
- **Long press** (as shortcuts): Rename, Change size, Mark done (habit, when not done), Remove.
- **Settings → Widgets**: one row on Settings opens a list: every widget with an on/off switch (off = kept, never shows); swipe a habit's row to remove it. Next-up has no remove. Next-up is listed (its switch replaces nothing today; off = no tile).

## 6. Making a widget

The screens are fixed now; only **who writes the rules** changes:

- **Phase 1 (now):** the habit rules are a small JSON description. During development it is written here (by the developer's coding agent) and loaded on a debug build by an adb broadcast; release builds don't accept it. This is how the first widgets get made and tested before the phone makes them.
- **Phase 2 (on the phone):** a new agent tool `make_widget` returns the same description. The flow: the owner asks ("make me a widget for my daily meditation"); the model asks what it can't infer (when it counts as done; when it should show), one question at a time with tap answers (existing ask pattern); then a **pick card**: the three sizes as real tiles straight on the screen (no container, about 88 % scale, neighbours peeking), swipe sideways, the size name under them, **Add to Home** and **Change**. Change = type it ("show my streak", "hide it when done"): the model returns a new description and the previews redraw. Add binds to exactly what was shown (digest over the description and the chosen size, as shortcuts and routines).

The description (both phases):

```json
{ "kind": "habit", "title": "Daily meditation", "target": <a shortcut Target: the app, or a link inside it>,
  "window": { "from": "04:00", "until": "12:00" }, "done": { "finish": true },
  "whenDone": "tick", "size": "medium" }
```

`target` reuses the existing shortcut `Target`; the app is derived from it (one app identity). `done` is exactly one of `"finish": true` (a session played to the end) or `"tap": true` (18 Dec review: a boolean, not an empty object, so the model's schema can state it). `whenDone` is `tick` or `hide`. `window.until` may be `"04:00"` of the next day (all day). Validation: an installed app, minutes 1–180; anything else is refused with a reason (Phase 2: the model hears it and asks again). Stable id, on/off, hidden-until, done history and the week's dots live in storage, never in the model-written description.

## 7. Structure

- `core/widget/`: the habit description, its window/done/urgency as pure functions of the description, the day's evidence and the clock, and the `Candidate` type; `core/shortcut/` or Home: the pure allocator of §3 (candidates + tasks + shortcuts + measured heights → what shows, as tile or line). `nextUp()` unchanged except exposing its estimated times.
- `app/widget/`: the store (Room table, encrypted like other owner data), the media evidence counter (listener-side), the debug loader (Phase 1), the tile and line composables (both looks).
- `HomeScreen`: `shortcutsBesideTile` and the one-tile fit become the allocator call; task and shortcut rendering unchanged.

## 8. Tests (planned)

Core: `homeSurface` cases (only next-up = today's layouts, pinned; next-up + habit both fit; short screen: habit shrinks to its line, next-up yields last of the tiles only when it doesn't fit; first three shortcuts never move; done tick sinks below shortcuts; hide-when-done gone; one tile, in the slot); habit window and the 04:00 accounting day across midnight; media minutes summed across pauses and sessions, an open interval counted at refresh; six tasks leave no habit line. App: listener → counter → store → Home route test (Robolectric, scripted media session) seen red on the prior source; tile both looks (cover / no cover, done grey); swipe hides until tomorrow; Settings switch. Phone: new M0 hand task (play a session, tile ticks without a tap; a train in the calendar shrinks the habit to its line).

## Design check

Astra (Codex), 18 Dec, before code: keep widgets a Home concept, no general framework; one allocator with measured heights and the line budget (prefer both jobs over one bigger); drop the end-of-item rule; count playing intervals from state changes; one 04:00 accounting day; reuse `Target`; keep state out of the model-written description; cut the 30-minute window minimum. All folded in above.

## 9. Out of scope

Custom apps in the app grid; widgets on the lock screen; more than the two done rules; a model deciding visibility at run time; widgets other people share.
