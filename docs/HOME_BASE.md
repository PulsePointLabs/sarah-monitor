# Home base: design (Phase 6, for Ben's review before any code)

Status: **draft for review.** Nothing here is built. The open questions at the bottom need your answers first.

## Why

Sarah Monitor started as a phone-only replacement for Vital Signs, so every session lives only on the phone.
Nobody can look at real data without an export, Claude Code can't debug from it, and one lost phone loses everything.
Sarah v1 had the right split (the phone captures, a Windows server stores and routes). This brings that split back
without bringing back v1's sprawl.

## The split

| | Phone (Sarah Monitor) | Windows home base |
|---|---|---|
| BLE sensors, recording, live dashboards | **stays** | never |
| Sarah Live, hands-free voice, follow-ups | **stays** (works offline) | never on the live path |
| In-app review, report tabs, Trends | **stays** (no export needed) | also served, read-only |
| Store of record | a working copy | **yes** (append-only) |
| Analysis code | the shared module | the **same** shared module |
| Debug / crash log | written locally | collected after each session |
| Sarah's chat (later) | client | host |
| Plain data folder for Claude Code | no | **yes** |

Rule: **capture never waits on the network.** If the home base is off, asleep or unreachable, nothing about a
session changes; sync just catches up later.

## Architecture

```
Phone ──(after a session; Tailscale, HTTPS)──► Home base (Windows, always-on PC)
  Room DB (as now)                               ingest service (Kotlin/JVM, Ktor)
  SyncWorker (WorkManager, retries)              ├─ data folder (plain files, the record)
  rolling debug log                              ├─ home.db (SQLite index + computed reports)
                                                 ├─ :analysis (same code the phone runs)
                                                 └─ read-only web: report, Trends (Tailscale only)
```

