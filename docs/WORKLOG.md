# Project work log

Append new entries at the top. Record the date, what changed, how it was checked, and any host-side actions separately from repository changes. Use plain language and avoid secrets.

### 2026-12-29 — RIST lifecycle startup trace

- Installed the lifecycle diagnostic and ran one 60-second camera RIST Wi-Fi + SIM test, targeting 1080p60 at 8 Mbps with the standard FPS limiter. The sender initially reported one link and 24 encoder FPS; subsequent samples reported two links, nonzero traffic on both paths and 59–62 encoder FPS.
- The receiver logged five distinct RIST flows between 20:27:19 and 20:27:23, the final two with both peers. The retained phone trace begins partway through startup: at 20:27:22.548 cellular became available with no prior handle, and `connectNow` deliberately stopped the active sender. At 20:27:22.945 it began creating a two-path sender. At 20:27:23.103 a `RIST sender is closed` failure caused a zero-delay retry, and at 20:27:23.130 that retry stopped the new active transport and started another sender. The phone and receiver wall clocks were not independently synchronized, so exact cross-device timing is approximate; the phone trace itself establishes this sequence.
- `MpegTsStream` can retain a sender reference while `stopStreamImp` closes that sender, and reports a send exception through a posted connection-failure callback. This is a plausible shutdown/send race and stale failure causing an unnecessary retry, not yet proven to be the source of the observed exception. First availability of a new cellular handle intentionally restarts the sender under current behavior. No path was deliberately removed or restored.
- The recording had 3,359 timestamped frames, one backward jump of approximately 2.390 seconds at frame 143, four gaps over 25 ms and no ffprobe-reported decode errors. The non-monotonic timestamps make an overall frame rate calculated from the first-to-last timestamp span misleading. Sampled per-path rates were nonzero but do not establish the requested video bitrate was achieved.
- Host-side actions: the temporary authenticated controller was used for the test; the finished recording was labelled with its target settings. GitHub Actions run 52598161599 passed Android unit tests and compilation; run 52600180021 passed tests, built and verified the separate lifecycle diagnostic APK. No seamless handoff or startup fix is claimed.

### 2026-12-29 — RIST startup callback investigation

- The previous multipath run produced four distinct RIST flow IDs and sender names in roughly four seconds; the final flow gained both peers. The recorder was armed once and wrote one file. This is consistent with repeated sender creation and overlapping startup output, but does not prove which phone events caused the two backward timestamp jumps.
- The app reconnects on every relevant `onAvailable`, and `connectNow` stops a running stream before starting again. In RIST multipath only, ignore a repeated availability callback for the same network handle when the sender is already started and not reconnecting. First availability, changed handles, retries, loss handling and other transports retain their previous behavior. Newly added paths still restart the sender; seamless handoff is not implemented.
- GitHub Actions test-only run 52585911203 passed Android compilation and unit tests without assembling or uploading an APK. The old diagnostic app is still installed, so the change has not been tested on the phone and its effect on the observed four flows is unknown.

### 2026-12-29 — Camera SIM and RIST multipath tests

- Ran separate 60-second RIST camera tests at target 1080p60 and 8 Mbps with the standard FPS limiter. The SIM-only sender samples were 60–61 encoder FPS and reported one cellular path. The recording contained 3,480 timestamped frames over 58.058 seconds (59.922 FPS), six gaps over 25 ms, no gaps under 6 ms and no ffprobe-reported decode errors.
- In the Wi-Fi + SIM run, the sender initially reported one path and 20 FPS, then reported two paths and 59–61 FPS in subsequent samples. Both paths showed traffic. The recording contained 3,392 timestamped frames and no ffprobe-reported decode errors, but two backward timestamp jumps occurred near the beginning, including a 2.376-second jump. Because timestamps were non-monotonic, dividing the frame count by the first-to-last timestamp span does not give a meaningful overall FPS.
- The receiver's final cumulative report for the multipath flow stated 41,227 received, 6,962 recovered and zero lost. Sender status samples reported zero retransmitted packets; these different counters are not interchangeable. No path was deliberately removed or restored, so seamless handoff was not tested.
- Host-side actions: the new camera recordings were labelled with their target settings. The paired phone stopped streaming and its session became stale. The native SRT redundancy and SRTLA tests remain pending; no receiver or firewall configuration changed.

### 2026-12-29 — Camera versus test-video comparison

- The user observed that the selected test video looked juddery in the phone preview, before receiver playback. The exact selected file has not been verified against the reference clip.
- Ran consecutive 60-second RIST Wi-Fi tests with the same 1080p60 profile, 8 Mbps target and normal FPS limiter. Camera encoder samples were 59–63 FPS; its receiver recording had 3,507 timestamped frames over 58.646 seconds (59.782 FPS), four gaps over 25 ms, no gaps under 6 ms and no ffprobe-reported decode errors. The test-video encoder samples were 28–34 FPS; its recording had 1,717 timestamped frames over 58.805 seconds (29.181 FPS), 928 gaps over 25 ms, 45 gaps under 6 ms and ffprobe-reported decode errors.
- Both tests reported one RIST path and zero retransmissions at sampled intervals. These single runs strongly implicate the selected file or phone-side file playback path, but do not distinguish between them or establish that camera streaming is always smooth under other conditions.
- Host-side actions: the new camera and test-video files were labelled with their target settings. The camera recording started at 18:06:20 and the test-video recording at 18:08:50; the existing recordings-manager filename format cannot include the source. The phone was returned to the test-video source and stopped streaming. No receiver configuration or APK was changed.

### 2026-12-29 — Paired 1080p60 pacing diagnosis

