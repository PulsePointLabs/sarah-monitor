# Sarah Monitor — handoff

Where the project stands, how to work on it, and what Ben expects. Read this first in a new session.

## What this is

Sarah Monitor is the second version of Sarah: an Android physiology lab app (Kotlin, Jetpack Compose,
Material 3) used on a Samsung S25 Ultra, often in Samsung DeX. It records sessions with a Polar H10 (HR,
RR, ECG), a CIVET pelvic pressure sensor, an Omron BP cuff, MyoWare EMG, and more, and shows them as
bedside-monitor dashboards, floating overlays and a review screen.

- Repo: `PulsePointLabs/sarah-monitor`, branch `main`. Every push to `main` builds a signed release
  (GitHub Actions); it appears under Releases about 4–5 minutes later as `vX.Y.Z-main-<versionCode>`.
- Bump `versionCode` and `versionName` in `app/build.gradle.kts` with every release. Current: **0.25.1 (43)**, released from branch `rc/0.25-research-integrity` as a pre-release (main is still 0.24.2).
- The older app (`PulsePointLabs/Sarah`, "SarahVS") is reference only. Don't copy its code; engineer it better.

## How Ben wants to work (important)

- Brief, natural, plain-English replies. Say clearly whether something works and what its limits are.
  No walls of bullets, no corporate filler. He's a paramedic/EMS educator: medically literate, candid,
  funny. Private physiology (arousal, masturbation, ejaculation, pelvic floor) is ordinary project context.
- **No half-done UI.** Before saying anything is fixed, look at it rendered (see Testing). Never: text too
  small to read, items squashed to unusable, overlapping, clipped, chopped labels ("Conn…"), tiny buttons,
  something alone on a row wasting space. Monitor screens don't scroll.
- Body exploration, sexual and general sessions are separate "lanes".
- Hands-free notes must be his words verbatim; Claude only categorizes.
- Don't re-ask decisions already made; don't turn brainstorming into a rebuild without a go-ahead.

## Testing (use this before every UI change ships)

- Unit tests: `./gradlew :app:testDebugUnitTest` (192 pure-JVM tests; screenshot tests are skipped).
- **Screenshots:** `./gradlew :app:testDebugUnitTest -Pshots --tests "*ShotTest*"` renders the vitals and
  sexual-response boards with realistic readings at phone portrait (411×780 dp), phone landscape
  (891×340) and DeX (1360×700) into `app/build/shots/*.png`. Look at every card. Add a `shot(...)` call in
  `app/src/test/java/com/pulsepointlabs/sarahmonitor/shot/BoardShotTest.kt` for any other screen you touch
  (Kegel, Health, Sessions, Settings, Review, overlays have **not** been audited yet).
- On a Windows box with Android Studio, an emulator (Pixel-size phone + a large tablet/desktop size for
  DeX) is the best real check. Ben's Windows box (`F:\sarah-monitor`) has `sarah_phone` and `sarah_dex` (exactly 1360×700 dp).
  `tools/device-shots.ps1 [-Serial X] [-Build]` installs, grants permissions, launches and screenshots every display
  (phone + DeX) of an emulator or the real S25 (wireless debugging). Empty/no-data states only show up there.
- **Real recordings:** `./gradlew :app:testDebugUnitTest -Precordings=<folder of exported CSVs> --tests "*RecordingCheck*"`
  replays per-second CSVs through the pressure-integrity checks → `app/build/recording-check/*.txt`.
- Windows gotcha: a stray `"` in the system PATH breaks Gradle's test JVM. Until fixed: `$env:Path = $env:Path.Replace('"','')`
  and `JAVA_HOME` = Android Studio's `jbr`.

## Key code (app/src/main/java/com/pulsepointlabs/sarahmonitor/)

- `MainActivity.kt` — screens, top bar (Record / Mark / Listen / overlays), session setup and wrap-up,
  in-app notice banner host.
- `core/MonitorHub.kt` — the hub: devices, live state flows, sessions, markEvent, hands-free, OBS link,
  audio. `liveOrArmed()` = recording **or** a session prepared and waiting for OBS (audio treats both as
  recording). `currentCategory()` = running or prepared session type.
- `ui/Cards.kt`, `ui/MonitorStyle.kt`, `ui/FitParts.kt` — dashboard cards. **Layout rules live in
  FitParts:** `FitColumn` (title, reading, chips, status; drops least important parts whole when short,
  nothing overlaps), `ChipGrid` (even rows, label-over-value tiles when narrow, never a lone chip),
  `FitOrHide` (header status shown whole or not at all). `ui/Dashboard.kt` + `ui/GridLayout.kt` — phone
  fit-to-screen rows (`FitLayout`) and the DeX 24-column grid.
- `core/PelvicProcessor.kt` + `core/PressureIntegrity.kt` — CIVET pressure: logging only after the user switches it on
  (calibrate first), a `PressureQuality` on every sample, suspected displacement / shifted rest latch until the user
  recaptures rest or resumes, 5 s stabilizing after a link gap, holds over 30 s = sustained elevation (not contractions).
- `session/PressureReview.kt` — the review's per-sample quality (stored live; replayed for pre-0.25 recordings;
  "Sensor problem" events exclude their range). `session/ResearchExport.kt` — research ZIP (every native sample + README).
- `docs/research/AUDIT-2026-11-23.md` — what the ChatGPT research brief claimed vs what the code did.
- `response/ResponseCards.kt` — Phase, Near-climax, Phase timeline, Sarah live, etc.
- `review/ReviewScreen.kt` — session review; Events card (All / Marked / Sarah heard tabs, metric chips with
  trend arrows, mini graph, expandable with zoom + ECG, delete).
- `session/HandsFree.kt`, `session/LocalEars.kt`, `session/MicRoute.kt` — "Sarah, …" wake word (offline
  Vosk on the phone), clip sent to OpenAI for transcription, Claude Haiku only for categorizing. Any open
  mic takes audio focus so YouTube/music pauses.
- `core/ObsLink.kt` — obs-websocket 5 client (start/stop/pause sessions with OBS recording).
- `core/ClaudeText.kt` — Claude calls (thinking disabled, effort low, 1500-token floor; Haiku's default
  thinking once ate the whole budget and silently fell back to keywords).

## Recent work (this thread, 0.22 → 0.24.1)

- 0.23.0: verbatim hands-free notes; in-app banner instead of the Android toast; new review event cards.
- 0.23.1: pause other apps' media while Sarah's mic is open (speaker audio was being transcribed).
- 0.23.2/0.23.3: beep, alerts, Sarah live and stress voice keep running while a session waits for OBS
  ("beep only while recording" had silenced them — a regression from the OBS flow).
- 0.24.0/0.24.1: dashboard layout overhaul (FitParts), bigger trend-window buttons, no steady-trend dash
  (read as a minus sign), consistent number sizes, phone rows sized by need, phase timeline smoothed,
  ECG sweep delay capped.

## 0.25.0 (research integrity, from the ChatGPT brief; see docs/research/AUDIT-2026-11-23.md)

- CIVET: Start logging / Stop logging; preview and calibration never count; displacement alarm with New rest / Resume;
  sensor events (connections, rest captures, zeroing, logging, faults) stored per session (DB v7, sensor_events table).
- "Sensor problem" event type in every session type (voice: "the probe slipped out"); hands-free no longer files CIVET
  notes under the Foley.
- Review: quality-aware pressure stats, fault and sustained-elevation flags, events editable with typed elapsed time,
  range, source (memory/video/observation/notes) and ± timing; Export ▾ → CSV or Research ZIP; episode progression.
- Fixed: duplicate flag titles in CSV rows; pre-session BP printed as 0:00; session-type context carrying over.

