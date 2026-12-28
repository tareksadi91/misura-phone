# Misura design system

Status: rewritten 11 Nov 2026 for the "screen talks, cards ask" model. Sits under `docs/SYSTEM.md` §2–3 (that file wins). Visual reference: `design-system.html` (3a flow + component sheet); square flow: `flow-mockup.html`. Both are built by `scripts/build-mockups.py`. The v1 card pages (`archive/card-system-v1.html`, `archive/component-guide-v1.html`) describe the cards built so far in `app/.../cards/`; they are history, not the target. **20 Nov: §12 records the accepted visual uplift and its native implementation mapping. Working behavior, native colors/grid/radii and the app-list transition remain protected. Native verification is recorded in SYSTEM §5.**

## 1. Principles

1. **Screen talks, cards ask.** What Misura says or does is plain text on the screen: your words, its steps, outcomes, home. A card appears only when you have something to do: pick, decide, answer, approve. State is never a card.
2. **✓ means done, nothing else.** ● orange = Misura working (also marks its reasons). *will* = happens on your tap. ✕ = failed, always followed by a card that offers the fix.
3. **One tap commits.** Solid orange sends, books or creates. Everything that tap does is on screen at the moment of the tap: the card says it, and *will* steps above it list only what the tap does beyond the card (several effects); a single-effect card has none. Voice and typing start, steer and edit; they never commit.
4. **Back walks the cards.** Nav line on top: ‹ back one card; where you are and "n steps ›" (history). The system back gesture does the same.
5. **Talk to the card in front.** While you speak, that card docks small at the bottom; your words are about it.
6. **One card, one surface. Tiles mean tap. Buttons say the verb.** Text inside a card sits on the card, never boxed. Only tappable things are tiles.
7. **Keep decoration scoped.** No gradients, glows or filler copy ("Answer ready"). The accepted §12 exception is decorative ASCII: non-interactive, stopped offscreen or with system motion disabled. Built 21 Nov: it extends from home through the whole task (working, cards, done, answer, Earlier) at quiet strength, behind solid cards (see §12 Atmosphere).

## 2. Tokens

### Color (dark only)

| Token | Hex | Use |
|---|---|---|
| `screen` | #080706 | Behind everything; the screen layer's ground |
| `surface` | #262423 | Cards (was #32302e until 14 Nov: too loud on black) |
| `surface-sunk` | #1c1a19 | Input field and inset controls |
| `text` | #efeeec | Primary text |
| `text-2` | #adaaa8 | Labels, steps in progress, line icons |
| `paper` | #efeeec | Option tiles, light controls |
| `ink` | #110f0e | Text on paper and on orange |
| `orange` | #f47b30 | Commit fill, forward outline + label, active pin, selected edge, Misura's dot, failed ✕, the current position on a progress strip (the next-up tile's "now" segment) |
| `outline` | #82807e | Grey outline button edge |
| `tile-label` | #adaaa8 (Misura) / #d71921 (Nothing) | The next-up tile's label: text-2 in Misura's look, the accent red in Nothing's (a widget header, §13) |
| `onImage`, `scrim` | #f2f2f2, #000000 (both looks) | Text over a picture and the black of its fade and text shadow (the habit tile's cover, §13) |
| `you` | #4285f4 | Your location on maps, nothing else |
| `star` | #fbbc04 | Rating star, nothing else |

One orange replaces v1's two (`#f65400` fill, `#fe843d` text). Contrast (WCAG): text/surface 11.4, text-2/surface 5.7, ink/orange 7.0, orange/surface 4.8, orange/screen 7.4, ink/paper 16.5, outline/surface 3.3 (non-text).

### Type

Jost owns display/card titles; Hanken Grotesk owns reading/controls; IBM Plex Mono Medium owns source metadata/clock. All are bundled with OFL notices. Sizes below are role units multiplied by native K=1.5; Android font scale still applies. See §12 for the scoped adoption.

| Layer | Role | Size / weight | Example |
|---|---|---|---|
| Screen | `said` | 19 / 300 | "Find the best bibimbap in Kreuzberg." |
| Screen | `echo` | 16 / 300, `text-2` | “Friday 19:30 for four…” |
| Screen | `outcome` | 34 / 300 | "Booked." |
| Screen | `step` | 13.5 / 400 | "Table for 4 free at 19:30" |
| Screen | `nav` | 12 / 600, `text-2` (‹ part in `text`) | "‹ 3 places" |
| Screen | `clock` | 46 / 500 | "16:42" |
| Screen | `home` | 30 / 500, Jost | "What should we do?" |
| Screen | `date` | 12 / 500, Hanken | actual localized date |
| Card | `label` | 11.5 / 500, `text-2` | "WhatsApp · FriendC, FriendB, ColleagueA" |
| Card | `body` | 14 / 400, line 1.35 | the exact message |
| Card | `title` | 17 / 700 | "Namsan" |
| Card | `big` | 28 / 800, tracking −0.045em | "19:30" |
| Card | `button` | 14 / 700 | "Book & send" |

Rule: **a card uses at most three roles besides `button`.** (Question card: label + body; a tool's own card can add a title: a routine card is label = schedule, title = what it will do in a few words (remove/run: the routine's title), no body: the exact prompt is not shown (owner 15 Dec), and the card is only its label and title with no gap under the title; it always takes a tap, never a spoken "go". Place card: title + label + body.) Outgoing content is never truncated; a long draft scrolls inside the card with the commit button kept at its end.

### Space and corners

| Token | Value | Rule |
|---|---|---|
| `screen-r` | read at runtime | `WindowInsets.getRoundedCorner()`; mockups use 20 (3a) and 23 (square) |
| `m` | 6 | Card inset from the screen edge |
| `card-r` | `screen-r − m` | Concentric with the screen |
| `p` | 6 | Tile inset inside a card |
| `tile-r` | `max(card-r − p, 4)` | Buttons, rows, photos, map, controls |
| `gutter` | 16 | Screen-layer text inset from the edge |
| tile gap | 4–6 | |

One radius per level, always nested inside the device's real display corner (3a: read at runtime from `WindowInsets.getRoundedCorner`, floor 20 → 14 → 8; square: display 6.5 mm = 32.5 → 26.5 → 20.5, so 42-tall buttons read as pills).

## 3. Screen layer

Plain text on `screen`. Tappable only to open or show more (nav line, steps → history, task row → task, event row → event, widget → its app); never to commit, which stays on a card's button. No tile look: screen pieces stay plain text, with 48 dp targets.