- The paired diagnostic app used the selected test video and a 60-second `MAXIMUM_1080P60` profile. A Wi-Fi RIST run with the test controller's default `forceFpsLimit(true)` reported 29–34 encoder FPS and 31.329 receiver-timestamp FPS over 58.891 seconds, with no ffprobe errors.
- Repeating over Wi-Fi RIST with the FPS limiter disabled reported 60–62 encoder FPS and 60.160 receiver-timestamp FPS at 3.5 Mbps, with no ffprobe errors. At the selected 8 Mbps target, a second run reported 60–62 encoder FPS and 59.476 receiver-timestamp FPS over 58.931 seconds, also with no ffprobe errors and no reported RIST retransmissions.
- The 8 Mbps file still had irregular timestamps: 1,808 adjacent intervals under 6 ms, 912 over 25 ms, and 1,277 alternating short/long adjacent pairs. These are timestamp observations, not wire-arrival measurements; the high average FPS does not establish smooth playback.
- A single-SRT test with the limiter enabled reported 30–35 encoder FPS and 31.888 receiver-timestamp FPS over 58.205 seconds, with ffprobe errors. A subsequent limiter-off SRT attempt reached 58–62 encoder FPS but the receiver accepted it only briefly, then rejected a reconnect; it is not a valid quality comparison.
- Verified against the pinned RootEncoder 2.8.2 source that `prepareVideo` enables `forceFpsLimit(true)` and its FPS limiter drops frames when timestamps arrive too close together. The paired A/B therefore identifies a real candidate for the low frame count, not a harness-only cap: disabling it recovers average 60 FPS, but the file timestamps remain highly irregular. The first point where cadence becomes irregular is still unproven.
- Validation: 15 paired-controller tests passed. No APK or source-code changes were made. Bonded SRT and SRTLA were not tested because their current receiver destinations were not verified.
- Host-side actions: finalized and labelled the new RIST recordings. Preserved the previous SRT-labelled recording copy; the newly captured IPv6 SRT file was given a unique, accurate filename. Closed the temporary pairing controller after the phone session expired. No receiver, firewall, or forwarding configuration changed.

### 2026-12-28 — Paired controls and source-side FPS diagnostics

- The user ran a manual SRT redundancy test. The phone's last paired status reported `BONDED_SRT` and connecting; the bonded receiver logged no connection and produced no file during the observed window. The status was stale when inspected, so this does not establish whether traffic reached the Nano or why the test failed.
- Extended opt-in debug pairing to start all existing transports and profiles, including SRT redundancy with an explicitly supplied destination, and to update saved destinations, select the camera or an already chosen test video, operate the torch, stop a stream and adjust bitrate. Destination changes are rejected while streaming and validated using the same rules as local starts. The user must still grant Android permissions and select a video using the system picker.
- Added sender-side encoded FPS to paired status and an opt-in FPS-limiter comparison for bounded tests. These are diagnostics, not a proven frame-rate fix. The limiter returns to the normal setting after the test; any longer loss-of-contact allowance must also be explicitly requested and remains bounded.
- The user-selected test video is retained for switching during the lifetime of the streaming service, then its persisted read permission is released. The paired-control panel describes the expanded permissions.
- Compared a downloaded copy of the documented reference clip against the first five seconds of the direct-SRT recording using locally downscaled grayscale frames. Their best alignment had mean absolute pixel difference 4.19/255, consistent with the reference being the selected clip but not proof that the phone file is byte-identical.
- A separate Nano-only loopback control copied the reference video through a temporary UDP-to-SRT sender, SRT listener and UDP-to-TS recorder. The 4.783-second captured span had 285 timestamped frames (59.373 fps), two gaps over 25 ms and ffprobe decode errors. The sender and recorder did not stop cleanly, so this short, different pipeline cannot rule out receiver problems or validate the phone path.
- Added a manually dispatched GitHub test-only job target so Android unit tests and compilation can run without producing another APK. GitHub Actions run 52291954423 passed; its APK build and upload steps were skipped. The receiver timing and whole-stream handoff issues still require diagnosis and device verification; no streaming-quality or seamless-handoff fix is claimed.

### 2026-12-28 — Direct SRT timing checks

- With the paired phone reporting a test video and Wi-Fi as its default route, ran two separate 60-second fixed-bitrate direct SRT tests, targeting 3.5 Mbps at 720p30 and 1080p60. The sender reported streaming throughout sampled intervals and stopped at its test limit. The listener accepted each session; this is not a failover test.
- The 720p30 recording had 1,667 timestamped frames over 58.471 seconds (28.493 fps), 877 alternating short/long adjacent interval pairs out of 1,665 valid pairs, and a decoder error. The 1080p60 recording had 1,564 timestamped frames over 58.615 seconds (26.666 fps) and a decoder error. Each is one run; these receiver measurements do not identify the cause.
- Ran one further 60-second RIST Wi-Fi test at the same requested 1080p60 and 3.5 Mbps settings. It reported one RIST path in sampled status and produced 1,868 timestamped frames over 58.705 seconds (31.803 fps), with no ffprobe-reported errors. The sender and receiver paths differ from direct SRT; this does not establish a protocol ranking or explain the lower frame rate.
- Downloaded the documented public 1080p60 reference clip again and verified its published SHA-256. It has 300 regularly timed frames across five seconds and no ffprobe errors. The paired status identifies only `test_video`, not its filename, so it has not been proven to be the exact file selected on the phone.
- Extended the guarded recording-name patch and helper to support labelled direct SRT files. Moved the two confirmed, closed test recordings into the recordings manager under their actual test-start timestamps and requested settings; the receiver had assigned each a filename dating from when it started listening, not when the stream arrived.
- Host-side actions: backed up the recordings manager as `/usr/local/bin/bigirl-recordings-web.py.before-srt-names-20261228`, applied the two-pattern update and restarted that service only. Verified both new SRT files in the manager and HTTP byte-range responses; the external recordings route still requires authentication. The RIST file was also labelled, and the previously saved recordings remain present.
- The installed remote controller cannot start native SRT redundancy. It needs a manual on-device test, and its default destination must be checked before sending traffic.

