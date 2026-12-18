# Fast Android → Mac transfer across networks

Research checked November 17, 2026. This is an exploration of an optional internet mode, not an implementation or a change to the current local-only release. No device benchmarks were performed. The product name is left unchanged pending a separate naming decision.

## Recommendation

Keep LAN transfer. For devices on different networks, prototype an **end-to-end encrypted streaming relay**, then compare it with **direct internet transfer plus relay fallback**. Establish connectivity while the Android share preview is open; authorize content transmission only on the deliberate send. Use temporary encrypted cloud storage for delivery while the Mac is unavailable, if that behavior is wanted.

The important distinction is streaming versus waiting for a complete stored object. Both can use a private server, but streaming lets the Mac receive bytes as the phone uploads. A direct internet connection can also cross cities or countries: peer-to-peer does not mean Bluetooth range. Direct connectivity needs rendezvous and NAT traversal, and some networks require a relay. These are architecture recommendations, not measured rankings. [WebRTC connection guide](https://webrtc.org/getting-started/peer-connections), [Tailscale connection types](https://tailscale.com/docs/reference/connection-types), [Dropbox streaming case study](https://dropbox.tech/infrastructure/streaming-file-synchronization)

## How long would cloud transfer take?

There is no defensible universal number. File size, sustained phone upload, Mac download, region/routing, warm versus cold connections, notification mechanism, and receiver availability all matter. Download speed alone is insufficient.

For a complete-object upload followed by download:

`T ≈ setup + (8 × S / U) + storage/control delay + (8 × S / D) + verification/display`

For direct transfer or a streaming relay:

`T ≈ setup/control delay + (8 × S / B) + verification/display`

Here S is decimal MB, U and D are sustained application payload Mbps on the two cloud legs, and B is the sustained end-to-end bottleneck Mbps. For a relay, B includes its ingress, forwarding and egress limits as well as both devices. These are simplified models: congestion ramp-up, buffering, packet loss and competing traffic can make actual times longer. Streaming overlaps the two legs; it does not eliminate either leg's network traffic.

### Illustrative calculations, not benchmarks

Assume both apps are awake, paired and connected, the server route is nearby, there is no loss/retry, and payload speeds are sustained. Assume an additional **0.2–0.5 seconds** for control/path overhead on a ready streaming route, and **0.4–0.8 seconds** for a ready upload/store/notify/download route. These overhead ranges are chosen modeling assumptions, not published end-to-end measurements or service guarantees. The storage model uses an explicit immediate control message after successful upload, not bucket events or periodic polling.

| Content | Phone upload / Mac download | Upload complete, then cloud download | Streaming relay |
| --- | --- | --- | --- |
| 3 MB screenshot | 20 / 100 Mbps | about 1.8–2.2 s | about 1.4–1.7 s |
| 3 MB screenshot | 100 / 100 Mbps | about 0.9–1.3 s | about 0.4–0.7 s |
| 10 MB image/file | 20 / 100 Mbps | about 5.2–5.6 s | about 4.2–4.5 s |
| 10 MB image/file | 100 / 100 Mbps | about 2.0–2.4 s | about 1.0–1.3 s |

These stop at arrival of all original bytes; source preparation and Mac integrity verification/rendering are additional. A ready direct internet route with the same B has the same simplified streaming payload calculation, but different setup, routing and overhead. Neither path universally beats the other.

For a 64 KB preview at 20 Mbps upload, the upload payload is only about **26 ms**; using the streaming assumption above gives approximately **0.23–0.53 seconds** before local rendering. A 1 KB text payload is effectively dominated by control latency, not bandwidth. A maximum-size 512 KiB preview, which the current protocol permits, takes roughly **210 ms** of upload payload time at 20 Mbps. Favor small thumbnails for early arrival while retaining an unchanged original.

At only 5 Mbps upload, a 3 MB file needs **4.8 seconds just to leave the phone**. No cloud provider or transport removes that limit without changing the bytes. Conversely, at 100 Mbps both legs, subsecond streaming delivery of a small screenshot is plausible enough to test. None of these calculations establishes a production p95.

## What the articles and case studies establish

### AWS: storage latency and notification latency are separate

AWS describes roughly 100–200 ms small-object/first-byte latency for relevant S3 applications. That is not Android-to-Mac delivery time and does not include moving a multi-megabyte screenshot over cellular. Its lower-latency storage classes also do not remove device-to-cloud network distance. [S3 performance guidance](https://docs.aws.amazon.com/AmazonS3/latest/userguide/optimizing-performance.md), [S3 storage classes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/Welcome.md)

More consequential for this app: S3 bucket notifications normally arrive in seconds and can take a minute or longer. They also permit duplicate delivery. A design that waits for such an event before waking the Mac can feel slow despite fast storage. Instead, after confirmed upload, send an authenticated control message over the Mac's existing connection and reconcile missed messages on reconnect. S3's strong read-after-write consistency supports fetching after the acknowledged write. A polling interval P introduces roughly P/2 average detection wait under a uniform-arrival assumption. [S3 event notifications](https://docs.aws.amazon.com/AmazonS3/latest/userguide/EventNotifications.html), [S3 consistency](https://docs.aws.amazon.com/AmazonS3/latest/userguide/Welcome.md#ConsistencyModel)

### Dropbox: overlap upload and download

Dropbox's 2014 engineering case study measured a 100 MB sync at **64 seconds with streaming versus 89 seconds without**, under its stated historical network setup. It reported approximately 25% improvement in its test and up to 2× improvement as equal-bandwidth legs increasingly overlap. It applied this to large files needing multiple block requests. Those times are not modern screenshot benchmarks; the useful evidence is that pipelining can reduce the sequential upload-then-download wait. [Streaming File Synchronization](https://dropbox.tech/infrastructure/streaming-file-synchronization)

### Tailscale and Blip: direct internet with a relay fallback is practical

Tailscale documents direct and relayed paths; some NAT/firewall combinations prevent direct access. Its DERP implementation picks a home region using latency and carries encrypted packets when direct traversal fails. This supports having a usable relay while direct connectivity is attempted. Blip explicitly describes local/internet direct connections with an encrypted relay when needed, and offers Android and Mac clients. Neither source establishes Flix timing or a guaranteed direct-success rate. [Tailscale connection types](https://tailscale.com/docs/reference/connection-types), [DERP source notes](https://raw.githubusercontent.com/tailscale/tailscale/main/derp/README.md), [Blip security](https://www.blip.net/security)

### Nothing Warp: the personal-cloud idea has a close precedent

Nothing's first-party announcement describes an Android share target plus desktop Chromium extension using the user's private Google Drive for files, copied text, links and images. That validates the workflow as an existing product approach. The announcement provides no controlled latency measurements, so it does not establish that Drive is the fastest transport. This is an architecture precedent, not a verified installation or availability recommendation. [Nothing Warp announcement](https://nothing.community/d/55831-introducing-nothing-warp)

## Options worth considering

| Option | Same LAN required? | Main benefit | Main limitation | Judgment for Flix |
| --- | --- | --- | --- | --- |
| Current pinned HTTPS over LAN | Yes, or another reachable private network | No internet payload hop | Local discovery/reachability | Preserve as the local choice |
| Complete-object private cloud storage | No | Phone and Mac need not be online together | Sequential payload legs plus notification/auth delays | Useful temporary offline queue |
| E2EE streaming regional relay over outbound connections | No | Starts delivery during upload; avoids inbound Mac setup | Server bandwidth/cost and route quality | First internet prototype |
| WebRTC reliable data channels + ICE/STUN/TURN | No | Integrated direct-path attempts and relay fallback | Native dependency, signaling, setup and chunk/backpressure work | Strong candidate for comparison |
| QUIC peer stack with traversal/relay | No | Streams and network migration capabilities | Binding/packaging maturity; raw QUIC alone lacks rendezvous | Evaluate against WebRTC; not an automatic win |
| Tailscale overlay / Taildrop | No | Existing encrypted cross-network transport | Additional app/account/VPN setup; discovery/UI integration | Useful personal test and baseline |
| Android hotspot + Mac joins | No shared router; nearby devices | Creates a local network without venue Wi-Fi | Manual network change, power use, phone-specific discovery/reachability | Useful nearby fallback; test current Flix before claiming compatibility |

Transport sources: [current protocol](receiver-protocol.md), [WebRTC](https://webrtc.org/getting-started/peer-connections), [QUIC RFC](https://datatracker.ietf.org/doc/html/rfc9000), [Taildrop](https://tailscale.com/docs/features/taildrop?tab=android), [Android hotspot help](https://support.google.com/android/answer/9059108?hl=en). See [transport source notes](internet-transport-source-notes.md) for native-library and platform details.

Two newer nearby options deserve awareness but do not remove the remote-transfer need. Google's current Quick Share documentation supports sending to Mac AirDrop on selected Android phones. It also describes an encrypted internet QR/web-download route with files available for 24 hours on Google servers. These are useful comparison workflows, but their system acceptance/browser steps do not provide Flix's custom flick-to-arrival experience. Apple DTS states that macOS currently lacks working Wi-Fi Aware support despite its SDK appearance, so an Android/macOS Wi-Fi Aware implementation is not a sound immediate dependency. [Quick Share help](https://support.google.com/android/answer/9286773?hl=en), [Apple DTS](https://developer.apple.com/forums/thread/827887)

Bluetooth remains a nearby option rather than a solution to the different-location requirement. WebTransport is a browser/server transport, not a standalone NAT-traversal solution. A CDN cache is mainly useful after content is cached; a new one-recipient screenshot has little reuse, so a CDN label is not itself a reason to expect faster delivery. Measure any managed backbone/acceleration advantage separately. [WebTransport specification](https://www.w3.org/TR/webtransport/), [Cloudflare CDN performance explanation](https://www.cloudflare.com/learning/cdn/cdn-performance/)

## Fit with the existing app

The checkout already separates offers, previews, originals and verified Ready; it preserves transfer UUIDs across retries. That is a good basis for an internet mode. However, it uses HTTP/1.1 with one request per connection and explicit `Connection: close`, and the send path re-offers before commit/preview/original. Repeating discovery, requests and secure handshakes is much more expensive on a WAN than a LAN. Simply putting the current endpoint behind a tunnel would establish a useful baseline, not a latency-optimized design. [Receiver protocol](receiver-protocol.md), [Android Receiver](../android/app/src/main/java/com/flix/sender/Receiver.kt), [SenderModel](../android/app/src/main/java/com/flix/sender/SenderModel.kt), [Mac HTTP receiver](../Sources/Flix/ReceiverHTTP.swift)

Prototype behavior:

1. Keep the current locally approved device identity. Add authenticated internet rendezvous and revocation; internet discovery must not trust a display name or relay-supplied identity alone.
2. While the share preview is open, reconnect, check Mac readiness, and prepare local originals/thumbnails/hashes. Do not upload content before the deliberate send. Maintain the Mac connection while the app is running; do not assume an Android background socket stays warm indefinitely.
3. On send, prioritize a small preview or small text message, then stream original bytes with bounded buffering. Reuse a live authenticated connection and minimize sequential control exchanges. Reserve the original path's bandwidth so previews do not starve it.
4. Authenticate encryption at the devices so the relay cannot read content. TLS to a server alone is insufficient. Keep the same UUID across route changes and retries, with receiver acknowledgements and persisted duplicate suppression. Verify unchanged originals before Copy/Save/drag becomes Ready.
5. If delivery while the Mac is asleep/offline is desired, store ciphertext with a bounded retention period and an expiry-aware cleanup process. Show Queued separately from Delivered and Ready. Temporary remote buffering changes the current local-only product policy and should be a deliberate future feature decision; durable export still requires user action.

Android Doze can suspend background network access. An awake Mac on the internet is also different from a sleeping Mac with the lid closed; physical delivery/display must wait until its process and network are available. Design reconnect/queue states explicitly. [Android Doze documentation](https://developer.android.com/training/monitoring-device-state/doze-standby), [current recovery behavior](../README.md)

## How to choose using measurements

First build a small experimental relay transport and a direct-with-fallback candidate using the same byte payloads, preview policy and transfer IDs. Compare against current LAN and an explicitly driven object-storage path; do not compare a warm streaming path with a cold storage path without labeling it.

Measure share-open→send-ready, flick→first preview, flick→verified original, and flick→sender delivery acknowledgement. Track p50/p95/p99, failures, duplicates, throughput, path choice, setup stages, and energy/data use. Separate cold starts, active sessions, and reconnect-after-idle. Use monotonic timing per device; cross-device event correlation needs clock-offset estimation or an external recording, not subtraction of unsynchronized wall clocks.

Test 1 KB text, 64 KB previews, 1/3/10 MB originals, and a large video. Include cellular→home Wi-Fi, cellular→office Wi-Fi, different carriers, IPv6, CGNAT, UDP blocked, VPNs, Wi-Fi↔cellular handoff, Android background/lock and Mac sleep/wake. Select an initial region based on measured routes from both devices; if both are in India, compare Indian regions rather than assuming a US default. Provider selection needs these data, not theoretical protocol latency.

An initial **experimental target**, not a finding, is p95 flick-to-preview below 500 ms on a prepared nearby internet route. Set original-ready targets per file size and sustained bandwidth. A screenshot that visibly lands quickly while showing honest original progress can retain the flick's feel without pretending the full file has arrived.