| Piece | What | Rules |
|---|---|---|
| **Listening** | While you hold the key | orange waveform (7 bars) + "Listening" in `text-2`, bottom left, in the field's place; your words are not shown while you speak (15 Nov, his call), they appear as the Echo after; if a card is in front it docks below (§4 Docked). The landing-page tour still shows the words: it has to tell the story without sound |
| **Echo** | Your words after you let go | `echo`, top of the screen, in quotes |
| **Step** | One line per thing Misura checks or does | app mark (16, `text-2`) · plain sentence · state on the right: ✓ done, the **orbit** while working (the orange dot with two small ones circling, 1.8 s and 2.9 s, one speed everywhere), the **ring** when it is ready for your go (empty orange ring, a second ring beating outward every 2 s; the line at full brightness), ✕ failed (orange). Each tool supplies a readable label and a one-line result; never a raw tool name |
| **Answer** | What Misura says back | `outcome` up to 24 characters ("Booked."), `said` up to 160, longer ones in `echo` size, `text` colour; **with cards under it** (item cards, near-me list) the answer is their caption: card body size (`T.msg`, 14 units), `text` colour, whatever its length, and the cards keep their height (the screen scrolls instead); plain text, as long as the question needs (a fact: one sentence; an explanation: up to ~120 words) |
| **Past exchange** | Something said earlier in this task | Echo · its steps · the answer in `echo` size, `text` colour. Quieter than the exchange in front; not announced |
| **Outcome** | The result of a run | `outcome` ("Booked.") with its ✓ steps under it; no card |
| **Nav line** | Where you are + back | Top of the screen. Root of a task: what you asked, "n steps ›". Deeper: "‹ previous", current name |
| **Event row** | Home: what's coming up | One baseline per row: day (`text-2`) + time, title; detail line under the title; newest time in orange; rows 12 apart |
| **Widget** | Something you asked Misura to build (step counter) | Screen piece, not a card: shows state. Home "now" group, compact (label, number 22/400, bar, label) |

Bars: a smooth 4–6 px bar is allowed for a quantity against a goal (steps of 10,000). Task progress is never a bar or meter; it's steps.