### 2026-12-28 — Investigate frame pacing and path handoff

- Examined all six fresh recordings. In the clean RIST Wi-Fi recording, 1,266 of 1,604 adjacent timestamp-interval pairs alternated between less than 12 ms and more than 50 ms; in the SRTLA Wi-Fi recording, 1,167 of 1,533 did so. These are overlapping pairs, not lost-frame counts. Two consecutive intervals in most such pairs total close to two 30 fps frame periods. Both protocols use the same looping video source and encoder framework but different downstream paths; this pattern motivates source/encoder measurements and does not prove the cause.
- Added short-interval and alternating-interval counts to `analyze-frame-timing.py`, including regression tests. The original source file and phone encoder timestamps have not yet been measured.
- Found that Android `onLost` currently stops and rebuilds the entire stream even when the other bonded link remains available; network `onAvailable` can also call the full reconnect path. The home Wi-Fi debug controller intentionally stops its test after 15 seconds without contact. Neither behavior establishes seamless handoff, and changing the path lifecycle requires device-level testing.
- The RIST receiver uses a 1,000 ms recovery setting; the isolated SRTLA tests used the SRT listener defaults without explicit `lossmaxttl` or latency. Their receive pipelines also differ. These tests are not a controlled protocol ranking; use matched recovery settings and repeated trials.
- OpenIRL now marks the legacy receiver project as unmaintained. Its replacement Relay documents x86-64 only and RIST as a licensed plugin, so it is not a drop-in replacement for the ARM Nano. No receiver or firewall configuration was changed and no APK was built.
- Verified the StreamBox Python suite: 31 tests ran successfully, including 3 opt-in skips. Existing receiver services remained active and experimental UDP listeners remained closed.

### 2026-12-28 — Complete RIST and SRTLA path comparison

- Ran a 60-second fixed-bitrate 720p30, 3.5 Mbps test-video session for each remaining mode: RIST SIM-only, and SRTLA Wi-Fi-only, SIM-only, and Wi-Fi + SIM. Together with the preceding RIST Wi-Fi-only and multipath sessions, this covers all six requested RIST/SRTLA path combinations. Labelled the isolated files with their requested settings, not measured output quality.
- RIST SIM produced 1,089 timestamped frames over 39.69 seconds, approximately 27.41 fps, with ffprobe decode errors. The sender reported one active link during the sampled interval.
- SRTLA Wi-Fi produced 1,535 timestamped frames over 55.921 seconds, approximately 27.43 fps, with no ffprobe-reported errors. SRTLA SIM produced 936 frames over 34.148 seconds, approximately 27.38 fps, with decode errors. SRTLA Wi-Fi + SIM produced 1,376 frames over 52.439 seconds, approximately 26.22 fps, with decode errors. The sender reported one active path for each single-link test and two for the combined test in sampled status.
- Each test was a single run, and the SRTLA and RIST receive pipelines differ, so this is not a controlled protocol ranking or a diagnosis of timestamp irregularity. The recorded duration is timestamp span, not a direct measurement of transport uptime. Direct single-SRT and native bonded-SRT modes were not rerun.
- Host-side actions: ran a temporary SRTLA receiver and IPv6 bridge and isolated each SRT output into its own file. Stopped the temporary receiver and bridge and verified ports 10012, 10013 and 19003 were closed. All six originals appeared in the authenticated recordings manager and served HTTP byte ranges.

### 2026-12-28 — Fresh labelled tests

- At the user's request, deleted the 85 recordings listed by the deployed manager, including their associated playback caches. One stale RIST session had held a file open for over ten hours; sent its normal stop command before deleting that file. The phone's test source and recordings outside this manager were not deleted.
- Extended the deployed manager to accept test filenames that include protocol, requested link mode, target profile, starting bitrate and fixed/adaptive mode. After checking that a test produced one completed recording, use `streambox/name-test-recording.py` with the confirmed settings to label that file. This is a manual step, not automatic metadata detection; filename targets do not establish achieved FPS or bitrate. Backed up the prior manager as `/usr/local/bin/bigirl-recordings-web.py.before-test-names-20261228`.
- Ran separate 60-second fixed-bitrate RIST Wi-Fi + SIM and Wi-Fi-only test-video sessions, both targeting 720p30 at 3.5 Mbps. The phone reported two active RIST paths for the combined test and one for Wi-Fi. Labelled the isolated receiver files accordingly.
- Receiver timestamp analysis measured about 27.3 fps for both recordings, with 771 and 796 gaps over 50 ms respectively. These measurements do not identify the cause of the judder or prove the achieved source frame rate. SRTLA and SIM-only were not rerun in this round.
- Verified the guarded filename patch and renaming helper with focused tests and an isolated manager test covering listing, byte-range download, playback-cache paths and deletion. The live manager remained authenticated and listed both new files.

### 2026-12-28 — Repair recordings access and listing

- Updated the app's StreamBox WebView to use the authenticated nginx recordings path, preferring the home LAN and falling back to the Tailscale address on connection errors. The monitor uses the same host order. This does not route WebView requests through the embedded Tailscale experiment.
- Added a guarded patch for the deployed manager: listing recordings no longer remuxes and probes every file. Duration and video metadata are omitted from the list; preparing a playback copy remains on demand. The repository installer is an older, different implementation and was not deployed.
- Host-side actions: backed up the deployed manager at `/usr/local/bin/bigirl-recordings-web.py.before-fast-list-20261228`, applied the guarded patch, and restarted only the recordings web service. Verified its list returns 85 entries promptly, nginx still returns 401 to unauthenticated LAN requests, and receiver and RIST recorder services remain active. A recent RIST file was prepared and served with an HTTP range response on an isolated local test service. Actual Android/browser sign-in and playback still need user verification.

