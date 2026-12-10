# Checklist: the asks that keep coming back

Run through this before every release. Each line is something that was asked for more than once.

## Screens
- [ ] Looked at it, not just compiled it: phone portrait, phone landscape and DeX (or another large screen).
- [ ] Telemetry boards never scroll. Every card fits, and no card is a sliver or a giant.
- [ ] No text under 13sp. Labels on icons where there's room.
- [ ] Nothing overlaps: chart axis labels, chips, badges, the toolbar.
- [ ] No empty bands or wasted space. Columns side by side end at the same height.
- [ ] Every empty card says what it's waiting for ("fills in once the H10 is sending"), not just "--".
- [ ] One reading shows once per board. The same number isn't on three cards.
- [ ] When the strap is off, there is one banner with one button. The cards don't each say something different.

## Overlays
- [ ] Minimized overlays stay small: name, number, arrow, one word.
- [ ] The listening pill is small, says listening / got it / saved, then shows what was saved and how it was tagged. It never sits on "writing".

## Sarah
- [ ] She never talks or beeps over a call or a voice chat. Pausing media is fine.
- [ ] No unasked advice, and no "be still" or relaxation coaching.
- [ ] Arousal is not stress. When he has said he's aroused, raised HR and lower HRV aren't called stress.
- [ ] Notes are tagged with every part that applies (stimulation, erection, position, sensation and so on), the way the earlier video review tagged them.
- [ ] Near climax is never logged as a climax.

## Data
- [ ] Checked on real session data on the PC, not only on synthetic data. Real data never goes in the repo.
- [ ] A recording nobody is in gets asked about, then ended at the last data. No 200-hour sessions.
- [ ] Research data is shown in the app with graphs. No plain-text dumps.
- [ ] Small sample sizes are flagged once, with a count on each item.

## Units and words
- [ ] US spelling. Pounds, inches, ounces and °F wherever a person sees or hears it.
- [ ] Plain words. No internals on the screen.

## Release
- [ ] Unit tests pass. Screenshots taken and looked at.
- [ ] Privacy grep is clean: no personal numbers, names, places, hostnames or email in code, comments or tests.
- [ ] The commit message has three parts: what changed, what isn't tested yet, and where to look if something broke.
- [ ] Tag pushed, CI green, release page link shared, home base updated.