- **One analysis codebase.** The pure analysis (SessionReport, ProcedureReport, Trends, PelvicSignal, BodySignals,
  ArousalEngine, PressureReview, SessionAnalysis) moves into a Kotlin/JVM Gradle module, `:analysis`, with no Android
  imports. The app depends on it; so does the server. A port to Node would be a fork in logic, and the plan rules
  that out. Most of these files are already pure (they're unit-tested on the JVM), so the move is mostly packaging.
- **Server:** a single Kotlin/JVM process (Ktor + SQLite via JDBC), run as a Windows service (WinSW or NSSM wrapper)
  so it starts with the PC. No Electron, PWA, Capacitor, Base44 or a chat UI in this phase.

## Sync protocol (v1)

All endpoints are under `https://<homebase>.<tailnet>.ts.net:8443/v1/`, bearer token per device.

1. **When:** the session ends (Stop, wrap-up saved) → enqueue. Also on app start, on joining Wi-Fi / Tailscale, and
   every 6 h. WorkManager with exponential backoff; "retried until acknowledged."
2. **Bundle:** the phone builds the session's files (below) and a `manifest.json` listing each file's name, size and
   SHA-256, plus `session_id`, `revision`, app version and Room schema version.
3. **Upload:** `PUT /v1/sessions/{id}/files/{name}` with `X-Sha256`. Idempotent: the server keeps a file it already has
   with the same hash and answers `200 exists`. Big files are sent in 4 MB parts (`?part=n`) so a dropped connection
   resumes where it stopped.
4. **Commit:** `POST /v1/sessions/{id}/commit` with the manifest. The server checks every hash, writes the revision,
   computes the report with `:analysis`, and answers `{ "ack": true, "revision": n }`. Only then does the phone
   record `synced_revision = n` for that session. A session shows a small "home base ✓" in Sessions once acknowledged.
5. **Append-only:** samples (hr, rr, pelvic, emg, ecg, acc, sensor events) are immutable once a session ends. Things
   that can change later (markers, wrap-up, notes, title, category, joins) bump `revision`; the phone re-sends only
   those small files. The server keeps every revision (`rev-0003/…`), never overwrites.
6. **Deletes:** deleting a session on the phone sends `DELETE /v1/sessions/{id}` → the server moves it to `trash/`
   with the date. Nothing is erased on the server without you doing it there.
7. **Joins and "Continue":** a join is a revision of the earlier session plus a tombstone for the later one, with
   `merged_into` recorded; the raw files of both stay.
8. **Debug log:** the app keeps a rolling log (`files/logs/`, 7 days, crash stack traces included). Each sync uploads
   new log segments to `logs/{device}/{date}.log`. The log is written so it never holds readings or voice text.
9. **Backfill:** a one-time "Send all sessions to home base" in Settings, oldest first, same protocol.
10. **Phone storage:** the phone keeps everything by default. An optional "Free space: remove raw samples older than N
    days that home base has acknowledged" can come later; reports and markers stay on the phone either way.

## Data layout (the record)

Default `D:\SarahHome\` (configurable). Plain files Claude Code can read on that machine:

```
SarahHome\
  sessions\2026\11\2026-11-28_2303_3f2a9c1e\        date_time_first8-of-id
    manifest.json             current revision, file hashes, app + schema version
    session.json              the sessions row (category, activities, wrap-up JSON, notes)
    markers.json              every marker with its voice snapshot
    sensor_events.json
    hr.csv.gz  rr.csv.gz  pelvic.csv.gz  emg.csv.gz   one row per sample, column names = Room fields
    ecg.bin.gz  acc.bin.gz    the raw chunks as stored (with a README of the format)
    report.json               computed by :analysis at commit (SessionReport + ProcedureReport)
    rev-0002\  rev-0003\      older revisions of the small files
  trends\trends.json          recomputed after each commit
  logs\<device>\2026-11-28.log
  trash\
  home.db                     SQLite index: sessions, revisions, devices, sync log (rebuildable from the folders)
```

CSV, not a database dump, so anything (Python, Excel, Claude Code) can open a session without the app.

## Security (Tailscale)

- **Tailnet only.** The server listens on the Tailscale interface (100.x / MagicDNS name), not on 0.0.0.0, and the
  Windows firewall rule allows port 8443 on the Tailscale adapter only. No Funnel, no port forwarding, no cloud.
- **TLS:** `tailscale cert` gives a real certificate for `<homebase>.<tailnet>.ts.net`; the server renews it monthly.
- **Pairing:** the server shows a one-time code (QR) on its own screen; the phone scans it and gets a per-device
  token, stored encrypted with the Android Keystore. Tokens can be revoked on the server. A lost phone = revoke its
  token and remove it from the tailnet.
- **Tailscale ACL:** only your devices (tag `sarah-phone`) may reach `tag:sarah-home:8443`.
- **At rest:** the data folder sits on a BitLocker-encrypted drive. Nothing goes to the repo; the repo stays public
  and data-free (fixtures stay synthetic).
- **Logs** carry no readings or voice text, only events and errors.

## Read-only web on the home base

`https://<homebase>.<tailnet>.ts.net:8443/` (tailnet only): the session list, a session's report (the same numbers
as the app's tabs, from `report.json`) and Trends across all sessions, not just the last 30. Read-only in this
phase. It exists so you can look from the PC or a laptop without the phone; the phone's review stays the main way.

## Build order (after you approve this)

1. `:analysis` module: move the pure analysis out of the app, app depends on it. No behavior change; all tests pass.
2. Home base service: ingest, data folder, `home.db`, report on commit; installer script for the Windows service and
   the firewall rule. Tests with synthetic bundles.
3. Phone: rolling debug log, SyncWorker, pairing screen, "home base ✓" in Sessions, backfill button.
4. Read-only web report and Trends.
5. Later, separately: Sarah's chat on the home base.

Each step is its own version and release, like the phases.

## Questions for you

1. **Which PC** is the home base, and is it on most of the time? (Sync waits for it; nothing breaks if it's off.)
2. **Where** should `SarahHome` live (drive letter), and is that drive BitLocker'd?
3. Is **Tailscale** already on that PC and the phone (S25 Ultra), and do you want the server reachable on the home
   LAN too, or Tailscale only? (Recommendation: Tailscale only.)
4. Should the phone **keep everything forever** (default), or offer the "free space after acknowledged" option?
5. Do you want the **read-only web view** in the first cut, or ingest + folder first and web later?
6. Anything from Sarah v1's server you want carried over (its port, folder, or a specific feature)?