### 2026-12-27 — Experimental per-path bitrate feedback

- Extended paired debug tests to opt into adaptive bitrate for RIST Wi-Fi/multipath and SRTLA. For multipath RIST and SRTLA, the controller keeps separate path feedback, responds to sustained congestion, loss of a path or stale feedback, and increases slowly. The existing single-path RIST controller is retained. Manual bitrate changes disable the experimental controller. Normal streaming remains fixed-rate.
- Exposed the pinned SRTLA sender's per-link RTT, loss estimate, ACK age, counters and exclusion state through the Android bridge; exported RIST control-feedback and RTT-mute state. SRTLA ACK entries and RIST control messages do not prove downstream video quality, and the two loss metrics are different. Controlled receiver and device tests are required before enabling adaptation by default.
- Rust host `cargo check` against the pinned sender and a host C syntax check of the SRTLA JNI bridge passed. Focused Kotlin and paired-controller tests were run. The Android Gradle compile was stopped at the user's request; no APK was built and no CI run or push was started.
- Host-side actions: installed an isolated Rust toolchain under the session workspace and ran local checks. No receiver, firewall or router changes.

### 2026-12-27 — Prepare path recovery experiments

- Added bounded, opt-in paired tests for the pinned libRIST sender's RTT-based multipath muting and for a configurable SRTLA SRT recovery latency. Existing defaults remain unchanged; the status values report requested settings, not measured negotiated latency. Neither change adds adaptive encoder bitrate or server-side fallback. The receiver's buffering and the actual negotiated delay must be checked during future tests.
- Checked the pinned libRIST URL parser and RootEncoder 2.8.2 source for the parameter names and milliseconds units. Focused Kotlin tests, including the existing SRTLA config tests with RootEncoder's parser, and Python controller tests passed. Android debug Kotlin compiled using an existing AAPT2 override with the unchanged native build skipped; Gradle's unit test task could not finish because its offline cache lacks `org.json`. The Android NDK is also unavailable. No APK was built and no phone or receiver test was run.
- Host-side actions: ran the existing Python controller test suite only. No service, firewall, or router changes.

### 2026-12-27 — Watchable copies of earlier RIST tests

- The paired phone was not reporting, so no new stream was started. Created two browser-playable, re-encoded copies of the previous identified RIST SIM-only and Wi-Fi + SIM recordings in the existing authenticated recordings cache. The overlays show the 8,000 Kbps target and the range of sampled sender TX values from each test, clearly marked not live; these are not receiver throughput measurements.
- Verified the overlay visually, confirmed both MP4s are served by the recordings API with byte-range responses, and checked their dimensions and frame counts. Re-encoding can change image quality and timestamp handling, so these copies are for viewing, not authoritative frame or quality measurements; the original recordings remain unchanged.
- Correction to the preceding entry: the 31.9 fps / 580-gap recording is the SIM-only test, and the 12.6 fps / 353-gap recording is RIST multipath, not the other way around. The receiver's packet-drop/PES log cited below is from the SRTLA test, not the direct Wi-Fi SRT test.
- Host-side actions: stopped the bounded test controller. No receiver configuration, router rule, or APK was changed.

### 2026-12-27 — Repeat transport checks using the selected test clip

- Confirmed the phone reported `video_source=test_video`, then ran bounded 60-second 1080p60/8 Mbps tests. RIST Wi-Fi-only reported 1/1 and 0 sampled retransmissions, with about 7.6–8.9 Mbps sampled TX and 9–20 ms RTT. RIST SIM-only reported 1/1, but RTT rose from 465 ms to 17.7 seconds and measured SIM TX fell; its receiver recording decoded at about 31.9 fps with a maximum timestamp gap of 70.7 ms and ffprobe errors. Do not treat the SIM result as a viable quality pass.
- RIST multipath reported 2/2 and traffic on both links, but RTT rose from 34 ms to 13.3 seconds; its recording decoded at about 12.6 fps with a gap up to 7.96 seconds. SRTLA multipath reported 2/2 and nonzero traffic on both links throughout its sampled live window, but its receiver logs showed high RTT estimates, receiver-dropped packets, and MPEG-TS/PES warnings. Single SRT on the current Wi-Fi default route remained connected for 60 seconds. Sender connected/bitrate and receiver visual quality disagree; these runs do not establish best-quality transport.
- Receiver-side frame analysis was inconsistent with a clean 60 fps result: the two identified RIST recordings decoded at about 31.9 and 12.6 fps, with 580 and 353 timestamp gaps over 1.5 frame intervals; one had ffprobe decode errors. The test video loops every five seconds, so the very large SRTLA/ordinary receiver file could not be isolated confidently to this run. Single-SRT SIM-only still requires disabling Wi-Fi because Single SRT follows Android's active default route. A clean per-test recording and a second run per mode are needed before ranking.
- Host-side actions: stopped the temporary SRTLA receiver and IPv6 bridge and confirmed UDP 10012/10013 were closed. The paired test controller was subsequently stopped. No APK or persistent receiver/firewall configuration changed.

### 2026-12-27 — Prepare debug video-source tests

- Added a debug-only file picker to select a looping video instead of the camera, with a visible warning, muted microphone audio, a return-to-camera control, and source identification in paired-test status. Source changes are rejected while streaming; stream starts and reconnects restart the clip. This is a test input, not an automated network-impairment, visual-quality or VMAF system.
- Verified the recommended SampleFiles CC0 sample using its published SHA-256 and ffprobe: H.264, 1920x1080, 60 fps, five seconds. It is a synthetic pipeline check rather than representative IRL footage.
- GitHub Actions run `52118610281` passed the Android unit tests and built the debug APK from commit `eaf567d`. The build used an ephemeral signing key, so an in-place update may be rejected.
- Host-side actions: checked that no Android device was attached and downloaded the sample to session storage for format verification. No receiver or firewall configuration changed. Phone playback, source switching, and end-to-end video tests still require device verification.