**Misura's own mark** (6 Dec, owner pick): the **orbit** frozen: the orange core dot with two orbs on one orbit, opposite (core r .19 of the box; orbs r .105 at 75% and .085 at 50%, orbit .37, at −55° and 125°). The orbs are larger than in the moving sign so they hold at status-bar size. App icon: orange on `#0A0908` (adaptive, mark 45 dp in the 108 dp canvas), monochrome layer for themed icons. Notifications show the state, never the bare mark: ✓ result or done, empty ring needs you, ✕ problem, the orbit while working, the listening bars during a voice conversation; accent orange. The plain dot stays the site favicon and Misura's voice on cards; it is never a status-bar icon (Android's overflow sign is a dot).

App marks: a step that works through an app shows **that app's own one-colour mark** (the themed-icon layer apps ship for Android 13+, read from the installed app), tinted `text-2`, 16 px. If the app has no such layer, the solid shape of its icon's foreground is the mark when it covers 2–60% of the 72 dp safe zone (a small logo on a background, not a picture filling the icon; occupancy only). Otherwise, or when the step isn't one app, it falls back to a line icon. Line icons: thin single-colour (1.4 stroke, 16 px) in `text-2`: pin (maps), search (web look-up), bookmark (a note kept or forgotten), star (reviews), bowl (restaurant), calendar, chat (messages), heart (health), grid+ (widget), car (rides). No coloured app badges. Misura itself is the orange dot.

## 4. Cards

Only for something to do. Sit at the bottom in thumb reach, sized to their content.

| Card | Anatomy | Actions | Used for |
|---|---|---|---|
| **Place card** | photo mosaic (1 big + 2 small) · PICK tag on the big photo's top-left corner for the recommendation · `title` alone on its row · facts row: ★ rating (count), `label` kind · price · distance ("650 m", from 1000 "1.2 km"; straight line from the phone) · a reason with orange dot: the pick shows Misura's line (3 lines on the card, in full in the detail), every other place its own short reason (one good thing, at most one catch, from the reviews; never stars, counts, distance or hours), none when there is nothing specific (no blank gap) | the card is the tap target (opens detail) | Places in a carousel |
| **Place detail** | full card under the nav line: bigger mosaic · title + rating · label with hours and walk · two review lines (star icon) | Forward (Reserve) + Secondary (Directions: opens the Maps route from where you are, not yet started; Maps chooses the mode) | One place |
| **Map** | Lighter sage plane with dark labels and dark-edged pins; paper = option, orange = current place, blue = you. Existing real map/data/credits stay. Expansion preserves the loaded native map and camera; live verification is recorded in SYSTEM §5. | tap → full screen with names on pins, current place docked | Above the place carousel (strip); full screen |
| **Question card** | `label` (who / where / what) · optional `title` (a tool's own card: what the tap does, in a few words; tap only) · `body` (the exact thing) · optional embedded preview (e.g. a widget) | ≤ 1 Commit or Forward + ≤ 1 Secondary | Approve, offers, incoming messages, problems (after ✕), "nudge ColleagueA?" |
| **Docked card** | small thumb · label · name | tap to bring it back | The card you're talking about while you speak or Misura works |
| **Live** | readout + controls | controls | Music (and later navigation, rides): the one card that's a control, not a question |
| **Option rows** | paper rows inside a card | rows are the targets | Non-place choices (which contact, which time) |

Carousel: one place per card, the next one peeks at the edge, no dots. Swiping moves the map's orange pin. Decision screen layout: map on top, carousel at the bottom.

Problem = question card after a ✕ step: what failed, whether anything went out, the fix as a Forward button ("Send as SMS"); a retry creates a fresh draft that needs a new approval.

## 5. Elements

### Buttons

| Kind | Look | Meaning |
|---|---|---|
| Commit | solid `orange`, `ink` label, trailing → | Sends, books, creates. Label names every effect ("Book & send", "Add to home"). At most one per screen |
| Forward | `orange` 1.5 px outline and label | Moves forward, nothing sent (Reserve, Draft a nudge) |
| Secondary | `outline` 1.5 px edge, `text` label | Anything else (Don't, Change, Directions, Not now) |
| Option | `paper` tile, `ink` label | One of several to pick |

### States (every tappable element)

| State | Treatment |
|---|---|
| Pressed | scale 0.97, 120 ms; paper/orange darken 6% L |
| Disabled | 40% opacity; the card says why |
| Working | label replaced by the step stream above ("Sending" step ●); button not tappable |
| Selected | 2 px orange inner edge plus ✓ (never colour alone) |
| Focused | 2 px `text` outer ring, 2 px offset |

Minimum touch target 48 × 48 dp, including pins, the nav ‹ and option tiles.

### Long-press menu

Long-press a card (and a TalkBack action with the same items): Open in app (e.g. Open in Google Maps), History, and a state-dependent third item: "Cancel" before anything is dispatched; afterwards "Stop tracking", which says plainly that it doesn't undo a send.

### Task line swipe (variant C, 16 Nov)

Only a horizontal drag starting on the line counts; the line follows the finger 1:1. Keep mandatory system gesture edge zones for Android, vertical scrolling and tap-to-open. Behind the line a `surface` band grows from the right, inset 3 u top/bottom and 6 u right, with 8 u corners, and it runs out to the screen edge (the lines sit inside the side padding). Right aligned at 18 u: an 11 u drawn cross (1.6 u stroke), 6 u gap, and Dismiss in task-line size, weight 600. Cross and word fade from 14 to 40 u travel, `text-2` until past half the line width, then `text`. No orange or new colour.

Release past halfway: slide out in 200 ms, then collapse height in 180 ms; the bottom-anchored home lines above settle. Shorter swipe returns in 180 ms with the mockup’s spring-like ease. System animator scale applies; disabled animations remove without movement. TalkBack offers Dismiss on the same line that opens the task. The waiting message card takes the same swipe with the word Don't (3 Dec): it leaves the messages unsent ("Left it."), never while Undo counts down or a send runs.

Dismiss stops running agent work, keeps a waiting draft, and persists into Earlier across restart; a grouped working line dismisses its represented tasks. In Earlier, the same gesture and TalkBack action say Delete: permanently remove the conversation, saved turns and item photos, with no undo. Discard waiting drafts first; nothing is sent by either action. Already approved sends keep their controller evidence and cannot be recalled. Opening alone keeps dismissal; new words follow the existing old-task rules, and a fresh go on the reopened draft lets its list continue.

### Motion

150–250 ms, ease-out (quint). Steps fade in as they happen; a card rises from the bottom when it needs you; finished steps fold into the nav line; card swaps cross-fade in place. No decorative motion. Reduced-motion: no movement, fades only.

## 6. Layouts

| Screen | Layout |
|---|---|
| Listening | Waveform + "Listening" at the bottom (above a docked card if any); no words until release |
| Working | Echo + steps from the top; docked card at the bottom if the work is about one. **A waiting message card stays at the bottom while Misura works on another request in the same conversation (16 Dec):** the same Approve card, same tokens in both looks; its Send goes out at once; a spoken go is not armed until the work ends (tap only) |
| Thread | Any task after the first thing you said: the exchange in front starts at the top of the screen (echo, steps, answer); earlier exchanges sit above it, one scroll up, 28 apart. "n steps ›" shows the whole thread from the start |
| Decision | Nav line · map (top) · place carousel (bottom). **With a card docked under it (11 Dec):** what was found stays in front and the card (message, question, problem) sits at the bottom on the request field, at thumb height. Cards never change size: the space comes back in one order, the map narrows and fades out below 120 dp, then every card's photo shrinks together and fades out below 60 dp (PICK moves beside the name), last the docked card scrolls inside its cap. One value (the height the screen has) drives it, one timing (360 ms ease-out quint) when a card comes or goes; nothing jumps at a threshold. Once a message card is done (sent, nothing more to do) it leaves, the map grows back and "✓ Sent to <name>." sits above the map (`step` text). Same for found things (items), which have no map. The same rule holds whatever made the screen smaller (keyboard, small phone, large text). Real-scale mockup: private plans folder, 11 Dec |
| Detail | Nav line (‹ back) · place detail filling the screen |
| Approve | Nav line · echo (+ *will* steps if the tap does several things) · question card at the bottom |
| Done | Nav line · outcome + ✓ steps; no card |
| Home | "Now" group on top (clock left, compact widgets right) · at the bottom: open tasks as lines (ring = ready for your go, ✕ = failed, orbit = running; one running task by name, several as "Working on 3 things"), then kept shortcuts as lines (app's one-colour mark in `text-2`, 16 u, line-icon fallback; all white, no highlight; tap = opens its target straight away; with no target, a new task with the saved words; a target that will not open falls back to the saved words, or, with none, shows "Couldn't open. Try again." under the line and the line stays; swipe = Remove; long-press opens a menu on shortcut lines only: "Rename", then "Remove from Home"; Rename turns that line into a one-line text field in place on the menu's surface (14 dp corners), the app mark stays, the title is selected, Done saves, Back or a tap outside cancels, the question field steps aside; holding on after the long-press and moving the finger more than 8 dp up or down closes the menu and lifts the line (menu surface, shadow, 1.03 scale) while the others slide to make room, letting go drops it and saves the order; TalkBack gets Rename, Move up and Move down actions), then "Earlier ›" (all tasks) · **at most 6 lines above Earlier, tasks included** (yours → failed → running → shortcuts, at most 6 shortcuts, 10 Dec; was 4 and 3; the next-up tile gets its room before the 4th–6th shortcut, never before the first three; "Earlier · n still open" counts tasks only; 18 Dec: widgets (next-up, habits) share the room through one allocator: tasks and the first three shortcuts are reserved, unfinished widgets by urgency (both jobs before one bigger: a habit shrinks to its line before next-up can go; one habit tile at most), then shortcuts 4–6, then done habits; a habit line counts as a line, a tile only by its height; habit tiles sit above the lines, habit lines after the shortcuts) · with any line on Home the headline goes and the field's one-line placeholder asks "What should we do?" · cards above them only for what comes to you or runs on a clock |
| App list menu | Long-press on an app row: one rounded popup above the row. Each published shortcut is a **split row**: its name (opens, flex) · hairline divider (`outline` at 20%) · "+ Home" (14 sp, `text-2`; "On Home" in `text` once kept), both parts at least 48 dp and separate accessible nodes ("Open X", "Add X to Home" / "Remove X from Home"). Then a divider, "Add to Home" / "On Home · remove" for the app (not for Misura-made items), Pin, App info. **Home full:** the popup switches to "Home is full. Replace one:", the six kept (mark + title) and Cancel; no least-recently-used guess. The menu stays open in every outcome, no toast: the row flips and "Added to Home" is announced politely; a storage failure shows its message inline in the menu. The Home line it makes shows the shortcut's own label alone after the app mark ("Check-in", never "App · Check-in"); the mark names the app, in both looks. |
| Content rows (24 Dec) | **Found content from one app, no prices** (episodes, songs, articles): no card. Misura's line (card body size), 14 u, the app's name in the Settings group-name style (11, `text-2`; Nothing: dot capitals), then one plain line per find like Home's lines: cover 40 u square at 8 dp corners on the left (all or nothing per set), 10 u gap, the title in `step` at weight 500 (up to two lines) over the detail in `date` (one line); the pick puts a 5 u accent dot and PICK (card label type, `text`) before its detail. 48 dp minimum line, 6 u above and below; the line opens its find. Same in both looks through the tokens (accent orange / red, dot capitals in Nothing). Priced finds, web finds and mixed apps keep item cards. Approved mockup: private plans folder, 24 Dec |
| Notes (14 Dec) | **Grouped list without containers** (debug builds): back line "‹ Home" + "Notes", then groups Today · This week · Earlier, each a group name in the Settings group-name style (11, `text-2`; Nothing: dot capitals) over plain task lines (two lines of the note, then "<how> · <time>": today HH:mm, this week the weekday, earlier "d MMM"). Quiet last lines: the references line only when the last refresh failed, as the last line. **Long-press a note** (15 Dec): the Home line menu (`MenuPopup` + `MenuItem`) with Share (that note's plain words) and Delete; swipe stays; TalkBack gets the long-press label "Share or delete" and the same two as actions on the row. Bottom row: the search field plus a **round field button** (the pencil; the field's own surface, Misura outlined, Nothing filled: `fieldSurface`, `FieldButton`). **Editor, full screen** (new and open notes): nav line "‹ Notes" with "typed · now" or "Delete" (`text-2`) on the right; the words large (`said`, text colour; placeholder "Write a note…" in `text-2`); bottom row rides on the keyboard with "Done" (commit colour) on the right and, on the left, the **format buttons** (15 Dec, PR B): round field buttons B · I · • · ☐ (the pencil's `FieldButton`, 52 × 48 dp, 8 dp apart). B and I are toggles: on = filled in the text colour with the letter in ink (both looks through `M.text` / `M.ink`), TalkBack "Bold, on" / "off". No Markdown symbol on screen: bold and italic as styles (bold = weight 700 of the look's sans; italic = synthesized slant, both fonts have only a weight axis, kept only if it passes the owner's eye check), list lines as visible glyphs "• ", "☐ ", "☑ "; a ticked line in `text-2` with its words struck through. A quiet "N / 400" past 300 characters (words only, glyphs not counted); one line of `text-2` for a problem (over the limit, not saved, empty note). |
| Settings (10 Dec) | **Grouped list**, settings pages only (task screens stay plain text): back line, page title (Jost 23/400; Nothing: NType82 Regular 26), then groups. A group = a small quiet name (11, `text-2`; Nothing: dot capitals) over rows in one rounded container (card corner, at least 20 u in Nothing's look), 2 dp of screen between rows, 14 u above each group name. A row: `step` text, one line; an optional value on the right (11.5, `text-2`) only where it says something; › when it opens a page; a quiet second line only where needed. Something Misura needs and lacks gets the accent ring (§3 "needs you") and its fix as a compact forward button in the row. Main page: needs-you rows (no name) · You (About you; last row "Share all notes", no chevron, debug builds only: every note as Markdown through the share sheet) · Routines (title left, when as the value, e.g. "Weekdays at 08:00"; no request text, 15 Dec; tap a row for Remove) · Side key (only once Misura has seen a side key: Hold "Talk to Misura", fixed; Double press = Off or one kept Home shortcut, picked from the same menu as Look, the shortcut shown by title with its Home mark before it; note "Double press runs one of your Home shortcuts.", 12 Dec) · Setup (Apps and notifications, Phone access "n of m", Model and keys, Look) · Done. Pages: You (About you editable + Save; What Misura learned: swipe to forget, correct by talking), Phone access, Apps and notifications, Model and keys (the key form as before) |
| Locked | Sleep screen: redacted compact cards (no message text, names per setting); any control opens unlock, then the review |

**Form factors** (same pieces, same rules): 3a 1080×2392 (build, demo): taller map, bigger photo mosaic, more empty screen on approve/done with cards kept at thumb height. Square 584×706 (landing page): map is a strip, steps fit one row.

## 7. Input

- **Voice:** hold the side Essential Key (accessibility service; fallback long-press power as default assistant). Said appears; the front card docks; release sends.
- **Text:** pull down anywhere → keyboard and a field tagged to the front card; ✕ clears the tag to ask anything.
- **Target** (task + draft revision) is fixed when you start and kept until you submit. A request about something already sent becomes a new proposal, never an edit of the past send.
- **Result:** the reply updates the same card (place → approve). Only a tap commits; if the content changed after you saw it, the card asks again.

## 8. Lifecycle

Working (steps ●) → needs you (card rises, one buzz) → committing (steps ●) → done (outcome + ✓, then folds into home state) or ✕ + question card. History ("n steps ›") keeps every step with its evidence.

## 9. Safety and state contracts

1. **Approval binds what was on screen.** The commit tap sends the digest of what was rendered: the card's content and its *will* steps. The controller approves only if it equals the stored payload digest; otherwise the screen refreshes and asks again.
2. **No moving targets.** While a finger or TalkBack focus is on a card, layout freezes; a revision change between touch-down and release cancels the tap.
3. **Browsing never commits.** Carousels, rows, map pins only select or open.
4. **One commit, several effects: allowed only with per-effect tracking.** "Book & send" creates one child task per effect (booking, calendar entry, each message). Each shows as its own step (✓/✕) and is reported on its own; a failure in one never hides the others. Until the controller supports one approval covering several child tasks, the app commits one effect per tap; the landing-page tour shows the target.
5. **Renderer mapping:**

| Task state | Screen | Card |
|---|---|---|
| `PLANNING` | steps ● | place carousel / map / detail when an answer is in |
| `WAITING` | step ● with the reason ("Waiting for Instinct") | none |
| `NEEDS_APPROVAL` | *will* steps | question card |
| `EXECUTING`, `CHECKING` | step ● ("Sending", "Checking it went out") | none |
| `OUTCOME_UNKNOWN` | step ✕ "Not sure it sent" | question card: Check status (checks only, never resends) |
| `DONE` | outcome + ✓ | none |
| `PARTIAL`, `FAILED`, `EXPIRED`, `CANCELLED` | step ✕ with what went out | question card with the fix (retry = new draft) |

6. **Several cards need you:** a stable queue, one standard card in reach, the others compact; new arrivals never replace a card you're reviewing.
7. **Instinct is the one automatic outgoing channel** (preparation, no approval). Messages to people and invitations always need the tap. Message content can never change which contact counts as Instinct.
8. **Honest blockers:** offline, hidden screen paused, Shizuku off: a ✕ step says which and whether anything went out. Nothing uncertain is replayed.
9. **Places without data:** photos and pins are optional; without them the carousel falls back to option rows with names and facts; an unresolved place asks for an address.
10. **Accessibility:** TalkBack label and role per piece; reading order nav → said/echo → steps → card (label, title, body, actions); step changes announced without stealing focus; accessible actions instead of swipe and long-press; 48 dp targets; reduced motion.

## 10. Decisions

- 3 Dec (night): message card = **Send** (Commit) + **Don't** (Secondary, grey outline); Edit is gone (say the change in the field; tap-into-text editing comes later with its own mockup and owner go). After a spoken go Undo takes Don't's place for 3 s. Swipe left on the waiting card = Don't (task-line swipe, variant C), TalkBack action "Don't". Every decline (Don't, swipe, spoken no, "don't send") ends on "Left it.". No mockup: button copy + the existing swipe (owner).

- 16 Nov (afternoon): task swipe uses variant C: grey surface band, cross + word, brightens past half width; Dismiss keeps the task in Earlier, Delete there is permanent. No undo; TalkBack actions and system gesture edges included.

- 15 Nov: approve card holds several messages: one block per distinct text (label = names, first block prefixed with the app), 11 between blocks; commit reads "Send 3". After a spoken go: the commit shows its meter and Edit becomes **Undo** for 3 s. The commit gate's go-ahead reads "Approve: Delete".
- 14 Nov: orbit = working, ring = ready for your go (no "will", no "Thinking"); still dot = Misura talking. Home = lines + "Earlier ›". Surface darkened to #262423. Card recipe: one left edge (text at card inset 6 + button padding 12 = 18), label 4 above its content, 14 from card top to text and from text to buttons; label + one focal thing + buttons; the button carries what the tap does. Working (deciding, no step yet): the orbit alone, 22, its centre dot on the left edge of your words.
- 23 Nov: sources are tags, not titles: superscript orange numbers in the answer, one line of "n site" pills (Plex, surface fill, 48 dp target) for three sources plus "+N", full title and address only in a bottom sheet with Close / Open ↗. Numbers follow the provider's list.
- 14 Nov: a task is a thread: earlier exchanges stay above the one in front; answers may be long when the question needs it; a web look-up is a step with the search line icon whose result names its source sites.
- 11 Nov (later): screen pieces tappable to open, never to commit; home shows recent tasks as rows.
- 12 Nov: no repeated lines: single-effect drafts have no *will* step; root nav hides your words while the echo shows them; carousel cards one height; map repainted in map tokens.
- 12 Nov: steps show the real app's one-colour mark, line icon as fallback (his call; still no coloured badges).
- 11 Nov: screen talks, cards ask; ✓ only done; back via nav line; decision screen map-top/carousel-bottom; one orange #f47b30; line icons; home groups; widgets are screen pieces; cards use ≤ 3 text roles; smooth bar only for quantities.
- 10 Nov (kept): input stays hidden (side key, pull down; visible talk control only if the Essential Key can't be captured); carousel stays; custom cards and rides cut from Demo 1.

## 11. Open questions

- ✕ in orange may not read as failure next to orange ● dots; fallback: a red used only for failures.
- Multi-effect approval in the controller (§9.4): build it, or keep one effect per tap in the app.
- Essential Key capture on Nothing OS (day-one check).
- Orange outline legibility in sunlight on the 3a.

## Local setup (19 Nov 2026)

A first-run/local-settings screen uses the existing screen background, Hanken roles, sunk input fields and verb buttons; no new tokens or decorative cards. Saved secrets display only saved-state hints, never values. New input is password-masked; Save is solid orange, Android settings links use orange outlines, Done uses grey. The entire screen scrolls above the keyboard and respects system bars. Notification switches have 48 dp targets and switch semantics. Setup is reached automatically when unconfigured or from the swipe-down app list; no permanent control is added to home.

## 12. 20 Nov visual adoption candidate

**Status: scoped adoption accepted on 20 Nov.** The maintainer accepted revision27 corrections and resumed V0. Native behavior remains authoritative; approval scrolling is adopted only after a native reachability failure, and recovery labels preserve existing callbacks. Progress belongs to SYSTEM §5, with execution detail in `../superpowers/plans/2026-11-20-visual-uplift.md`. Do not promote a planned/spec-only mock component into a release feature.

| Area | Adopted direction / delta | Preserve / verify |
|---|---|---|
| Foundations | Jost display/card-title direction, Hanken reading/controls, IBM Plex Mono metadata/ASCII; subtle input rim over existing sunk fill, solid rimless cards | Native role/color mapping is frozen below. Retain `K`, dp/sp scaling, grid and device-derived nested radii; font licensing and native multilingual fallback must hold. |
| Empty home | “What should we do?” headline plus distinct “Type a request…” field copy; readable actual date | Existing clock/task priority/Earlier routing, conditional history and shared Search apps field. Never hard-code sample date/content. |
| Atmosphere | Bottom soft ASCII texture with local irregular motion, quieter behind populated-home links/apps; listening gathers a voice-responsive band higher. **Built 21 Nov:** one continuous texture through a task, never cut mid-flow. Home full strength; working, done, answer and Earlier at quiet strength (bottom field only); approval, choice and place cards settle slightly quieter (about 35% of home) over 300 ms and return over 300 ms. Cards stay solid, so card text never sits on glyphs. Typing keeps hiding it, fading over the keyboard's 340 ms opening. **No abrupt background change anywhere in a flow:** every strength change, the quiet level for task links/app list, and the listening blend ease out (about 300 ms); voice level is smoothed; no on/off multiplier or formula switch may jump between frames. This also replaces today's instant cuts (quiet toggle when task links appear or the app list starts opening, listening on/off, typing focus). Working shows texture only after 1 s so short work never flickers. Redraws at 15 fps; fades run on their own clock. Listening: no band, curve or shape; voice brightens and stirs the same grain in the empty area above the headline while texture behind the Listening label and field stays faint. | No uniform travelling waves, text-shaped black cutouts or extra input animation. Actual voice level, existing bars/Listening, reduced motion, lifecycle, text contrast and frame time. Absent behind reading/approval. This is a scoped proposed exception to §1.7, not a blanket permission for decoration. |
| Cards/media | Quieter image/title/facts/reason hierarchy; stronger map/content separation; missing-media fallback | Existing card/action anatomy, exact task ownership, real map controls/data and applicable photo/map/provider credits. No new per-subject renderer. |
| Approval/recovery corrections | Bounded exact-draft scrolling with actions at its end; clear fresh-draft action wording; stronger focused input edge | Native defect not assumed from mock clipping. Verify grouped recipients/long text/IME/font scale first. Retry creates fresh approval; preserve digest binding, sent/unknown/unsent distinctions and Undo. These corrections are accepted for this rollout; native reachability checks gate layout changes. |
| First use | Centered chevrons + “Swipe down for apps”; separate supported-side-key tip | Small once-only cue, dismiss on successful use, persist acknowledgment, suppress during work/input/approval. No toast/tour. No hardware-specific pointer without known support/anchor; retain labeled fallback. |
| App-list transition | **Current implementation accepted and frozen by maintainer** | Leave app-sheet motion, spring/drag/reversal, row lighting, field/list position, IME/Back/scroll ownership and HomeScreen integration unchanged. Hints/background must not intercept input or cause jank. Compare baseline recordings; repair new visual work if it degrades transition. |

**Frozen native mapping (implemented locally):** keep all existing M colors, native K scaling, spacing and runtime radii. Jost owns T.who, T.word, ST.outcome and the new empty-home headline; IBM Plex Mono Medium owns T.src and ST.clock plus decorative glyphs. Hanken remains reading, controls, app rows, navigation and date. Preserve existing role sizes/line heights except the new headline/date roles. Input receives a subtle neutral rim and a stronger focus-only edge without changing padding/measurement. Keep screen #080706 and secondary ink #ADAAA8 rather than importing web differences. Calibrate real voice response and measure device rendering before claiming hardware acceptance. Player controls/artwork, automatic incoming cards, generated apps/widgets and sleep/notification features remain outside this visual implementation. The separate provider/settings delivery is complete and must not be redone here.


### Native adoption verification — 20 Nov

The uplift now uses the existing production functions. Both exact-message approvals and generic app-control gates have bounded scrolling with their actions at the end; an active Undo window follows the end through viewport changes. Structured approval scroll belongs to its exact task/digest key, and a generic gate revision cancels a press begun on the previous card. No send/retry callback or backend task semantics changed.

The mounted input rejects edits and app-search Enter/IME actions while listening, preserving focus, draft/query and the existing keyboard owner. A canceled fallback voice hold calls the existing cancellation path; spoken go/Undo retains independent typed text.

On plain-home request focus, immediately show only the mounted prompt row and native keyboard over the screen background. Hide clock/date, headline, task links, Earlier, guidance and ASCII throughout keyboard opening and closing; restore home once the keyboard is fully dismissed. For normal home composition, use a request-only native IME controller: 340ms open / 300ms close, gentle acceleration and deceleration. The mounted prompt keeps its existing IME padding and follows the same controlled keyboard insets; never add an independent prompt translation. Reverse from current insets, wait for control readiness, and blur after close completes. Fall back to platform behavior if control is denied. Keep reduced-motion/system duration scale behavior. While normal request owns focus or a pending opening, own platform Back before the IME can consume it; Back invokes the same controlled close. Release that callback on blur, close, cancellation and sheet/lifecycle takeover. External IME visibility changes still clear stale focus. This supersedes the earlier default-timing decision after the maintainer reported abrupt motion. An unconsumed tap outside the prompt dismisses the keyboard and clears focus; Back or the keyboard hide action also clears lingering request focus after dismissal. Retain the unsent draft and support tapping the prompt again. Do not clear focus before a newly requested keyboard has first opened. Keep task-reading/reply context, listening feedback, window fitting and accepted app-sheet/input/IME ownership unchanged. Cancel/transfer the request controller before sheet ownership takes over; never clear sheet focus from a stale callback.

Home distinguishes actually displayed open tasks from recently completed history. Cached native text measurements reserve Earlier before fitting task rows; hidden counts stay truthful. Clock/date/headline yield when a short window or large text cannot accommodate them. First-use guidance sits in remaining whitespace and acknowledges an actual settled app-list open. The pre-use side-key pointer is deferred because the app has no truthful pre-use capability/location signal.

Carousel uses one displayed photo; detail retains its mosaic. Photo result state is keyed to request identity so a replacement place cannot inherit the previous image/credit while loading. Complete author links wrap rather than ellipsize. Map changes repaint the existing native layer palette; live tile rendering and provider/distribution terms remain unverified here.

SYSTEM §5 owns completion/evidence. Physical voice calibration, daylight/frame timing and final manual TalkBack/rotation coverage remain separate validation; source/fixture checks do not certify them. All four frozen app-sheet source files remain unchanged.

### 21 Nov phone follow-up corrections

Owner approved compact required author credits inside photos. Use a 10 sp reading-face tag with 12 sp line height, paper text on a dark 82% backing, 4 dp / 2 dp inner padding, and preserved author links. Full names wrap and remain scroll-accessible at large font scales; credit only displayed photos. No separate metadata line under the image. This scoped metadata-size exception leaves global native roles/tokens unchanged. Google Places requires supplied author attribution wherever its image is displayed (https://developers.google.com/maps/documentation/places/web-service/place-photos).

Place previews reserve the same media/title/facts/reason slots, including missing media; the photo-free PICK shares the title row. Bound card scrolling on short/large-font screens rather than clipping text. Map expansion resizes the existing native map in place and preserves camera/selection. Misura settings uses the normal app row; accepted app-list motion, lighting and keyboard ownership remain frozen. Home task rows have transparent foregrounds over ASCII; reveal cue and swipe/TalkBack actions remain.

## 13. Looks (7 Dec 2026)

Misura draws in one of two looks. Layout, motion, states and every rule above stay the same; only type, colour and the Home texture change. Picked in Misura settings (**Look**); the choice is stored on the phone and open screens redraw.

- **Misura** (everywhere): the tokens and type in §2.
- **Nothing** (only offered where Nothing OS's fonts are on the phone; the default there until the owner picks): for people who chose a Nothing phone for its design.
  - **Colour:** screen #000000, surface #1c1c1c, sunk #141414, text #ffffff, text-2 #9b9b9b, outline #7a7a7a; the one accent is Nothing red #d71921 (orange's role, same rules: solid commits, outline moves forward).
  - **Type:** Geist (OFL, shipped) for everything read; weights that are 300 in Misura draw at 400. Ndot only for small labels (card label, Home's date as "MON, 7 DEC") and the clock (Ndot 57, 40 at K); small labels use Nothing's caps cut (NDot55Caps), always capitals as in Nothing OS. NType82 serif only for big numbers and short result words (the big word on a card, a short outcome); never for card titles or names. Ndot and NType82 are read from Nothing OS at runtime and never shipped (no licence to redistribute).
  - **Lines (Earlier, open tasks):** what you asked in text, the dot in red, the task's state in text-2; screen names (Earlier, Notes) in small dot capitals.
  - **Cards:** rounder (card corner at least 20 u, like Nothing's widgets; inner tiles stay concentric). Buttons are pills: commit = white with black text (Nothing's "on"), forward = white outline, secondary = grey pill (#2a2a2a); red is no longer a button colour, it stays for the selected pin, the reason dot, "needs you" and failures. Card titles in Geist semibold (17 at K): the serif breaks on names written in capitals, which places often are, and Nothing OS sets it only in mixed case and big numbers. Place facts stay one quiet line as in Misura's look (7 Dec: grey chips were tried and dropped, too crowded). A little more air between name, facts and reason (5 u). PICK and the photo credit are small black pills; the dot font's extra room above its capitals is trimmed so PICK sits centred. Same limits as Misura's cards: one-line title, one-line facts, three-line reason, every carousel card one height (checked at 130 % text).
  - **Texture:** the same Home atmosphere field and states (rest, listening, working, quiet, fades), drawn as a dot-matrix display: square 8 dp grid, each cell's strength picks a dot size instead of a character, no wobble, white at 55 % of the cell's alpha, red only in the densest cells.
  - Reference: NOS 5 lock screen, Quick Settings and Home (private design folder); the owner accepted the HTML mockup on 7 Dec.
  - **Found screen with a docked card (11 Dec):** no look difference; the giving-way order and timing are the same in both looks.
  - **Accent jobs added 8 Dec:** the current position on a progress strip (both looks: orange in Misura's, red in Nothing's); a widget's header label (Nothing look only: red, as Nothing's own widgets; in Misura's look the same label is text-2, token `tile-label`).

### Next-up tile (8 Dec 2026)

One temporary tile on Home under the clock and date, full card width, filled from the calendar (rules and windows: SYSTEM decisions log 8 Dec). Anatomy: top row = label (left) and the target app's one-colour mark (right); title; the trip facts line when there are facts (17 Dec); bottom row = detail (left) and one verb button (right): Open trip, Join, Navigate, Open event. While a trip is under way, a 14-segment strip (8 u high, 3 u gaps, 2 u corners) sits in the button row: done = `text`, now = `orange` (red in Nothing), remaining = `bar-off`. One line each for label, title and detail; the tile never wraps and within each state, short and long copy keep one height at 130 % text (the on-the-way tile has the extra strip row).

| | Misura | Nothing |
|---|---|---|
| Surface, corner | `surface`, card radius | #1c1c1c, at least 20 u |
| Label | Hanken 11.5, text-2 | NDot55Caps, red, capitals |
| Title | Jost 17/700 | Geist 600 17 |
| Detail | Hanken 12/400, text-2 (9 Dec: was 14) | Geist 400 12, text-2 |
| Trip facts (17 Dec) | Hanken 13/400, `text` | Geist 400 13, `text` |
| Button | forward: orange outline, compact | forward: white outline pill, compact |

The button is the compact forward button (9 Dec, as in the mockup): no arrow, 6 u vertical padding, no 48 dp height floor (Compose still widens the touch target to 48 dp), so the detail keeps its room. The tile is not tappable as a whole (only its button opens), swipes away like a task line (Hide), and yields first when Home is short of space.

**Trip facts line (17 Dec, owner-approved mockup).** One full-width line between the title and the detail, never beside the button (the detail row narrows for the button and cuts): "Platform 8 · B · Coach 12 · Seat 45" for a train, "Gate B44 · Seat 23A" for a flight, in the card line type and the text colour (not text-2), so it reads at a glance in a busy station. Once on the way, where you board drops: "Coach 12 · Seat 45" (the section goes with its platform; a section without a platform reads "Section B"). One line, ending in "…" when long. The delay stays where it was: "arrives 21:22 (+5)" on the way, "+5 min · in N min" before. No facts: the tile exactly as without them. The fit check counts the line's height. Values come only from the trip app's own notifications, each checked word for word (SYSTEM decisions log 17 Dec).

### Habit widget (18 Dec 2026)

A contextual Home widget that knows whether a daily thing was done (spec `docs/superpowers/specs/2026-12-18-home-widgets-design.md`, owner-approved mockup in the private plans folder). Three fixed sizes, built from Misura's own parts; Home has **one slot** for a tile, the next-up tile's place under the clock and date: next-up whenever it has something, else the most urgent unfinished habit that has a tile size, else a done habit's tile. The slot's habit takes the largest size that fits up to the owner's choice (large → medium → its line); every other habit is a line directly under the slot (unfinished by urgency, then done), above the tasks and shortcuts (SYSTEM decisions log 18 Dec).

- **Medium (tile):** the next-up tile's anatomy and paddings (12 u, 4 u between rows): top row = the app's one-colour mark (16 u) and app name as the label; title; bottom row = one line (left, ellipsizes before the button) and the button (right): **▶ Play** when the tap starts a reviewed app action (Daily Meditation), else **Open**, which opens the habit's target (23 Dec: a Play that only opened read as a broken promise). Same button, only the word. The line comes from the rule, short enough to sit beside Play on a narrow tile: a finish habit says "Today's session" before any play, "12 of 20 min" while a session is under way (played today of the current or last item's length), "Can't tick this one by itself" for an item without a length; a tap habit says "Today". Sits in Home's slot, exactly where the next-up tile sits (12 u gap above it).
- **Large:** medium plus this week (only days since the widget was made count; on its first day the line is the day's own, "Today's session") between title and bottom row: seven dots (12 u, columns sharing the width; filled `text` = done, 2 u `text` ring = today, `bar-off` = not done), each under its narrow weekday label (label type), 6 u apart, the row 10 u under the title; the line reads "N of M days".
- **Done:** the same tile; cover drained to grey (saturation 0) with a flatter fade, the line "Done at 7:40 · 12 min" (local time format: when the session was finished; minutes only for finish habits), the **done mark** in place of the button.
- **Cover:** the app's own media-session cover (or, for a habit read from the app's own home-screen widget, that widget drawn without its words, small marks under 24 dp and empty data bars: its pictures and colours; 23 Dec), cropped to the largest rectangle of it that is opaque all through (18 Dec: a cut-out shape or a picture with a transparent block never lets the tile surface show through; it fills the tile edge to edge, done or not), fills the tile (centre crop, clipped to the tile's corners), under a left-to-right fade from `scrim` at 55 % to 8 % (done: 50 % → 20 %) and a soft text shadow (`scrim` 50 %, 1 u down, 8 blur); label, title, line and week labels in `onImage`. On a cover the button is **filled white with ink text in both looks** (`Kind.OnImage`, `onImage` fill) because an outline does not read over a picture (owner-approved 18 Dec: filled because it sits on an image, not because it commits; 23 Dec, owner: the Misura orange fought the pictures, so white in Misura too). No cover: the plain card surface, the label in `tile-label`, Play as the compact forward outline, exactly as the next-up tile.
- **Small (line):** a Home line like a shortcut: the app's mark (14 u column), the title, a quiet 14 u `text-2` ring at the end (never the orange "ready for your go" ring); done = title in `text-2` and the done mark.
- **Done mark (18 Dec, owner-approved mockup; never the stock ✓ glyph):** one `DoneMark` component, drawn per look. Misura: the **cut tick**, a drawn polygon (flat-cut ends, heavier short arm; points (−18,2), (−10,−6), (−3,2), (14,−18), (22,−10), (−3,16) in a 40-unit box) in `orange`, on the line (sized to the line's text, 1.3 × its size) and on the tile (1.4 × the title size). Nothing: on the line the word **DONE** in the label's dot capitals (NDot55Caps) at the line's text size in `text` (white, not red); on the tile the **dot tick**, seven dots on a 7 × 7 grid at (0,3), (1,4), (2,5), (3,4), (4,3), (5,2), (6,1), radius 0.42 of the grid step, white (`onImage` on a cover). TalkBack reads "Done" for every variant.
- **Gestures:** swipe (Hide) hides it until its next window; long-press opens the shortcut menu pattern with Rename (the same one-line field in place), Change size (Small, Medium, Large, the current one ticked), Mark done (when not done), Remove. TalkBack gets the same four as actions. The tile is not tappable as a whole (only Play); the line opens on tap.

| | Misura | Nothing |
|---|---|---|
| Surface, corner | `surface`, card radius | #1c1c1c, at least 20 u |
| Label | Hanken 11.5; `tile-label` (no cover) or `onImage` | NDot55Caps, capitals; red (no cover) or `onImage` |
| Title | Jost 17/700 | Geist 600 17 |
| Line | Hanken 12/400 | Geist 400 12 |
| Play, no cover | compact forward: orange outline | compact forward: white outline pill |
| Play / Open, on a cover | compact on-image: `onImage` fill, ink text (23 Dec, was orange) | compact on-image: white pill, black text |
| Week labels | Hanken 11.5 | NDot55Caps, capitals |
| Done mark, line | cut tick, `orange` | DONE, NDot55Caps, `text` |
| Done mark, tile | cut tick, `orange` | dot tick, white |

### Pick card (18 Dec 2026, make_widget)

The card make_widget shows (approved mockup frame 3). No card surface: on the screen itself, at the bottom slot like any card. "Pick a size" in the card title type; then the three sizes as the **real** Home composables (`HabitLine` on a surface strip for small, `HabitTile` for medium and large) at 88 % scale, side by side in a horizontal pager (28 u side padding, so the neighbours peek in), opening on the size the model suggested; the pager keeps one height (the Large tile's, laid out unseen) and centres each preview in it, so the heading, dots and buttons never move while swiping; nothing in a preview taps (TalkBack reads "<title>, <size> widget"). Under them three 7 u dots (`text` = current, `bar-off` = others) and the size's name: **Medium** · cover, title and Play or Open (Play only when the tap starts a reviewed app action, else Open; Small · a line, like a shortcut; Large · plus this week), name in `text` semibold, the rest `text-2`. Then **Add to Home** (commit, with arrow; keeps exactly this description at the size in front) and **Change** (secondary; focuses the field; the next words typed go to the model as a change to this card, the card is replaced and the previews redraw). The buttons always stay whole: when the keyboard leaves less room, the part above them (heading, previews, dots) gives way and scrolls. The previews use the app's kept cover when there is one, else the plain tile. Both looks through the tiles' own tokens: Misura orange Add / outline Change; Nothing white pill Add / grey pill Change, red capital label on the plain tile.

### Home widget spot: one tile, every use (27 Dec 2026)

The map of Home's widgets; the sections above (next-up tile, habit widget, pick card) hold each one's details. Any new widget use fills this same tile and gets a row in the table below, never a new look. A part not listed here is a design-system addition first (proposed here, mockup, owner OK), then code.

**One spot.** Home has one tile slot under the clock and date. Exactly one thing sits in it; every other habit is a line under it. Who gets the slot, in this order (code: `slotHolder` in `core/widget/HomeSurface.kt`): (1) a **live** app, something running now (proposed 27 Dec, not built), (2) the **next-up** trip, call or place, (3) the most urgent unfinished **habit** (an event-started one, like the gym check-in, ranks as already due), (4) a done habit's tile. When Home is short of space the slot yields first.

**One tile anatomy.** Top row, by what the tile is about: when an **app** is the subject (habit, live), the app's mark (16 u) on the left and the app's name as the label; when an **event** is the subject (next-up), the event's label on the left ("Train · in 25 min") and the mark of the app that opens it on the right. Title: one line. Optional middle row, at most one: the trip facts line or this week's dots (large habit only). Bottom row: one line on the left (ellipsizes) and **one** button on the right. **Progress** is always next-up's 14-segment strip in the bottom row, the line moving up above it (next-up on the way, a live delivery); never a second kind of bar. Paddings, type and per-look tokens as in the next-up and habit tables above; a cover (the app's own picture) may fill the tile, with the on-image button.

**One button, one verb.** The tile itself is never tappable; only its button. The word says what the tap does: **▶ Play** only when the tap starts a reviewed app action; otherwise **Open** (or next-up's own verbs: Open trip, Join, Navigate, Open event). Never a verb that promises more than the tap does.

**Words come from one owner per line, never mixed.** Code's rule (habit lines, next-up detail), the calendar (next-up title), or the app's own words, shown word for word (trip facts, a live notification's title and line). Misura never rewrites an app's words and never fills a gap with guessed text: no words = the fallback the row names.

| Use | Who fills it | Title | Middle row | Line | Button | Leaves when |
|---|---|---|---|---|---|---|
| Next-up (8 Dec) | owner's calendar + the trip app's notifications | event, by fixed rules | trip facts, or the on-the-way strip | detail ("in 25 min", delay) | Open trip / Join / Navigate / Open event | event over, or swiped (that event) |
| Habit, media (18 Dec) | the app's media session | habit title | week (large) | "12 of 20 min" | ▶ Play or Open | swiped until its next window; done → done tile |
| Habit, tap (18 Dec) | the owner | habit title | week (large) | "Today" | Open | as above |
| Habit, app widget (23 Dec) | the app's own home-screen widget, hosted out of sight | habit title | week (large) | the widget's line ("1 of 3 sessions") | Open | the widget says done |
| Habit after an event (23 Dec) | an app screen seen (gym check-in) | habit title | | as its done rule | Open | done, or 3 h after the event |
| **Live (proposed 27 Dec)** | an app's own live notification (rental, ride, delivery) | the notification's title, else "Running" | | its text, else "Since 14:47 · 12 min" (Misura's count); with progress, above the strip | Open (the notification's own tap) | the app removes the notification, or swiped (that one) |

Code (27 Dec): one component, `screen/Tile.kt`. `TileFace` (top App | Event, title, middle Facts | Week, line, progress, end Button | Done, cover) drawn by `Tile` (Medium, Large) and `TileLine` (Small); `tileHeight` beside it is the only place Home's allocator gets a tile's height from. Each use only maps onto the face (`NextUp.toTile`, `HabitFace.toTile`; live next). `Tile` never knows which use made the face: a new use maps onto existing parts, or this section changes first. The label row always keeps the mark's height (16 u), with or without a mark.

### Two looks: how UI changes are made (rule, 8 Dec)

Every UI change covers both looks. New UI is built once through the tokens (`M`, `T`, `ST` in `cards/CardViews.kt`; the look in `cards/Look.kt`), never with a literal colour or font. A look-specific difference is either a token or an in-component branch on `Looks.nothing`, and every branch is listed in this section (current branches: Nothing's capitals and dot font on small labels, including the tile label, the habit tile's label and week letters, and settings group names; the habit's done mark (cut tick vs DONE / dot tick, in `DoneMark`); NType82 Regular for settings page titles (a short fixed word, as Nothing OS's own Settings; still never names or card titles); the Nothing split of task lines at the first " · "; the Nothing texture drawn as dots; Nothing's pill buttons and rounder cards). Every mockup shows both looks, and every component test renders both.