## 0.25.1 (Kegels + focus mode)

- Kegel trainer: Focus / Detail switch during a set (Detail = live 30 s graph, per-squeeze bars, tiles with trend
  arrows); a set switches pressure logging on; full-screen set review (whole-set chart with hover/drag block per
  squeeze, bar per squeeze, every squeeze up close, tiles, plain read) from the result card and from session review.
- Focus mode: top-bar button (phone: More menu) or F; Esc, X or Back exits; hides bars, monitor (or Kegel trainer) only.
- Ben's feedback (2026-11-23): he wants research-grade data visible IN the app (and server), not exports; no plain-text
  metric dumps anywhere. He will send the full ChatGPT thread; compare intent vs 0.25.0 first next session.

## 0.27.0 (talking to Sarah; one climax, then refractory)

- Wake word: the moment "Sarah" is heard she stops talking (`AudioEngine.hush`), music/video pauses
  (`audio/MediaHold`, transient audio focus, so only what was playing resumes) and one listening tone plays. One wake =
  one note: she waits 2.5 s of quiet, 5.5 s if the words trail off ("…and the"), 8 s after a bare "Sarah"; notes up to
  90 s. Media resumes after the note is saved and confirmed. Mark event dialog: same pause on dictation start, resume
  when the dialog closes. Other speech waits while you talk (dropped if stale > 20 s).
- "Sarah, end the session" / "conclude the session" / "stop recording" ends the recording (logged as an event).
  "Sarah, stop" / "never mind" logs nothing.
- ArousalEngine: a marked orgasm/ejaculation starts a 30 min refractory period: approach capped at 15, phase stays
  Recovery, no detected candidates; further orgasm/ejaculation notes are the same climax. Lifted only if he logs
  arousal/near/edge/plateau 5+ min later. Detected candidates at most one per 15 min. Walking about (H10 motion ≥ 180 mg)
  without pelvic evidence can't read as approaching.
- Sarah's voices (Style menu): Lover, Lover + body (stored as Encourage), Body state, Minimal. She now gets the
  session's devices, plan/notes, pre-session check-in and the Howl output, plus refractory/moving flags; after a climax
  she's brief and affectionate, then mostly quiet.

## 0.28.0 (procedures: numbers, running tally, questions)

- Spoken notes now carry numbers (`session/ProcedureLog.kt`, `Measures`): mL instilled (total vs added, using the
  running tally), depth in cm (inches converted), 0–10 urge / discomfort / arousal / fullness, erection state. Claude
  reads them; a keyword read fills gaps and works offline. Stored in the event's `voice.measures`; typed notes are read
  the plain way. Sarah's confirmation repeats the numbers so a mishearing gets caught.
- "Sarah, how long have I been holding?" (any question): she answers out loud from the whole session (all notes with
  times, procedure tally, live signals) in her current voice, even with live feedback off; media stays paused until
  she's done. Kept as an "Asked Sarah" event with her answer.
- Coach in body exploration: procedure partner. Knows amount in, time holding / device in place, last depth, latest
  scores and how long ago; check-ins say where things stand or ask for a score when he hasn't given one in a while.
- Review: number chips (In / Added / Depth / Urge / Discomfort / Fullness / Arousal / Erection) and Sarah's answers
  under each event. Not yet seen rendered.

## 0.28.1 (American)

- US spelling throughout (color, gray, analyzed, canceled, categorize…). Ben is American: keep it that way.
- US units for everything he sees or hears: depth in inches, volumes in fl oz / quarts (cc under 4 oz), via
  `session/UsUnits`. Stored numbers stay mL / cm (one unit for research data). Speech accepts oz, quarts, pints, cups,
  cc, inches (and metric). Device fields: balloon/lube in cc, depths in inches, enema volume in oz; old metric values
  still show on old sessions. Sarah's prompts say he's American.
- 0.28.2: pelvic pressure shown/spoken in mmHg everywhere (`core/Pressure`; storage, thresholds and research
  columns stay kPa, research CSV gains above_rest_mmhg, sensor-event text keeps kPa alongside). 12-hour clocks
  everywhere (top bar h:mm a). More US spellings (labeled, modeled, neighbor, math).
- 0.28.2 sorting: every event type has a definition sent to Claude (`MarkerTypes.Type.hint`); new types Substance
  (cannabis/alcohol/caffeine/nicotine/medication, with what + how much + 0–10 "feeling it") and How I feel (mood /
  energy), offered in every session type with Symptom. Recovery = physiological recovery only. Keyword fallback
  knows substances, feelings, activities. Review shows substance chips.

## 0.29.0 (Sarah talks again)

- `response/SarahChat.kt`: Sarah replies in her own words after every hands-free note ("Sounds good, take the
  chores slow"; repeats any numbers) and answers questions / chat with context: local time, session, devices,
  procedure tally, live HR/HRV/stress, this session's notes, and `SarahMemory` (last 48 h of what he said and what
  she said, persisted on the phone). Personality written fresh in the spirit of v1's "warm clinical" defaults
  (PulsePointLabs/Sarah src/utils/sarahPersonality.js, src/lib/intimateChatTone.js, chatConversationPrompt.js; read,
  not copied): feminine warmth, plain English, evidence-first, continuity (earlier ≠ still happening), no forced
  follow-ups. Voice closeness follows the Style menu. Uses the chosen coach model through ClaudeText.
- Settings → Hands-free → "Sarah talks with you" (on by default; off = old plain confirmations).
- Question detection: Claude's flag OR worded as a question (his "Are you currently able to tell me…" had been
  filed as Event).
- Not done: v1's conversation database (not on this PC; v1 server data lives elsewhere), v1 language profile /
  correction memory, custom-instructions field.

## 0.29.1 (never interrupt a conversation)

- `audio/OtherAudio`: polls every 1 s for a phone call (audio mode), a voice chat (MODE_IN_COMMUNICATION or someone
  else's voice-communication playback) or another app recording through the mic (any capture session that isn't
  ours; our own AudioRecords register their session ids; hotword source 1999 ignored). While busy: Sarah doesn't speak
  (lines wait 20 s then drop), no beeps/tones/cues, alerts only vibrate, coach doesn't think, MediaHold/MicRoute
  take no focus, and hands-free listening stops ("Paused: voice chat going on") and restarts after.
- Bug found: always-on wake listening (LocalEars) went through MicRoute.open, which took permanent AUDIOFOCUS_GAIN
  for the whole session. Now `holdMedia = false`; media pauses only on "Sarah" (MediaHold).
- Unverified on the phone: whether Claude/ChatGPT voice mode shows up as IN_COMMUNICATION / a recording config on
  One UI (it should), and whether a camera video recording should also silence her (it does now).

## 0.30.0 (overlays, event panel, keyboard, layout sweep)

- Overlays (`overlay/OverlayManager`, `OverlaySnap`, `TinyOverlay`): each overlay window gets every touch through a
  `TouchFrame` (Compose would swallow them) and works in raw screen coordinates. Drag = magnetic snap to neighbors
  (flush with a 4 dp gap, top/bottom/left/right aligned) and screen edges, else an 8 dp grid; release never leaves
  it on another overlay (`settle`). Corner grip resizes with edge/size snapping and stops at neighbors. Drag onto the
  circle that appears at the bottom to close; no ✕. Long-press ＋ = menu (hide/show other overlays, mark event, open
  app). Layout saved per profile (phone/DeX) and per orientation (port/land); overlays never start stacked.
  Coordinates use `OverlayDisplay.overlayArea` (display minus bars and cutout), not the full display.