### 2026-12-27 — 8 Mbps transport comparison in progress

- Ran bounded 60-second phone tests at 1080p60 with an 8 Mbps video target. RIST Wi-Fi-only and SIM-only each reached 1/1 links; multipath reached 2/2 with nonzero sampled traffic on both paths. Actual sampled sender rates varied below the target, so the target is not a measured constant rate.
- The Wi-Fi, SIM and multipath recordings respectively had 3,508, 3,494 and 3,467 timestamped frames over 58.560, 58.259 and 57.729 seconds. Timestamp analysis found 8, 4 and 7 gaps over 1.5 frame intervals, maximum about 33.3 ms in each; the multipath file also had one non-monotonic timestamp. ffprobe reported no decoding errors. Short recordings of potentially different camera content do not establish which transport gives the best visual quality or resilience.
- Single SRT on the Wi-Fi default route repeatedly reconnected without a usable recording. The receiver logged an INVALID connection request, but the cause is not established. SIM-only single SRT and 8 Mbps multipath SRTLA remain untested; the phone stopped reporting before the latter could be queued. No APK was built.
- Host-side actions: ran the paired controller and briefly started an experimental SRTLA receiver and IPv6 bridge; all were stopped. Confirmed TCP 8091 and UDP 10012/10013 were no longer listening. Existing receiver and recording services were not changed.

### 2026-12-27 — SRTLA SIM and dual-link test after router rule

- After the user added the router's IPv6 UDP 10012 rule, a 30-second SRTLA SIM-only test reached 1/1 links and delivered a 1920x1080 recording with 1,488 frames over 25.12 seconds.
- A 60-second SRTLA Wi-Fi + SIM test reached 2/2 receiver links; both paths reported nonzero traffic in sampled phone status. The receiver logged two registrations in one group. The resulting 1920x1080 recording has 3,274 frames over 54.90 seconds; frame timestamp analysis reports about 59.87 fps, eight gaps and a maximum 49.98 ms gap. This verifies simultaneous link registration and traffic under these conditions, not seamless failover, sustained high-motion quality, or stutter-free operation. Both tests used a 3.5 Mbps video target.
- Host-side actions: temporary SRTLA receiver, IPv6 bridge and paired controller were stopped; ports 10012 and 10013 were confirmed closed. The router rule remains under the user's control and should be disabled outside testing because the experimental receiver is unauthenticated.

### 2026-12-27 — Compare public IPv6 RIST and SRTLA on SIM

- On the installed app, a 30-second RIST SIM-only test used explicit Android network binding to the Nano public IPv6 RIST listener. The sender reported one SIM link, 24–33 ms RTT in sampled statuses, and zero retries in those samples; receiver cumulative statistics reported 12,080 packets and zero lost. The Nano recorded 1,681 H.264 frames at 1920x1080 over 28.28 seconds. ffprobe reported one decoding error, so this is not evidence of flawless video.
- SRTLA SIM-only on the same public IPv6 host but UDP 10012 stayed at 0/1 links. A packet-count capture on the Nano's Ethernet interface counted one inbound datagram during the SIM test, versus 7,869 during a separate Wi-Fi-only baseline; the single datagram's source was not identified. The temporary receiver logged no new SIM registration. This narrows the failure but does not distinguish sender binding/routing, carrier path, router firewall, or lost return traffic.
- BELABOX's public SRTLA README describes Linux source routing and warns its open-source receiver is unsupported; Android network binding needs independent validation. No APK or transport configuration changed.
- Host-side actions: bounded controller, receiver, bridge and packet-count capture were stopped; temporary UDP 10012/10013 listeners are closed, and RIST and telemetry services remain active.

### 2026-12-27 — Prepare grouped RX and link-testing improvements

- Changed the repository's telemetry installer to calculate recording-growth rate over a minimum two-second window, so closely spaced status requests no longer reset the sample and produce a false zero. This remains a recording-rate estimate, not direct network receive throughput.
- Added bounded SRTLA Wi-Fi-only and SIM-only commands to the paired test controller and debug app so the next build can isolate the failing path. This adds test capability; it does not itself fix or prove SIM bonding.
- Added a guarded patch generator to update the Nano's existing API without overwriting its additional recording-session controls. The repository installer is older than the deployed service and must not be used to replace it without reconciliation.
- Validation: 19 StreamBox unit tests pass; three isolated media/receiver tests were skipped. Seven focused Kotlin/JUnit tests pass, covering the rate display, SRTLA test routing, and SRTLA address/endpoint handling. The full offline Android test task was stopped because it consumed too much Nano memory; GitHub Actions run `52109860390` subsequently passed the full Android unit test task and built the debug APK from commit `0743937`. A rapid-poll live test was inconclusive because the phone stopped reporting partway through.
- Host-side actions: patched and restarted the idle Nano telemetry service, verified its status and session fields, and retained `/usr/local/bin/bigirl-telemetry-api.py.before-rate-20261227` for rollback. An initial health check ran before the service finished starting and automatically restored the original; a retry with a readiness wait succeeded. Temporary receiver, bridge, and controller were stopped.

### 2026-12-27 — Avoid blinking path-rate readings

