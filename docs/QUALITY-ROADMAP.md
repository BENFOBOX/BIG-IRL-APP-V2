# BENFOBOX live quality roadmap

## Project goal (from the owner, 2027-01-02)

The aim is to push this setup as far as it can go and make it the new gold standard for IRL streamers: bonded Wi-Fi + SIM over RIST and SRTLA, 1080p60 at platform-grade bitrates, with adaptive bitrate that starts as high as the links allow and steps down to what they can carry. Both transports are tuned as well as they can be before any side-by-side A/B test. Do not call anything seamless without phone and recording evidence. Every test recording is named after the test it came from (`test-controller.py queue --note ...`, then `label`).

Test plan (2027-01-02): fixed 3500 kbps SIM off/on for both transports (SRTLA done, RIST next), then adaptive runs with an 8000 kbps ceiling for both, logging bitrate over time. Adaptive exists only in the debug test build so far and would need moving into the production build.

Reference bitrates for 1080p60 (checked against official pages 2027-01-02): Twitch 6 Mbps recommended (Enhanced up to 10.5 Mbps total); YouTube H.264 6 Mbps minimum, 17 Mbps recommended; Kick 6-8 Mbps, 8 Mbps max; Facebook 4.5-9 Mbps; BELABOX belaUI default max 5 Mbps, UI limit 12 Mbps; BELABOX SRTLA latency default 2000 ms.


Planned for a later control-panel patch:

- change video bitrate while streaming without stopping the SRT session;
- user-selectable small/medium/large quality steps;
- separate automatic increase and decrease thresholds;
- cooldown and hysteresis so quality does not oscillate;
- preserve 1080p60 where bandwidth permits;
- show requested bitrate, actual transmitted bitrate, packet loss and RTT;
- when Wi-Fi + SIM redundancy is added, allow per-link differential targets and a combined ceiling;
- request a keyframe after a material live encoder change;
- protect audio bitrate and avoid resolution changes during brief network dips.

The first implementation should use RootEncoder's runtime bitrate control and keep resolution/FPS fixed during a live session. Resolution or codec-profile changes should remain stop/reprepare operations unless tested safe on the target handset.

## Continuity requirement (2027-01-02)

Viewers must never see stutter. Target design, layered from short to long outages: bonded links; fast-down/slow-up adaptive bitrate with a low floor and audio budget kept separate (BELABOX floor 300 kbps, Moblin 250 kbps); a 2000 ms latency buffer; and a Nano relay that feeds the platform through a buffer and switches to a BRB/low scene with live audio when video ingest drops (the NOALBS pattern). No source verified automatic audio-only switching or audio packet priority over RIST/MPEG-TS, so that needs testing here. Stutter is judged from recording gap and decode-error counts.

## Next APK checklist (2027-01-02)

App changes still to make (the current build is `aae9579`; nothing below is in it):

1. Preview stays black after returning from the background (rotation fixes it). Re-attach on resume; see WORKLOG.
2. SRTLA start-up race: the first live path update is deferred 8 times, then falls back to a restart at session start.
3. Keep foreground, preview and surface events in the status report after they scroll out of the phone's event buffer, so the preview bug can be diagnosed from a test.
4. Adaptive bitrate: move it out of the debug build, start high and step down fast on loss. Lift the 8000 kbps RIST ceiling so 10000-12000 kbps can be tested. Log bitrate over time in test status.
5. Check the SRTLA bonded adaptive controller, which has not been tested.
6. Off-Wi-Fi control route so Wi-Fi-loss and SIM-only tests can be run (see WORKLOG).
7. Stutter tests: judge by gap and decode-error counts at 6000 and 8000 kbps.
8. Confirm the 2000 ms SRTLA latency on the app side, and whether the app should send its own `latency=`.
9. RIST start-of-recording decode errors in the first 8 s.

Nano-side items (no APK needed): relay with buffer and BRB/audio fallback, Nano-to-Twitch relay, and a tidy-up of recording names done by the controller (`label`).

## Never freeze, audio last (owner requirement, 2027-01-02)

Viewers must always have continuity of what is happening. If quality has to fall, it falls; the last thing to go is clear audio so viewers can still hear the audience. Researched 2027-01-02 (LiveU, TVU, Dejero, Peplink/Haivision, BELABOX, Moblin, IRL Pro, NOALBS): none of them documents audio-over-video packet priority or automatic audio-only. LiveU/Dejero prioritise network paths, not audio packets. BELABOX/Moblin only lower video bitrate (floors 300/250 kbps) with a separate ~128 kbps audio encode. So this is our own design:

1. Low video floor (about 250-300 kbps) with a separate audio encode (about 128 kbps) that is never reduced.
2. Lower frame rate and resolution before the picture stalls.
3. Protect audio on both links (FEC or duplicate audio packets); RIST/SRT give audio no priority.
4. Nano relay freeze guard: if video stops for a few seconds, switch to a still card with live audio; if audio also stops, switch to BRB (NOALBS pattern: LOW at 800 kbps or 2500 ms RTT confirmed over about 6 s).

Pass/fail test: with a link removed, recordings show no audio gap and no video gap beyond a set limit. A frozen picture counts as a failure.

HUD additions still to make (2027-01-02): audio level meter (tap the microphone PCM; also needed for the audio-last requirement), a true dropped-frame count (RootEncoder's counters are stubbed in `MpegTsStream`), RIST retransmit rate, send-buffer or queue depth, encoder bitrate versus actual sent bitrate, phone battery/temperature/thermal state, cellular signal (RSRP/RSRQ) and network type (4G/5G), GPS speed, and a marker for each link-change event.