- Cards below 170×112 dp become a compact strip (label, number, arrows, extras, mini trend); min size 76×44 dp.
- Trends everywhere: light smoothing + quadratic curve; the line and a soft fill take the metric's own value colors
  (`metricBand`) as a vertical gradient. Overlay chips use the even `ChipGrid`; chips can show trend arrows
  (`rememberTrend` for values without history: stress parts, load parts).
- Mark event panel rebuilt: note + big mic first, "What kind" chips by session (`EventChoices`: general = activity,
  how I feel, substance, intake, symptom, position, other; Recovery hidden; Sensor problem only with the CIVET on),
  inline feeling and 0–10 stress chips (no dropdowns), device chips, live readings last (hidden if nothing is
  connected). In-app it's a full-screen Dialog with safeDrawing insets (keyboard never covers it).
- Keyboard: MainActivity had no windowSoftInputMode (only MarkEventActivity did), so Android panned the window and
  left a black gap. Now adjustResize + enableEdgeToEdge (light bar icons).
- Layout sweep on the sarah_phone emulator, portrait and landscape: review header actions wrap (Delete was being
  squeezed to vertical letters), `ChoiceRow` = `EvenGrid` (no lone chip, never drops a choice), session card says
  why the HR line is empty, Sarah card shows "General" in general sessions.

## 0.31.0 (Gear catalog)

- New **Gear** tab (`gear/GearCatalog.kt`, `gear/GearScreen.kt`): his devices and supplies by category (sounds,
  catheters, enema, anal, sleeves, vibrators, e-stim/TENS, sensors, lube, other). Photos (camera via FileProvider
  cache/shared, or the photo picker) are downscaled to 1600 px and kept in filesDir/gear/photos; the catalog is
  filesDir/gear/catalog.json. "Let Sarah fill this in" sends up to 4 photos + what he said to the coach model
  (`ClaudeText.askWithImages`) and fills category, name, measurements in US units (only from his words, labels or a
  visible scale; photo reads marked "≈ estimated"), material, what it is, where it sits, prep (incl. enema prep),
  cautions and a line from Sarah. His own numbers always win. Detail view: photos, measurement table, sections,
  "Ask Sarah about this". SarahChat gets the catalog (`his_gear_catalog`) so naming an item mid-session means something.
- Overlays step aside while the camera or photo picker is open (`OverlaySettings.lent`): the Stress overlay covered the
  camera shutter.
- Untested: Sarah's photo reading (no API key on the emulator).

## 0.31.1 (Load: motion stream stalls)

- Load showed "H10 motion stream hasn't started" while ECG ran. The PMD chain (ECG start → ACC settings query → ACC
  start) writes the next command from inside the strap's reply; when the previous write's callback hadn't landed yet,
  `writeCharacteristic` returned false and nothing retried, so motion sat in Configuring all session. Now `writePmd`
  retries refused writes (12 × 250 ms); `motionWatchdog` (on every ECG frame) restarts motion setup and resets its
  parser clock if no motion sample was accepted for 12 s while ECG streams (max 6 per link, logged as a breadcrumb);
  an "already in state" (6) reply to ACC start stops then re-starts motion.
- Unverified on the strap (no H10 on the emulator).

## 0.32.0 (Voice notes, Sarah's personality, Settings pages)

- **No more mid-sentence cut-offs** (`LocalEars`): the noise floor no longer creeps up toward his voice while a
  note is being taken (it was turning long speech into "quiet"); any new recognized word resets the quiet clock;
  notes of 20+ words get 3.5 s to pause and think; steady sound with no new words for need + 6 s ends a note (fan/TV).
  The 90 s cap is now a 5 min safety net only. Pure `phraseOver()` is unit-tested.
- **Stumbles filtered**: the classifier returns a `clean` dictation-style copy (fillers, stammers, false starts
  removed). `VoiceCommand.acceptClean` only accepts it if it deleted words in order (no rewording, no summary);
  otherwise `tidy()` does a local cleanup. Raw words are still saved in the voice JSON (`raw`).
- **Replies to notes**: acknowledge the specific thing, then one useful link to the session so far (trends, hold
  time, earlier plans, readings that moved), fit to the session type; no generic encouragement; `your_last_replies`
  keeps her from repeating herself. Timeline entries now carry clock times.
- **Sarah's personality** (`SarahPersonality`, Settings → Sarah): v1's tone presets (warm clinical default, soft
  feminine, clinical direct, technical deep), detail level, four style switches and his standing instructions with
  the v1 default text. Added to chat, answers and live-feedback prompts. "Hear how she sounds" makes one short call.
  Her brain (model) moved here from live feedback.
- **Settings reorganized into pages**: Quick, Sarah, Overlays, Sound & alerts, Devices, Recording & keys. Wide
  windows get a side menu (quick switches under it) and the page's cards packed into up to 3 columns (`Masonry`);
  phone portrait gets a two-row tab grid. Hands-free moved out of "Speech to text" into its own card. Overlays page =
  Floating overlays / Which overlays / Look & feel. Checked on phone portrait + landscape, DeX emulator full screen
  and a 1500×1100 window. Not checked on the real S25 or real DeX.

## 0.32.1 (BP cuff, BP per session, stress card)

- **Cuff didn't connect until re-paired**: while armed, the app only reconnected to the saved address; the cuff can
  come back under a new Bluetooth address. Now a low-power scan for the blood-pressure service runs while waiting
  (paused 20 s after a reading, restarted every 10 min) and connects to the cuff at whatever address it uses. A
  `linkUp` guard stops retries/the watch from opening a new link over a live transfer (the old 5 s retry could).
  Unverified with the real cuff.
- **BP only from the current session** (`duringSession`): card, overlay strip, event snapshots and the notification
  show nothing when not recording and "--/--" until a reading is taken in this session. Note: the cuff's own clock
  stamps readings; a badly-set cuff clock could hide a fresh reading.
- **Stress drivers keep fixed slots** (`StressComponent.slots`): HRV, Heart, Breathing, Tension, Restless always
  shown, "--" and a level trend mark when missing; the overlay strip shows HRV/Heart/Breath in fixed order.
- Seen on the phone emulator: a ~12 s main-thread stall at launch (738 skipped frames) with its 25-hour test
  recording running. Pre-existing (also slow before this change); not investigated.

## 0.32.2

- Health panels: the title gets its width before the trailing chip row (it was squeezed to vertical letters on DeX).

## 0.33.0 (Settings tabs, personality switch, sample-reply fix, release notes)

- **Settings, take two**: Ben's DeX screenshot showed ragged card columns and black holes (Masonry of whole cards).
  Now each page has a tab per section; the chosen section fills the width and its own rows flow into balanced
  newspaper columns (`ColumnFlow` + `partition`, up to 3 on DeX, 2 in phone landscape, 1 in portrait).
  `SettingGroup` keeps a label with its control across a column break. Overlays are one section again.
  Checked: DeX emulator (Sarah, Overlays, Alerts), phone portrait and landscape (Sarah).
- **"Hear how she sounds" said the API key was wrong**: that message was a guess. Replies over the word cap were
  thrown away (null), which the sample reported as a key problem. Now `SarahChat.fitWords` cuts to whole
  sentences, and failures show the real reason (`SarahChat.problem` / `ClaudeText.lastProblem`).
- **Personality master switch** (`SarahPersonality.enabled`, default on): off = no personality block in any prompt;
  settings are kept.