- Fixed a display-clock mismatch that made newly sampled Wi-Fi/SIM rates look like future samples until the next UI tick, causing the rate to blink between a number and a status. Rates still expire after three seconds when updates stop.
- Added a regression test covering a sample arriving after the last UI tick and a genuinely stale sample. The focused Kotlin/JUnit test passes locally without building an APK. Android CI run `52107202506` was canceled at the user's request to batch fixes; full Android and phone validation remain pending.
- Host-side actions: two bounded SRTLA tests before this change delivered 1080p video but registered only one of two links. Nano RX telemetry briefly reported disconnected while the sender still reported streaming; its file-growth-based measurement needs further investigation. Temporary test receiver and bridge were stopped.

### 2026-12-27 — Report measured live TX and RX rates

- Changed the sender overlay to show the encoder's live transmit rate and measured per-path Wi-Fi/SIM rates for SRTLA and RIST. Single SRT reports its measured sender rate only on the selected route. Bonded SRT's per-path rate stays marked unavailable because its current native sender exposes only an aggregate link count; unknown path state is shown as `?` instead of falsely claiming that path is down.
- Changed the receiver overlay and diagnostics to distinguish unavailable telemetry, a connected receiver with no video yet, and a measured zero receive rate. Receiver resolution is shown only when the Nano reports a connected stream.
- Added unit cases for measured/unknown rates, receiver waiting states, rate freshness, and SRTLA bytes/sec conversion. `git diff --check` passed; local Android tests could not run because this checkout has no Gradle wrapper or installed Gradle. GitHub Actions run `52103270882` passed the unit tests and APK build.
- Host-side actions: none. No phone, Nano, receiver, or firewall configuration was changed.

### 2026-12-20 — Prepare IPv6 views and request Wi-Fi for RIST

- Updated the app's StreamBox Recordings button to open the active manager on TCP `8081`.
- Updated the recordings-manager installer to include both normal and IPv6 SRT recording directories, recognize IPv6 recording filenames, and preserve the existing delete token when rerun.
- Updated the monitor installer with a feed selector for the generic SRT playlist and the IPv6 SRT playlist. The recordings manager link now uses the StreamBox Tailscale address.
- RIST Main failed while binding its first (Wi-Fi) socket, before attempting the SIM socket. Changed multipath setup to actively request Wi-Fi using `ConnectivityManager.requestNetwork`, instead of passively observing it. This is a candidate fix; it still needs a CI build and phone test.
- Validation: both shell installers pass `bash -n`; the embedded Python service compiles with StreamBox Python; `git diff --check` passes. Local Android build tools are unavailable.
- Deployment status: repository changes are uncommitted and the server scripts have not been installed. Host-side actions were read-only checks only; no receiver or firewall configuration changed.

### 2026-12-19 — First installed APK RIST test

- The user installed the debug APK from successful GitHub Actions run #108 (commit `8ef2c46`).
- RIST Main used the configured StreamBox endpoint on UDP `11000`; its IPv6 URL format is correct. Start failed while binding its first socket: native diagnostics report `android_setsocknetwork` returned `Operation not permitted`. The app showed 0 links and both paths down, despite receiving Wi-Fi and cellular network handles. The receiver was not reached, so endpoint reachability and receiver merge are not tested.
- Next: resolve the Android per-socket binding denial and build a corrected APK. Do not change the StreamBox or firewall based on this failure; no media was sent.
- Separate baseline: the user selected Single SRT at the default public IPv6 endpoint on UDP `10020`; the app displayed LIVE. Read-only StreamBox checks showed the IPv6 receiver accepted an SRT session, emitted HLS data, and produced a 44.45-second, 35.9 MB MPEG-TS file. This verifies basic sender-to-receiver delivery, not bonding.
- The recordings page did not show that file because the active recordings manager and telemetry API are configured for `/home/benfobox/bigirl-recordings`, while IPv6 SRT writes to `/home/benfobox/bigirl-ipv6-recordings`. The monitor page loads `/live/stream.m3u8`; IPv6 SRT creates `/live-ipv6/stream.m3u8`. Update and deploy these views separately.
- Host-side actions: read-only service, log, listener, and recording metadata checks. No receiver or firewall configuration changed.

### 2026-12-19 — RIST per-network binding and A/B path status

- Replaced RIST's process-wide Android network selection with per-socket binding through `android_setsocknetwork`. The pinned libRIST Android build now binds each UDP socket immediately after creation and before its peer handshake; the JNI sender selects the Android network for each peer. Single-path RIST binds to SIM; RIST Main binds separate peers to Wi-Fi and SIM, and Wi-Fi-only/SIM-only fallback keeps the correct path identity.
- RIST diagnostics and live status now report Wi-Fi and SIM independently, so a `2/2` result can be checked against each physical path.
- Changed the RIST default from the Tailscale-only address to the StreamBox public IPv6 address on UDP `11000`, and migrate the old saved Tailscale endpoint. Tailscale-only media addresses cannot verify direct Wi-Fi + SIM paths.
- StreamBox recording start control is now best-effort; its unavailability no longer blocks a transport experiment.
- Validation at implementation time: `git diff --check` passed. The earlier push failed, but the commits were later pushed by the user; CI run #108 passed and produced the installed APK. See the later device-test entry above for the observed runtime failure. Public UDP `11000` reachability and receiver-side RIST Main merge remain unverified.
- Host-side actions: no Nano or firewall changes.

### 2026-11-22 — Persistent RIST diagnostic report
- Added a bounded persistent app trace, bounded native libRIST trace, and an in-app Copy RIST Diagnostic button.
- The report captures mode, endpoint, state, link count, startup failures, reconnect reasons, native creation failures, and libRIST warnings/errors. It survives app reopening and avoids credentials.
- Static source checks and ZIP integrity checks passed. Android CI/device testing remains required.
- Host-side actions: none.

## 2026-11-21 — SRTLA sender and receiver integration

