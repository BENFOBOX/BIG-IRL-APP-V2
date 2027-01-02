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