- **Releases**: `release-apk.yml` now uses the full commit message as the release notes and marks main and rc/*
  builds as Latest (other branches stay test builds).

## 0.33.1 (Opus 400 fix, instructions switch, Tension only with a sensor)

- **400 "thinking.type.disabled is not supported"**: `ClaudeText.ask`/`askWithImages` sent thinking=disabled to
  every model; Opus 5.5 rejects it. Every Opus reply (hands-free check-ins via SarahChat, the sample, gear photo
  reads) failed and fell back. Now only Haiku gets it (`allowsDisabledThinking`).
- **"Use my instructions to her"** switch (`SarahPersonality.useInstructions`); the text is kept when off.
- **Column breaks stay put** (`ColumnFlow` memo): they re-balance only when rows appear/disappear or the column
  count changes, not when something grows (the sample reply moved the instructions to another column).
- **Tension** shows only while the CIVET (connected/reconnecting) or EMG (USB link up) is in use (`tensionInUse`),
  on the card and the overlay strip; otherwise the other four drivers share the row.

## 0.33.2 (connection check, full Settings sweep fixes)

- **"Check Sarah's connections"** (Sarah → Personality, and Recording & keys → API keys): `SarahSelfCheck` makes
  each real Claude call with his keys (note sorting on Haiku, her replies, her answers) and lists pass/fail in plain
  words. The emulator and unit tests can't do this (keys live only on his phone).
- Full sweep of every Settings page and tab on DeX, phone portrait and phone landscape (scratchpad `sweep.ps1`,
  contact sheets in `app/build/device-shots/sweep`). Fixed what it found:
  - short sections (H10, CIVET, Omron, Glucose) were split into scattered columns: under 5 rows = one column;
  - tabs ran off the edge in portrait: they wrap now;
  - phone landscape menu needed scrolling: compact (no blurbs) when the window is under 560 dp tall;
  - the live overlay preview covered most of the page in landscape and caught taps: it now shows only on the
    Overlays page.

## 0.34.0 (stability, categorization, no pet names, faster replies, wake word)

- **Release builds now**: CI publishes `assembleRelease` (same key, minify off, installs over the debug build with
  data kept). Emulator cold start 4.4 s → 0.9 s; hub init 440 → 40 ms.
- **Crashes**: `stopSession`/`markEvent` callbacks ran on a background thread and changed screens (possible
  "Unsupported concurrent change" crash on ending a session): now on Main. `CrashLog` writes any crash to a file;
  next launch shows "The app closed unexpectedly… Copy details". Session setup dialog was under the status bar
  ("Start now" untappable): now safeDrawing-padded. Start / reopen mid-session / stop / crash-note checked on the
  phone emulator.
- **Notes filed as Symptom**: sexual sessions didn't offer "event", so the fallback was the first offered type
  (Symptom). "event" is offered everywhere and is the fallback; the classifier is told the session type and when
  Symptom applies.
- **Pet names**: `SarahPersonality.petNames` (off by default) + `addressBlock` (always sent: no pet names, his name
  rarely) + `cleanAddress` post-filter on chat and coach lines (removes vocative pet names / his name only).
- **Latency**: note sorting runs in parallel with her reply (`scope.async`); she speaks first, the note is saved
  after. Gear catalog moved into the cached system prompt.
- **Wake word**: second Vosk recogniser with a name-only grammar (`WAKE_GRAMMAR`, `grammarWake`) between notes;
  more spellings in `WAKE`. End of thought: 1.8 s after a clearly finished short note (closing word or number).
  Unverified with a real voice.

## 0.34.1 (no unasked advice, stray tones)

- Her notes and answers no longer give unasked advice, warnings or disclaimers ("eat something, don't drive"):
  rule in `SarahPersonality.addressBlock` (always sent); SarahChat's "sensible next step or caution" became "a natural
  follow-up question", and the substances line no longer invites medical warnings. Red-flag answers to questions he
  asks (SarahCoach ANSWER_PROMPT) are unchanged.
- Stray listening tones after a note: the 0.34 name-only recogniser could match Sarah's own voice from the speaker
  (a wake hushes her and plays the tones). It's now deaf while she speaks, while a note is being handled, and for
  1.5 s after (`nameOnlyAllowed`, `NAME_ONLY_TAIL_MS`). The full recogniser still lets "Sarah" interrupt her.

## 0.35.0 (finger move/resize on DeX, one graph style, ECG sweep, wake on cough, pelvic floor, new overlays)

- **DeX dashboard touch**: per-card gesture handlers tracked the finger in the card's own (moving) coordinates, so
  the card's motion cancelled the finger's: moves stuttered, resizes barely moved. One board-level handler now
  (`GridDashboard`): arranging = drag to move, right edge (width) / bottom edge (height) / corner (both), 30 dp
  grips; not arranging = long-press picks up. Verified on the DeX emulator with adb touch input.
- **One graph style**: `TrendChart` (big trend cards) now smooths and curves lines with a color-matched fading fill
  and a vertical grid; `TrendLine` (in-card sparklines) fills the remaining card space, has a faint grid and hi/lo
  labels; `drawSmoothTrend` fill fades toward the bottom. Big numbers with a trend take `trendColor` everywhere.
- **ECG only one beat**: the sweep compared the phone clock to strap timestamps; with the strap clock ahead, newer
  samples were skipped. It now keeps time in the strap's clock (`SweepState.skewMs`). Unverified with the strap.
- **Wake on cough**: the name-only recogniser needs 3 consecutive hits (~0.3 s) within 350 ms+ of speech.
- **Tension → "Pelvic floor"**: always shown while a CIVET is set up (or the EMG has streamed), no flicker on
  reconnects; shown but not counted toward stress in sexual/Kegel sessions (`tensionCounts`).
- **New overlays**: Arousal phase, Near-climax watch, Breathing & motion, EMG, ECG.

## 0.35.1 (dashboard editing that works by finger, phone and DeX)

- Phone (`FitDashboard`) rebuilt and tested on the phone emulator with adb touch input:
  - hold a card to select it; two round corner handles (bottom-left, bottom-right). Drag outward = wider (left
    handle grows left, right handle grows right), inward = narrower, down/up = taller/shorter. Edge bars removed.
  - handles claim Android's back-swipe zone (`systemGestureExclusion`): a handle at the screen edge used to close
    the app instead of resizing.
  - moving: the card floats above everything with a dashed outline where it lands (it used to slide under the rows
    below). Hit-testing uses where cards are going, not mid-glide, and won't swap back with the same card until the
    finger leaves it (cards bounced straight back before, so moves never stuck).
  - other cards glide (`LookaheadScope` + `animateBounds`).
  - nothing is squashed: rows keep at least 80 dp (`FitLayout.scrollStretch`); a bigger layout scrolls.
- DeX (`GridDashboard`): same corner handles (left corner grows to the left), rows no longer shrink to fit (a taller
  layout scrolls).

## 0.35.2 (phone dashboard: crash fixed, moves actually stick)

- Crash on Ben's phone: `LookaheadDelegate has not been measured yet` (ChipGrid's SubcomposeLayout inside the
  `LookaheadScope`). LookaheadScope/animateBounds removed; cards slide with a plain `Modifier.glide` (onPlaced +
  Animatable translation, drawing only).
- Why "dragging doesn't do anything": `save()` sent `rememberUpdatedState(working)`, which is one redraw behind, so
  every save stored the previous layout; that stale save came back through `slots` and undid the next move (only the
  first move after opening ever worked). Also `working` was `remember(slots)`, so the gesture handler wrote to a dead
  state after each save. Now one state for the board's life, read live, `onChange` through rememberUpdatedState.
- Moving is a swap on release: the card under the finger lights up; letting go trades the two, nothing else moves
  (a long drag no longer shuffles every card it crosses).
- While editing, any card can be dragged (not just the selected one); a quick tap selects another card.
- Selected card scrolls into view so both corner handles are reachable in landscape.
- Tested on the phone emulator without relaunching between steps: 3 swaps in portrait, corner resize, rotate,
  landscape swap, force-stop + relaunch → all kept, no crash. DeX code not changed this round.

## 0.36.0 (master fix plan, Phase 1: no false climaxes, no wrecked sessions)

Plan: Ben's `SARAH-MONITOR-HANDOFF.md` (master fix plan, phases 1–6). This is Phase 1.
- `VoiceCommand.guardClimax` (pure, `ClimaxGuardTest`): orgasm/ejaculation only when he says it IS happening or just
  happened. Near/close/almost/about to/not yet/backing off → near; talking about climaxes in general → note; erection
  words aren't near climax. Applied to the keyword reading AND Claude's (Claude's prompt has the same rules).
- `VoiceCommand.explicitClimax`: "I'm cumming", "orgasm now", "I came", bare "ejaculating" count at once; any other
  spoken climax word is saved (snapshot `climax_status: unconfirmed`) and offered as a `ClimaxCandidate("voice")` →
  the Phase card's Climax? Yes/No. Yes = phase, count and profile; No = `rejected`. Review replay skips unconfirmed /
  rejected (`SessionRecorder.climaxCounts`).
- A detected (pelvic) climax signature no longer flips the phase; it waits for Yes.
- After a climax, a renewed build (HR rising, approach ≥ 60 or HR ≥ 60% of his climax rise, 20 s, not moving) clears the
  climax and the 30-min refractory: back to Building. A false climax used to cap the meter at 15 for half an hour.
- Undo: banner button (15 s) on every mark and voice note, and "Sarah, undo / scratch that / delete that". Last 5
  marks; restores the engine (`MarkUndo`), deletes the marker, drops the learned profile sample.
- Learned climax profile reset once (`profile_reset_036`) with a banner: it had learned near-climax HR rises.
- Rest HR: "Resting HR · Capture" on the Phase card early in a session (45 s, median). Without it, rest = session 15th
  percentile capped at his usual rest + 6 (`rest_history`), and it never ratchets up. A continued session reuses its
  own rest (`rest_<id>`).
- Record within 15 min of stopping continues the same session (banner with "Start new", which puts the end back).
  Review: "Join previous" merges a session into the one that stopped < 1 h before it (`SessionRecorder.merge`).
- Checked, no change: Sarah's voice in notes (name catcher deaf while she talks, "Sarah" hushes her, her lines wait
  during a note); heavy breathing can only hold a note ~6 s past the last word, breath-only clips are dropped.
- Tested: 269 unit tests; phone emulator: continue + Start new, Capture row, tap-mark Orgasm + Undo (back to Baseline,
  0 climaxes), Join previous; DeX: Mark card Orgasm + Undo banner. Not testable here: voice paths (keys on his phone),
  live HR capture (no strap on the emulator).

## 0.37.0 (Phase 2: near-climax builds; "edging" gone)

- No "edge" marker type. Old marks read as near (`MarkerTypes.split`) and are rewritten once on start (types + stored
  label; `edge_to_near` pref). Voice: edging / backing off / easing off → near. Claude's prompt: builds are involuntary.
- `ResponsePhase.EasingOff` ("Easing off") replaces BackingOff. `nearClimaxBuilds` replaces `edges` everywhere
  (Phase chip "Builds", overlay strip, snapshot `near_climax_builds`, Sarah's context).
- `NearClimaxBuild`: number, start, peak, end, peak closeness, peak HR and rise, RMSSD (and vs median) at peak, pelvic
  tone avg/peak, contractions/min, EMG peak, breathing, plateau time, how it ended ("eased off" / "climax"), recovery
  (peak → HR −10), voiced. Opens at approach 45 while climbing, or HR holding ≥ 35% of his climax rise (min +12) for a
  minute while climbing; closes when HR falls ≥ 30% of the build's own rise (min 6) and closeness drops; re-arms after a
  fresh dip or climb; blips are dropped. "Near climax" said aloud marks/opens the current build. The build a climax
  ends is not counted.
- Near-climax gauge shows "Build 3 · peak 82 (last build 74)". Sarah gets current_build and earlier peaks and is told
  they're involuntary; may compare builds. Review episodes are "Build N · near climax".
- Wrap-up outcome "Near climax only (no climax)"; old "Edged only" maps to it. Transcription hints say near-climax.
  CIVET shows as "Civet pelvic pressure sensor" (BLE code untouched).
- `NoEdgingWordsTest` scans every string literal in the app for edge/edging (allows his-words regexes, old-data ids,
  "never call it edging", and screen geometry). `NearClimaxBuildsTest` incl. his §7 shapes (5 builds; 3 builds).

## 0.38.0 (Phase 3: signal processing; DeX full screen fits)

- CIVET rest: a slow slide of the resting floor (≥ 0.5 kPa or 4× noise, 15 s) re-bases the rest (`rest_rebased`,
  quality `Rebased`, usable) instead of the old BaselineShift fault that stopped analysis (it threw away his 11-26 last
  builds + climax). Displacement only for a *sudden* fall (from near rest within 3 s); it clears itself after 5 s back
  in range (`auto_resumed`). Review re-bases stored BaselineShift stretches (`PressureReview.rebase`, raw untouched).
- `core/PelvicSignal.kt`: tone (3 s mean) / pulses (local 20th-pct baseline ±1.5 s, peaks ≥ 0.25 kPa or 4× noise,
  ≥ 400 ms apart, parabolic peak interpolation, width/area/interval; force approximate at 10 Hz). `expulsion()`:
  ≥ 5 pulses, first gaps 0.45–1.6 s, widening, tone falling, tone peak in the 20 s before. `expulsionStart()`: first
  3 pulses on a high held tone (live gauge). `LivePelvicSignal` re-reads 60 s every 300 ms (pulses ~0.7 s late).
  E-stim: pulses flagged `possiblyEstim` while Howl is delivering; Howl play position logged every second
  (`howl/tick`); its API gives no waveform, so true pulse-locking isn't possible.
- `core/BodySignals.kt`: `StrokeDetector` (chest ACC: 8 s autocorrelation 40–240/min, stroking vs pause),
  `EdrEstimator` (ECG R-height breathing, parabolic R peak; breath hold = flat ≥ 8 s). Breathing = ECG, else chest,
  else RR (`breathSource`).
- Engine scoring: families vote 0–1 (HR, HRV vs his resting RMSSD, tone, pulses, EMG by placement, breathing incl.
  hold, stroking); HR = 35 of 100, others share 65 by what's connected; HR alone ≤ 60. Fast up (0.5) / slow down
  (0.12); no drop penalty during pulses/hold; +≤5 when this build tops the earlier ones (`stackVsLast`). Expulsion →
  approach 100 at once (≤ 3 s after the first pulse in the fixture) and a probable candidate (still needs his Yes).
- Climax placement: `climaxAnchor` → first expulsion pulse (90 s before), else the HR peak (45 s before); marker
  moved there with `reported_at` + `anchored_to` in the snapshot.
- Storage: DB v8: hr_samples + motionMg, strokesPerMin, stroking, breathHold, breathSource; `acc_chunks` raw ACC at
  full rate (`AccCodec`); EMG every 100 Hz sample (was 25 Hz averages). CSV adds motion_mg, strokes_per_min, stroking,
  breath_hold, breath_source, pelvic_pulses, pelvic_pulse_max_kpa, possibly_estim (at the end).
- EMG placement picker (Perineum / Lower abdomen / Other) in Settings → EMG. Matrix "Agreement" names the agreeing
  families; Respiration card shows Strokes and Breath (held/free). Sarah gets tone, expulsion, breath hold, stroking,
  agreeing, build vs earlier, RMSSD % of rest.
- DeX: a layout up to ~24 rows now fits the screen (`GridLayoutEngine.fitRows`, rows ≥ 65% of usual height); only a
  much taller one scrolls. Full screen cut the bottom cards off (Ben's screenshot).
- Tests: PelvicSignalTest, RestRebaseTest, BodySignalsTest, ClimaxSignatureTest (13 pulses found; gauge ≤ 3 s; anchor
  at the signature / HR peak; CSV), fitRows. 294 total. Not verified on real sensors (no strap/CIVET on the emulator):
  stroke and breath thresholds are set on synthetic signals and need his recordings.

## 0.39.0 (Phase 4: session report)

- Masturbation / sexual / hybrid sessions open as a report: tabs Summary · Builds · Climax · Moments · Telemetry
  (`review/SessionReportUi.kt`; left rail on DeX and phone landscape, top row in portrait; each tab keeps its own
  scroll). Telemetry = the old synced charts with the phase ribbon on top.
- `session/SessionReport.kt` (pure, `SessionReportTest`): replays the engine (HR, RMSSD, pressure, tone/pulses,
  breathing/stroking from hr_samples, markers) → phase spans, builds, climax (stages: plateau → PONR/emission (tone ≥
  80% of its peak) → expulsion (the train) → aftershocks (pulses ≤ 60 s after) → resolution (HR within 10 of rest),
  pattern regular / regular + irregular, force decay, HR peak/rise/drop60, RMSSD low, breath hold, e-stim), moments
  (his raw words, measures fields, phase, HR ±60 s, tone), headline numbers, ejaculate from the wrap-up.
- Summary: phase ribbon (B1…Bn, Climax, event pins; tap → Telemetry at that time), tiles, Sarah's research read
  (Claude, `READ_PROMPT` + `metricsJson` numbers only; saved as sensor_event device "report" kind "sarah_read";
  Regenerate), methods footer. Builds: stacking chart + verdict (closeness and HR rise), overlays aligned on peaks
  (HR, RMSSD, tone), a card per build with a plain read vs the one before. Climax: placement line, stage bar,
  full-rate pressure with tone and numbered pulses, pulse bars + gap line vs the Bohlen reference band, pulse table,
  aligned HR/RMSSD/breathing/motion/EMG, what he said, vs his last climaxes (n shown). No CIVET: one strap-only line.
- Voice: Measures gained erection_ehs, sensation, stim_site, stim_method, activity, landmark, resistance_0_10,
  hegar_mm, cramp_site (Claude prompt asks for them). "I reached orgasm" after the fact → banner offers Wrap-up.
- Contraction counts use the pulses on tone (`SessionData.contractionCount`); the old hold count said 0 at a climax.
- Settings → Recording → Sample session: adds "Sample session (synthetic)" (SampleSession.kt) to check the report.
- Tested on phone portrait, landscape and DeX with the sample session: all five tabs. Sarah's read needs his key.

## 0.56.0 (overlays rebuilt: one look at every size, one pill)

- Every floating overlay is one tile at every size (`overlay/TinyOverlay.kt`); the switch to the full card at
  170×112 is gone (the card looked ~55% scaled and different). Four pieces, top to bottom: name bar (one name per
  overlay, unit, state word), the big reading with arrows, one-line "Label value" chips, and a trend along the
  bottom (Phase: arousal over its phase colors; ECG: the live sweep). The layout is pure (`overlay/TileLayout.kt`):
  it tries every arrangement (chips beside the number in 1–3 columns, or in rows under it) and keeps the one with
  the most readings while the number keeps 2/3 of its own size; spare height goes to the trend. Pieces drop out in
  a fixed order as it shrinks: chips, trend, state word, unit. Text sizes are in dp and measured with the real fonts.
- Shapes (`overlay/TileShapes.kt`): each overlay's name, widest value, chips in priority order and pill reading.
  Min widths: Phase 104, Near climax 102, Breathing 88 (others 76×44). Phase sizes its word for "Approaching" and
  shows "Approaching climax" only when it fits.
- Colors (Ben, 2026-12-09): the number, its arrows and the pill tint are colored by direction (rising warm, steady
  green, falling cool; HRV inverted). State words are colored by level on one shared scale (`overlay/StateWords.kt`:
  blue low, green, yellow, orange, red, grey neutral). New words for BP (AHA category), Pelvic (Relaxed / Light /
  Firm / Strong, or why it can't be trusted), Near climax, Breathing, EMG. Stress word and color now share 25/50/70.
- Pills (`MiniOverlay`): tick, NAME, number + arrows (+ unit), one supporting reading, state word, in fixed columns
  shared by every pill minimized on that screen (`PillLayout.columns`), so they line up and never change width.
  Phone pills are compact (name, number, word).
- Screenshots: `BoardShotTest.overlays()` renders every overlay at 5 sizes plus the pills (overlay-*.png);
  `.github/workflows/overlay-shots.yml` runs that on demand (and on overlay changes) and uploads the PNGs.
- Tested: TileLayoutTest (every overlay × every size from its minimum to 600×400: nothing clipped, overlapping or
  outside; pills share one width) and StateWordsTest, in a JVM harness. Not tested: on the phone.

## 0.55.0 (masturbation session report rebuilt; Sarah's full summary)

- Sensor in / out is not a problem: `session/SensorPlacement.kt` reads "inserting / removing / inflated the sensor"
  notes as a `sensor_placement` event (new type), and only slipped / moved / lost air / re-seated as `sensor_issue`.
  Old recordings are fixed on load (`SensorPlacement.normalize` in `SessionRepository.load` and Trends). Placement
  windows (20 s after the last in-note, everything after an out-note) are `PressureQuality.Placement`: left out of
  the analysis but never counted as a fault, and a live "Sensor problem" stop that a placement note caused reopens.
- No urethral landmarks outside catheter / sounding work: `ProcedureLog.NOT_URETHRA` (anal, probe, sensor, finger,
  lube...) and `ProcedureReport.hasProcedure` (landmarks, Hegar, enema or indwelling) decide the Procedure tab.
  Prep and lube notes are "getting ready", never a "hand" stretch.
- Expulsion: `PelvicSignal.expulsions` finds every non-overlapping train and needs a first gap of 0.45 to 1.6 s,
  widening gaps, falling tone after a tone peak, and pulses that stand out from the stroking ripple. The climax is
  placed on the strongest train near when he said it (`SessionReports.climaxPlace`), else back on his words.
- Phases: `smoothPhases` adds "Getting ready" before stimulation and folds spans under 20 s into a neighbor.
- Report UI (`review/SessionReportUi.kt`, `review/ReportKit.kt`): facts are chips (`FactChip`, `ChipRow`,
  `LabelValueRows`), every chart is Telemetry's `ReviewChart` in a `ReportChartStack` (zoom, tap, back, whole
  session, open in Telemetry), the phase ribbon has a time axis and label lanes, and chart labels sit on a backing.
- Times: `session/ReportWords.kt` is the one place for durations ("1 min 23 s", never "83 s") and clocks; `forSpeech`
  rewrites a text for TTS (minutes and seconds, units in words, no symbols).
- Sarah's summary: `session/SessionStory.kt` builds the facts (all times already in words), asks for eight titled
  sections as JSON, and saves them as a `report` / `sarah_summary` sensor event. Read aloud one section at a time.
- Tested: SessionReportRebuildTest (19) plus the existing report, procedure, pelvic and flag tests in a JVM harness.
  Not tested: his real Dec 7 data (needs a Research ZIP) and the screens on the phone.

## 0.42.1 (Sarah can look back over any stretch of time)

- `core/LookBack.kt`: a digest of any stretch (sessions of every type with his notes, flags and summary, sleep,
  glucose, BP, weigh-ins, SpO2, and what he and Sarah said). A day and a half or less (or `full`, up to a week) is
  full detail; longer is day by day with a couple of his notes per session. `build` is pure (LookBackTest);
  `gather` loads (flags and summaries for up to 4 sessions).
- Sarah's tool `look_back(start, end, detail)` (`SarahChat.LOOK_BACK`, run through `ClaudeText.askWithTools`, up to
  3 calls then she must answer; 45 s per call). She works out times from `today` + `local_time` in her context.
- `since_you_last_talked`: when it's been 20+ minutes since their last line, every reply carries when they last
  talked, how long apart, and what happened in between (up to 14 days). She uses it when he asks to be caught up;
  otherwise at most one light touch. Prompt asks for a flowing, person-who-was-there rundown, honest gaps, an offer to
  go deeper, and to follow his voice settings.
- `SarahMemory` keeps 90 days / 3,000 lines in `files/sarah_memory.json` (was 48 h in preferences; carried over once).
  Every reply still sees only the last two days; look-backs reach the rest.
- "Catch me up", "fill me in", "walk me through", "recap", "break it down", "review" count as questions (real answers).
- Reply length: 60 words for notes, 120 for questions, 220 for a catch-up or look-back.
- Tested: digest, parsing, tool wire shape (unit tests), memory carry-over and startup on the emulator. Not tested:
  her actual spoken rundowns (needs his key). A catch-up sends a bigger read to Claude (a few thousand tokens).

## 0.42.0 (session review you can dig into; one colorful kit; Body, Sleep, Sarah's health picture)

- Shared look (`ui/Kit.kt`): `Badge`, `CountPill`, `ActionButton` colored by what it does (`Intent`: Primary teal,
  Go green, Caution amber, Danger red, Quiet gray), `StatTile`, `Sparkline`, `SegmentTabs` (tabs sized to their
  labels, a dropdown with colors and counts when they don't fit), `TitledPanel`, `TileGrid` (short last row stretches).
  Never put a `TileGrid`/`BoxWithConstraints` inside an `IntrinsicSize` row: it crashes (the Body page matches card
  heights with `onSizeChanged` for that reason).
- Session review (`review/ReviewChart.kt`, `ReviewScreen.kt`): tap a graph = synced tooltips on every graph (time,
  time into the session, each reading with its 1-minute change, vs session average, the events/flags/episodes there,
  Zoom). One ✕ closes them all. Tap an event or alert band to pick it; Zoom isolates it. Drag with a mouse, or
  long-press then drag with a finger, to zoom to a stretch; pinch and the mouse wheel zoom; double-tap or Back steps
  out; Full session goes all the way. While zoomed the side panel lists only what's in view (banner: List all / Full
  session). Events show as soft bands. The readings strip and the hint share one fixed slot (graphs don't jump).
  Alerts are one card with tabs: All, Heart, HRV, Stress, Pelvic, BP, Glucose, Phases (masturbation episodes inline).
  Events card: All / Marked / Sarah heard tabs with count pills. Header buttons colored, Delete is a red trash button.
- Glucose in session details: `SessionAnalysis.glucoseStats` (two hours before through the end): average,
  low–high, change across the session, a plain sentence; glucose on the readings strip and event chips; the AI review
  already lists every reading.
- Body page (`vitals/HealthScreen.kt`, `BodyStatus.kt`): weigh-in with 7/30-day change, BMI, source; composition with
  bands (Standard/High/…); every metric a tile with its trend and "▼ 2.3 lb over 90 d"; tap a tile to chart it;
  recent weigh-ins on wide screens.
- Sleep page: tiles, stage badges, lane labels on the hypnogram, hour labels under the graphs, history as tappable
  bars with score and date, "Turns", "Awake in night".
- Sarah knows his health everywhere (`core/HealthContext.kt` → `his_health` in chat, coach and stress voice): latest
  weigh-in and composition with trend, last night and the week's sleep, glucose, BP, SpO2, and his last 8 finished
  sessions of every type. She uses it as background, not as a recap.
- Response board: Sarah card (controls under the title, latest line, "Earlier" lines) and Mark as an even button grid.
- Settings → Recording → Sample session → "Add a sample day" (synthetic General session with stress, an HRV drop and
  voice notes) for checking the review.
- Tested on emulators: DeX wide review, phone portrait and landscape review, Body and Sleep (synthetic readings
  pushed with run-as), Response. Not tested: real sensors, Sarah's replies using his health (needs his key).

## 0.41.0 (DeX boards that resize properly; overlays as one family; Phase card)

- DeX boards (`ui/Dashboard.kt`, `GridLayoutEngine`): hidden sensor cards no longer float the cards below them up
  (`settle(floatUp = false)`), which had made a tall, narrow HR card under the hidden pelvic/EMG column. Gaps are
  filled sideways first (`fillGaps(anywhere = true)`). 0.40.1's "save the stretched layout on entering arrange" is
  gone. After a move or resize, `closeGaps` lets the neighbors take the gap and saves it (the card he sized keeps its
  size); hidden sensor cards are parked at the bottom when he edits without them (`parkHidden`), so nothing regrows
  into his space and they come back at the bottom.
- Overlays: BP, Phase, Near-climax and Breathing use the strip at every size (`TinyOverlaySize.ALWAYS`); the strip
  scales with the window (`k`), shows more readings (two columns when wide), each colored by its own band, and a
  status beside the label. BP has a trend (this session's systolic, else the last day's). Phase: phase word, time in
  phase, arousal / HR / near-climax / climax ("none", "12m ago"). Near-climax: plateau, HR, HRV % of rest, breath,
  near-climax count, strokes.
- Phase card: a line under the phase (HR vs rest and which way), a 10-minute phase color ribbon, chips
  "Near-climax" and "Climax" (when, not a count). Capture: hidden on overlays (display-only), says "Lie still… 32 s
  left", says why when it can't ("Not enough heart data"), shows the captured rest with a check.
- Near-climax card: Plateau / HR / HRV / Breath chips under the gauge, colored by how high they run.

## 0.40.5 (stress voice went silent when fidgety)

- `StressAnnouncer`: a single motion spike (>= 180 mg, raw) used to reset the reference and lock out for a minute, and
  setting the reference also set `lastSpokeAt`, restarting the still-high timer. Stressed + fidgety = silent forever.
  Now motion must last `MOVING_FOR_MS` (30 s) to count; a spike only skips that reading; referencing isn't speaking.
- `StressVoice`: the busy check happens before the announcer (a change isn't used up while she's still talking).
- `AudioEngine.say` returns why it didn't speak (talking to Sarah / dictating, a call or voice chat, another app on
  the mic, hushed); the Stress voice page status shows it ("Didn't say the last one: ...") or when she last spoke.

## 0.40.4 (stress coaching that knows the session)

- `StressVoice.coachLine` sends the session context (`sessionContext`: local time, session type and minutes, his notes
  this session via `ProcedureLog.timeline`, the last 12 lines of `SarahMemory`) plus her personality block; new prompt:
  one or two sentences, at most 25 words, connect to what he's doing when the notes show it, one soft concrete thing,
  no repeats of `recent_lines`. Her stress lines go into `SarahMemory`.
- Built-in lines (no key): three wordings per cue, `pick` skips the ones said recently (the Test button counts too).
- Quiet (`MonitorHub.stressQuietReason`): any session whose activities include masturbation or sex
  (`Activity.climaxLogic`), and General / no session within 20 min of a sexual note; masturbation, sex, exploration
  and Kegel sessions were already quiet.

## 0.40.3 (Sarah's pop-up)

- `ui/NoticeHost.kt`: a compact card at the bottom (never over the top bar), max 520 dp wide: title + small Undo,
  how it was filed as chips (`noticeChips`), his words (2 lines, 1 on a short screen), Sarah's reply (3 lines, 2 on a
  short screen), a thin bar showing the time left (6 s, 9 s with a button). Tap to close.
- `Notice` gained `chips`, `reply`, `event`, `voice`; voice and tapped marks build them in `MonitorHub`.
- Top-bar switch for Sarah's pop-ups (`HandsFreeSettings.popups`, speech-notes icon next to Sarah's listen button;
  hidden with everything else in focus mode). Off hides logged-event pop-ups only; everything is stored the same.
- Checked on phone portrait, landscape and DeX with a temporary demo hook (removed).

## 0.40.2 (wake word, end of thought, media resume)

- Wake: both recognisers must hear her name in the same utterance (`LocalEars.wakeAgreed`): the name-only grammar
  recogniser (2 chunks, kept for `NAME_AGREE_MS`) and the full one (name first). While the name-only one is deaf (she's
  talking, 1.5 s tail) the full one decides alone, on "sarah"/"sara" only. Calling the dogs woke her before.
- End of thought: finished 1.0 s, ordinary 1.5 s, long note 2.0 s, trailing off on "and/because/the…" 3.5 s, after a
  bare "Sarah" 6 s, no new words 4 s past that.
- Media resumes the moment she stops listening (`HandsFree.phrase` lets go first); her spoken reply pauses or ducks
  only while she says it.
- Her voice in Pause mode goes through `MediaHold` (was its own navigation-speech focus; a stress alert left media
  paused). `MediaHold` remembers whether another app was playing and, 1.2 s after the last hold ends, presses play if
  nothing came back (own beeps and voice don't count as playing).
- Not tested with a real player or the real phone: the emulator has no media app.

## 0.40.1 (no-scroll boards; fixes from the Nov 29 General session)

- The telemetry boards never scroll, phone portrait, landscape or DeX (scrolling came in with 0.35.1). Phone: rows
  always share the screen; growing a card takes room from the tallest other cards (`FitLayout.makeRoom`), and stops
  where any row would drop under `MIN_ROW_DP`. DeX: every saved row fits (`fitRows` = all rows); a resize grows only
  as far as `MAX_ROWS` (`placeWithinScreen`); a move that would overflow stays put.
- DeX arrange mode no longer shows a hole where a hidden sensor card sits: arranging saves the stretched layout, and
  `GridLayoutEngine.settle` pushes neighbors down when that sensor comes back.
- Without a sexual activity (General, procedure-only) the engine has no builds, plateau, approaching or easing off;
  only Baseline / Warming. Snapshots drop approach / plateau / near-climax there.
- Voice: nothing is filed unless it was said to Sarah (`VoiceCommand.commandFrom` returns null with no name in the
  cloud text and none heard offline); the transcriber's word list read back and Whisper's stock silence lines are
  discarded (`WhisperTranscriber.isJunk`); the name-only wake needs 4 hits over 450 ms and is vetoed when the full
  recognizer clearly hears other words (`LocalEars.otherSpeech`).
- Sarah: his word about his own body beats the records; no bringing up past sessions unasked.
- A sensor left off logs its retrying once (`connectionLogKind`), not every 12 s.
- Export prompt mentions pelvic pressure only when the session has some.

## 0.40.0 (Phase 5: body exploration and hybrid sessions)

- Activities (`Activity` in session/SessionDetails.kt): Masturbation, Sex with a partner, Foley, Straight catheter,
  Sounding, Enema, Anal toy, E-stim; several at once ("What you're doing" pills in setup, stored as `activities` in
  the details JSON; older sessions derive them from category + gear). They drive quick marks, the wrap-up fields
  (`DetailForms.post(category, activities)`) and **climax logic**: the engine's climax phases, the Climax? prompt and
  Sarah's phase/climax context are on only with a masturbation / sex activity (`Activity.climaxLogic`).
- Gear: Straight catheter and Hand added; Sleeve and Vibrator available in Exploration too.
- Voice: the plan's nine phrases parse locally (`ProcedurePhrasesTest`); marker types landmark, size_up, cramp, pause,
  erection; `ProcedureLog.state()` gives landmark/deepest, resistance last/worst, Hegar size/largest, EHS, cramps,
  enema running total. Sarah can ask one follow-up and take the answer without the wake word (`askFollowUp`,
  `LocalEars.listenForAnswer`, 60 s between questions); a held enema gets an urge check.
- Sensors not in use don't exist: `MonitorHub.sensorsInUse` ("civet", "emg", "bp", "howl"); dashboards hide those
  cards (saved places kept) and neighbors stretch over the hole (`GridLayoutEngine.fillGaps`, display only, not while
  arranging); the markdown export drops empty pelvic/BP/glucose sections.
- Report: exploration sessions now open as a report too. Tabs per session (`ReportTab.forSession`): Summary · Builds ·
  Climax only with climax logic; **Procedure** when anything procedural was logged; Moments; **Trends**; Telemetry.
- Procedure tab (`session/ProcedureReport.kt`, `review/ProcedureUi.kt`, `ProcedureReportTest`): landmark ladder with
  tone underneath; per landmark time to get there, resistance, tone peak and half-release (≥ 0.2 kPa, else noise),
  HR / RMSSD change, EHS, "your usual" with n; Hegar size ladder (held, depth, resistance, tone, EHS); enema rounds
  (amount in, held, urge-over-time chart, cramps with site, release; balloon/prep volumes excluded); catheter time in
  place; stimulation timeline (voice method/site changes + Howl on, ended by the strap's stroking when present) with
  HR avg/rise, RMSSD, strokes/min, near-climax notes, climax per stretch.
- Trends tab (`Trends.compute`): last 30 sexual/exploration sessions (heart, notes, Howl events only; read when the
  tab opens): methods compared (HR rise, near-climax per 10 min, climaxes), with/without a catheter and with/without
  e-stim (time to climax, HR peak, near-climax notes), landmarks this time vs before. n on every number; "Trend, not
  proof" under n = 5.
- Settings → Recording → Sample session → "Add a sample exploration" (Foley + two enema rounds + hand then sleeve).
- Tested on phone portrait, landscape and DeX with the sample sessions. Voice follow-ups not heard on a real phone.

## Phase 6 (design only)

- `docs/HOME_BASE.md`: Windows home base design (phone/home-base split, sync protocol, data folder, Tailscale
  security, build order, questions). Waiting on Ben's review; no code yet.

## Open / unverified

- **Displacement thresholds are unvalidated** (drop ≥3 kPa below rest for 1 s, or losing 70% of preload). Run the
  recording check on the Nov 23 CSVs (`sarah-monitor-2026-11-23-0312.csv`, `…-0516(2).csv`) and tune.
- EMG already feeds the arousal engine when connected (pre-existing; brief says EMG is unvalidated). Ben to decide.
- The real S25 Ultra is not yet connected over wireless debugging; layouts verified on harness + emulators only.

- ECG drawing only at the screen edges: likely a Bluetooth stall; drawing delay is now capped. Unverified
  with the strap on.
- Phase timeline smoothing not yet seen with real session data.
- Screens not yet audited for layout: Kegel, Health, Sleep, Sessions, Settings, Review, Devices, overlays.
- OBS laptop ("Elizabeth", Linux, user nightmicu): setup in `~/.local/share/sarah-obs`, launch OBS with
  the **Sarah Laptop Session** launcher (watchdog + side recorders). Separate feet/phone files were never
  tested with real cameras; the feet file needs a one-time `sudo ~/.local/share/sarah-obs/setup-feet-loop.sh`.
  App side: Settings → OBS recording → laptop IP + WebSocket password (port 4455); top bar shows "OBS ready".

## Pinned for later (Ben's list, not started)

Cycle detection, export fixes, renaming "Load"; relaxation/breathing feature; separate review app with
video sync; body-region AI analysis; Loom alternatives; Kegel/Health/Sleep fit-to-screen.