- Added a distinct SRTLA app mode backed by the pinned Rust sender, with each available Wi-Fi/cellular UDP socket bound through Android's network handle. RootEncoder sends SRT to the local proxy; the app reports active receiver links separately from the local encoder connection and reconnects if all links fail.
- Added one-path fallback behavior for SRTLA and RIST Main when either network disappears, and added a pinned OpenIRL `srtla_rec` install script for the Nano forwarding UDP `10012` to its existing SRT input on `127.0.0.1:10000`. Public source inspection confirmed matching REG1/REG2 registration and backward-compatible extended keepalive handling.
- SRTLA reconnect backoff now resets only after an actual receiver link becomes active, not merely when RootEncoder connects to the phone-local proxy.
- Added SRTLA endpoint parser tests and Rust setup to CI. Native/APK build and device reception remain unverified because Java, Gradle, Cargo, Android SDK/NDK, and CMake are unavailable in this environment.
- Host-side actions: none. The Nano setup script was added but not executed; no firewall or service configuration was changed.

## 2026-11-21 — RIST multipath and method ranking

- Added RIST Main multipath as a separate app mode. It creates same-CNAME peers with equal weights, binds their UDP sockets to Android Wi-Fi and cellular networks before starting libRIST, and reports the connected-link count. The CNAME is generated per sender session to avoid merging unrelated streams.
- Clarified the SRT broadcast label and docs: it duplicates packets for path redundancy, not bandwidth aggregation. The RIST multipath receiver behavior on the Nano is still unknown; no host configuration was changed.
- Ranked the viable methods for this phone → Nano → Twitch setup: RIST Main multipath is the best custom-app aggregation candidate if the Nano can merge it; SRTLA is a well-established bonding option but requires a compatible receiver/service; Speedify is an easier VPN-level bonding experiment but conflicts with the app's explicit per-socket network binding; SRT broadcast is redundancy only; single-link SRT/RIST are baselines; direct RTMP via Larix is a simpler path to Twitch but bypasses the Nano.
- Validation intentionally deferred until implementation completion, as requested. No Android build, native build, or device test has run. The available local environment lacks the Android and native toolchains.
- Host-side actions: none. No Jetson configuration was changed.

## 2026-11-21 — Native bonded SRT integration in progress

- Added the bonded-SRT transport mode and a shared H.264/AAC MPEG-TS sender path for RIST and bonded SRT. The bonded sender creates an SRT broadcast group with Wi-Fi and cellular members and reports connected-link count.
- Added a pinned SRT v1.5.3 Android build with a source patch to bind each group-member UDP socket to its Android `Network`. The patch anchor was checked against the pinned upstream source and corrected to target the socket-creation block uniquely.
- Updated network callbacks so they observe Wi-Fi without requesting it, keep cellular availability requested, and report network-loss state without changing the phone's global data settings.
- Updated the README, bonding notes, and project instructions to distinguish this custom SRT group sender from SRTLA and to mark native transports as unverified.
- Validation: `git diff --check` passed. Local Android/native builds and Python syntax checks are unavailable because Java, Gradle, Android SDK/NDK, CMake, and Python 3 are absent. No GitHub Actions build or on-device receive test has run.
- Host-side actions: none. No Jetson configuration was changed.

## 2026-11-21 — RIST sender integration in progress

- Added a transport selector for Single SRT and RIST while retaining one RootEncoder camera/encoder pipeline. Both modes use the selected saved H.264/AAC profile; the default remains 1080p60 at 8 Mbps video.
- Added a RootEncoder `StreamBase` implementation that packetizes H.264/AAC as MPEG-TS and sends it through libRIST Main Profile. The native sender uses libRIST custom UDP callbacks and binds sockets to Android's selected cellular network.
- Added a pinned libRIST Android NDK/Meson build and CI setup. The first dependency/API review matched the JNI calls to the local libRIST v0.2.20 headers; this is not a substitute for the pending CI build.
- Updated the UI to show the selected transport and mode-specific destination. This entry describes the prior state before the bonded-SRT integration recorded above.
- Validation: `git diff --check` passed. A local APK build is unavailable because Java/Gradle/Android SDK are absent; Python syntax validation could not run because Python 3 is absent. No GitHub Actions build or on-device RIST receive test has run yet.
- Host-side actions: none. No Jetson configuration was changed.

## 2026-11-21 — Project and Nano baseline

- Revised the SIM-only SRT approach after checking Android's network APIs: the app requests cellular availability and waits for it, but no longer binds the entire app process to cellular. With Wi-Fi off, Android's default network should route the SRT connection over SIM; future bonded sending needs per-socket routing.
- Changed the app's default endpoint from the private home-LAN address to the previously tested public IPv6 SRT listener on UDP `10020`. Existing installs using the old default are migrated; custom saved endpoints remain unchanged. The public IPv6 address can change and must be kept current.
- Updated the README and Copilot project context to distinguish a single cellular SRT link from Wi-Fi/cellular bonding. No Jetson host configuration was changed.
- Read-only StreamBox check confirmed the configured IPv6 address is still assigned to `eth0` and the SRT listener is active on UDP `10020`.
- Validation: `git diff --check` passed. A local Android build could not be run because Java and Gradle are unavailable in this environment.
- Read the user's earlier project history: target is best practical image quality, FPS, and reliability from the Find X9 Pro through the Nano to Twitch. The first benchmark should hold one 1080p60 H.264/AAC encode and bitrate constant while testing single SRT, native SRT bonding, and RIST. SRTLA is deferred because the existing Nano does not run a production-compatible receiver.
- Verified integration requirements: RootEncoder's `GenericStream` exposes only one selected transport and has no RIST client or native SRT-group sender. The checked local SRT build has `ENABLE_BONDING=OFF`; libRIST has Android platform support in source but no Android sender is integrated into the app. A real comparison needs a shared encoded-frame path and native sender integrations, not just a transport dropdown. The SRT receiver/recording and RIST receiver are present on the Nano, but no Nano configuration was changed.
- Reviewed RootEncoder 2.8.2 source: `StreamBase` exposes encoded H.264/AAC callbacks, so the app can share one hardware-encoder pipeline across sender modes. Its SRT client owns its transport and MPEG-TS packetizer, so this still requires a custom stream class. The SRT bonding API allows per-member socket options, but there is no existing Android `Network` handle integration in this app. libRIST provides custom UDP transport callbacks that may support per-peer Android socket binding; this needs a native proof of concept.
- The attempted current START test produced no new recording; latest IPv6 recording remains from 15:33. The most recent downloaded APK is still the old SRT-only build. No new APK was built.
- Added the current stream status/error message to the control panel so START failures and SIM/network waiting states are visible instead of only changing the small camera overlay state.

