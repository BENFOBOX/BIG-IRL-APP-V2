# BIG IRL APP V2

Clean SRT-first Android contribution sender for the Find X9 Pro and the Jetson Nano StreamBox.

## Current app

1. Camera and microphone are owned by an Android foreground service.
2. One H.264/AAC encoder pipeline supports Single SRT, SRT redundancy, SRTLA bonding, single-path RIST, and RIST Main multipath. The saved default profile is 1080p60 at 8 Mbps video.
3. Single SRT uses the StreamBox public IPv6 listener on UDP `10020`; the app requests cellular availability and leaves routing to Android's default network.
4. Native SRT broadcast uses UDP `10010` (Wi-Fi) and `10011` (cellular), with each group socket bound to its Android `Network`. It duplicates packets for redundancy; it does not aggregate bandwidth.
5. SRTLA sends one local SRT stream through the pinned Rust sender and binds its uplinks to Android Wi-Fi and cellular networks. The Nano needs the compatible `srtla_rec` service on UDP `10012`; install the always-on IPv6 listener with `sudo bash streambox/install-srtla-listener.sh <Nano IPv6 address>` (needs the `bigirl-srtla-receiver:experiment` image). Allow inbound UDP `10012` through any host/network firewall.
6. RIST binds each UDP socket to its Android network. Single-path RIST uses SIM; RIST Main binds separate peers to Wi-Fi and SIM and reports each path's status. Use a public/routable receiver address for multipath, not the Tailscale-only address. The default StreamBox RIST destination is UDP `11000`; external reachability and receiver-side merge remain unverified.
7. Switching away from the app must not stop the stream.

CI build and tests passed in Actions run #108, and that APK was installed on the phone. The first RIST Main test failed before sending media: Android denied the per-socket network bind (`Operation not permitted`), so no RIST links came up and the receiver was not reached. Fix and rebuild the Android socket-binding path before retrying; do not infer UDP 11000 reachability from this result. A Single SRT baseline did reach the IPv6 receiver on UDP `10020` and produced a 44-second recording. The repository now includes updates to the recordings-manager and monitor installers to include IPv6 SRT outputs, plus an app link to the recordings manager on TCP `8081`; these changes have not yet been pushed or deployed. The SRTLA receiver install script has not been run, and no Nano configuration has changed. SRTLA status distinguishes the local SRT connection from active receiver links.

## StreamBox test listener

```bash
~/srt/build/srt-live-transmit -ll:info "srt://0.0.0.0:10000?mode=listener" file://con
```

Binary MPEG-TS data may appear in the terminal after connection. For a cleaner later test, relay it to a file or an SRT-enabled FFmpeg build.

## Build

Push the project to GitHub, open **Actions**, run **Build BIG IRL APP V2**, then download the `BIG-IRL-APP-V2-debug-apk` artifact.

## Debug video-source tests

Download a video to the phone, then use **Choose test video** in the debug controls while idle. The app loops that video instead of the camera and mutes microphone audio; **Return to camera** restores the normal source. The selected source is cleared when the streaming service stops. The video restarts when a connection starts or reconnects, so recordings must be aligned by their content before comparing them. The file's own audio is not streamed.

A small CC0 pipeline check is [SampleFiles 1080p60 test video](https://samplefiles.com/video/mp4/sample-1080p-5s-60fps/), a five-second synthetic pattern. Its short loop is not representative of a real IRL scene; use a longer, appropriately licensed movement-rich clip for quality comparisons. Keep bitrate, profile, source and test conditions consistent, and measure receiver output separately. This mode does not itself simulate network faults or calculate VMAF.

The paired debug controller can opt into two independent, bounded recovery experiments:
`--rist-rtt-drop-ms 1000` on `rist_multipath` enables the pinned libRIST sender's
slow-path muting, while `--srtla-latency-ms 2000` on an SRTLA test requests a
2-second SRT recovery window. These are example test values, not proven optimal
settings. Status reports the requested values, not negotiated latency. Omit the
options for the existing behavior; neither alone enables adaptive encoder bitrate.
The RIST receiver and SRTLA receiver must also provide enough recovery buffering.
Measure receiver drops, frame timing, latency and link changes with matched tests
before enabling any setting for normal streaming.

The debug controller's `--adaptive` option is also available for RIST and SRTLA
test modes. It starts conservatively, lowers the video target on sustained
congestion, missing feedback or path loss, and raises it slowly when feedback is
healthy. RIST multipath and SRTLA evaluate each carrying path separately; their
loss metrics differ and must not be directly compared. This controller is an
experiment, not a guarantee of smooth playback, and is not enabled for ordinary
streaming. Manual bitrate changes turn it off. Receiver measurements remain essential.

## V2 resilience update

- Saved SRT endpoint with the correct `/live` stream ID.
- Saved quality profile selector: 720p30, 720p60, 1080p30, 1080p60.
- Automatic SRT reconnect with 0, 0.5, 1, 2 and 5 second backoff.
- Correct IDLE, RECONNECTING and LIVE states.
- Preview reattachment no longer overwrites live bitrate status.

## StreamBox recordings manager

The current Nano recordings manager is available through the authenticated web
proxy at `http://192.168.1.27/recordings/` on the home network, or at
`http://100.68.249.56/recordings/` when the client can reach the Nano through
Tailscale. The manager itself listens on loopback. The repository's older
`streambox/install-recordings-manager.sh` does not match the deployed service;
do not run it over the existing manager without reconciling its differences.
### Bonded receiver integration

Receiver values and the native sender boundary are documented in `BONDING-PATCH-NOTES.md`. The public receiver is `145.40.153.191`, using UDP ports `10010` (Wi-Fi member) and `10011` (cellular member). The current RootEncoder single-link path is not bonded. The app requests cellular availability while streaming but leaves routing to Android's default network; with Wi-Fi off, that should be cellular. A private endpoint such as `192.168.1.27:10000` is only reachable on the home network.

