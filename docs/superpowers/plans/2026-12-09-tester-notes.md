# Tester notes (9 Dec 2026): card wording, prompt caching, taps that change nothing

Source: notes from an outside tester (fork `sgerstl/misura-phone`, `findings/README.md`, branch `approval-names-row`), tested 25–27 Nov on a Pixel 7 / GrapheneOS. Credit as co-author where his code or idea lands.

## What is already on main (checked 9 Dec, d5cd53d)

- A delete card names the item on its row: `Clock: tap “Delete”? · 7:30 AM Alarm` (UseApp.kt ~812, `item`). His branch predates this (forked at b86868f, 221 commits behind), so his `besideWords` change is not taken.
- A first delete per request goes without a card (1 Dec), so his keypad-backspace card would not appear today.
- The same tap on a same-looking screen is told to the model; the third is refused (UseApp.kt ~872). A scroll that moved nothing turns that direction off.

## Tasks

### 1. Card word: "DELETE / Delete" reads once
- `cardWords(label)` in `hands/UseApp.kt`: when the label is `text / hidden label` and the parts differ only in case, use the part that is not all capitals. Everything else unchanged.
- Test (JVM, `CardWordsTest`): `cardWords("DELETE / Delete") == "Delete"`, `cardWords("Send / Send message") == "Send / Send message"`, `cardWords("Submit") == "Submit"`. Seen red first.
- Route: the card line is built from `cardWords` in `gated`; the `testapp` fixture has a "Delete" button. If a JVM route test through `UseApp.run` exists for gated cards, add a case there; else the unit test plus M0 is the check (accepted).

### 2. Prompt caching in `AnthropicBrain`
- Today no `cache_control` is sent; usage already reads `cache_read_input_tokens`.
- Send `system` as one text block with `cache_control: {type: "ephemeral"}` (caches tools + system: render order is tools → system → messages). This is the part that repeats in the app loop, whose every step is a fresh single user turn (UseApp.kt ~716), so a top-level automatic breakpoint there would only pay the write premium on the unique screen text.
- Add top-level automatic `cache_control: {type: "ephemeral"}` only when `turns.size > 1` (the main conversation, which grows turn by turn).
- 2 breakpoints max, under the limit of 4. System prompt must stay byte-identical across calls: check the agent's system prompt has no clock/date interpolated; if it does, note it (fix is a separate change).
- Test (`AnthropicBrainTest`, through `TinyHttp`): request body has `system[0].cache_control.type == "ephemeral"`; a one-turn call has no top-level `cache_control`; a multi-turn call has it. Seen red first.
- Check on the real API once (owner's Anthropic key, one short two-turn run, cost cents): second call shows `cache_read_input_tokens > 0`. Needs the owner's go if it spends money.

### 3. Taps that change nothing (hint, never a stop)
- Case: different keypad keys tapped ~25 times while the display stayed `00h 00m 00s`. Not caught today: each tap has a different key, so it is never "the same tap".
- Mirror `scrolledFrom`: before a tap, remember the screen fingerprint; on the next round, if the screen is identical, append to that step's `did` line: `: the screen did not change`. After 3 such taps in a row, append once: `three taps in a row changed nothing; try another route, or call done or fail`. No refusal, no stop (owner decision 23 Nov: "a hint, never a stop").
- `work()` sits at the JVM method-size limit: the new logic lives in a local function (own JVM method), like `scrollOnce`.
- Live screens (clock seconds, a map) never look identical, so they are never flagged: accepted limit (same as the repeat check).
- Test: route test through real `UseApp.run` against the `testapp` fixture if a JVM path exists for it; otherwise the connected `HiddenChatTest` on the emulator (never on the owner's phone). Seen red first.

## Out of scope
- The Claude Code bridge (needs Termux + Ubuntu on the phone, not faster, plan-terms gray area). Recorded in SYSTEM.md as considered.
- "Show details" on cards; voice on de-Googled phones (ask him for issues).

## Done means
- `python3 scripts/check-oss.py`, `./gradlew :core:test :app:testDebugUnitTest` green; emulator connected tests for task 3.
- Codex (Sol) review of the diff; findings triaged.
- SYSTEM.md decisions log + affected sections in the same commit.
- Full M0 on the phone vs the last run; one hand task with a delete card if M0 lacks one.