- Reviewed the app, build workflow, relevant sources, and the ten latest commits. Repository head was `1207349` (`Apply all-in-one stability PiP and live quality update`).
- Added `.github/copilot-instructions.md` to capture the Phone → Nano → Twitch target architecture, current implementation, key files, observed host services/ports, APK workflow, and the `jetson` command rule.
- Android status at the initial baseline review, before the SIM-routing fix above: RootEncoder sent one SRT stream and the cellular request did not bind it to a network. `BondingConfig` is only configuration; the app has no SRTLA bonding sender or RIST sender.
- Nano status observed: SRT input on UDP `10000`; custom multipath SRT receiver on UDP `10010/10011`; IPv6 SRT input on UDP `10020` forwarded locally to `10021`; RIST input on UDP `11000` outputting locally to UDP `11001`. Existing SRT paths record and publish HLS. No downstream process on `11001` or Twitch forwarding path was verified.
- Observed Nano management/monitoring listeners: nginx TCP `80`, recordings manager TCP `8081`, and telemetry API TCP `8082`. Installed tools include `srt-live-transmit`, `srt-test-mpbond-bonding`, `ristreceiver`, `ristsender`, FFmpeg, and nginx; `srtla_rec`, SLS, and MediaMTX were not found.
- APK build workflow: `.github/workflows/build.yml` runs tests and `assembleDebug`, then uploads `BIG-IRL-APP-V2-debug-apk` for sideloading.
- Build check attempted: this container has no Java, Gradle, or Android SDK, so it cannot produce an APK locally. Use the repository's GitHub Actions build runner for APK validation.
- The user chose one APK with an in-app transport selector for the eventual A/B test. No transport implementation has started.
- The user clarified: build a new APK before testing; do not use the installed app for the next test. The requested test profile is 1080p60.
- Feasibility review found a naming mismatch to resolve: the Nano's bonded listener runs the custom `srt-test-mpbond-bonding` SRT broadcast-group binary; `srtla_rec` was not found. It is not yet verified to be the standard SRTLA protocol the user wants to compare with RIST.
- Created local branch `feature/srtla-rist-ab-test`. Further review confirms RootEncoder 2.8.2 exposes SRT and UDP clients, while a SRTLA/RIST app path requires additional transport integration. The SRTLA sender project is Rust and has an Android socket-binding callback; librist exposes native C transport hooks. These are feasibility findings, not integrated app code.
- The new APK cannot be built in this container because Java, Gradle, and the Android SDK are missing; the project GitHub Actions build runner is the available build path.
- Checked GitHub Actions: run #52 succeeded for latest `main` commit `1207349` and produced `BIG-IRL-APP-V2-debug-apk`. That APK includes the existing 1080p60 profile, but is still the SRT-only app, not the planned SRTLA/RIST build.
- Twitch's developer documentation confirms Twitch ingest is RTMP and requires a stream key. The suitable target design is phone transport (SRTLA/RIST) to Nano, then a Nano-side RTMP relay using stream copy where compatible. The current Nano only records/HLS-monitors its SRT input; no Twitch relay is configured. Keep the stream key on the Nano, not in chat or source.
- The user reports testing Wi-Fi and SIM separately using `srt://[2a0e:cb01:e9:cf00:4ab0:2dff:fe2f:610e]:10020/live`. Current host inspection confirms that global IPv6 address is assigned to `eth0`, the IPv6 SRT receiver is active on UDP `10020`, and its FFmpeg pipeline forwards locally to UDP `10021`.
- `ffprobe` on the prior IPv6 recording `bigirl-ipv6-2026-11-21_01-34-16.ts` found H.264 High, 1920x1080, 60000/1001 fps, AAC-LC stereo at 48 kHz, and ~5.90 Mbps overall for 98.78 seconds. This confirms a good 1080p60-class single-link SRT stream reached the Nano. It does not prove simultaneous Wi-Fi+cellular bonding or Twitch delivery.
- Prior-chat context confirms the user connected from Termius using `StreamBox Home`; the Nano identified itself as `streambox`, with home address `192.168.1.27` and Tailscale address `100.68.249.56`. The prior chat proposed a first single-link test to `srt://192.168.1.27:10000/live` at 720p30, but did not include that test's result.
- Read-only Nano check at 14:59 UTC: `bigirl-receiver.service` was active and UDP `10000`, `10010`, and `10011` were listening. No receiver log entries from the last 30 minutes or current main HLS files were present; no live stream was confirmed.
- No Android implementation or Nano configuration/service was changed during this inspection. The host checks were read-only.
- A clean SRTLA-vs-RIST test still needs both phone senders, equivalent Nano receive/forward paths, a Twitch forwarding stage, and comparable transport/stream metrics.

## Future work

For each project task, add a dated entry describing repository changes, Nano host changes (if any), build/test outcomes, and remaining work. For Nano commands, use the `jetson` wrapper and distinguish observed runtime state from committed project configuration.
