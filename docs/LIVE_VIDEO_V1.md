# Live video v1 wire protocol

This document defines live video streaming over the bitchat mesh. It follows
the shape of [live voice v1](LIVE_VOICE_V1.md): live packets are ephemeral and
best-effort, and when the recording is small enough the sender follows the
stream with an ordinary, reliable video file that replaces the viewers' live
copy.

All multi-byte integers use network byte order (big-endian).

## Design summary

- **Codecs.** Video is HEVC (H.265) where the sender has a hardware encoder,
  otherwise H.264; both travel in Annex B. Every keyframe carries its
  parameter sets in-band, so any keyframe can start decoding. Sound is Opus
  at 16 kHz mono, sent only while there is something to hear, with raw
  AAC-LC as the fallback for senders without an Opus encoder.
- **Loss resilience.** Media units are aggregated (small) or fragmented
  (large) into self-describing shards, in the spirit of RTP STAP-A/FU-A. Each
  shard fits one unfragmented BLE packet, so a lost packet damages only the
  units it carried. Consecutive shards form a block protected by systematic
  Reed-Solomon parity. Any `k` of a block's `k + r` packets rebuild it.
- **Error containment.** Every picture names the picture it is predicted
  from. A viewer shows a picture only if that reference was shown, so a lost
  picture that nothing depends on costs one picture, and a lost reference
  holds the last good picture instead of showing corruption.
- **One clock.** The sender states how long a repair can take. The viewer
  shows pictures and plays sound that much (plus a margin) after they were
  captured, both against the same clock, so a repaired packet is never late
  and sound stays with the picture.
- **Viewer reports.** Viewers tell the streamer how long packets queue on the
  way, how many arrive, and whether they need a keyframe. The streamer sets
  its packet rate and bitrate from those reports and sends a keyframe on
  request, so keyframes can be eight seconds apart.

## Type assignments

| Layer | Name | Value | Purpose |
| --- | --- | --- | --- |
| Outer mesh packet | `MessageType.VIDEO_FRAME` | `0x2D` | Signed public-mesh live video packet |
| Noise inner payload | `NoisePayloadType.VIDEO_FRAME` | `0x0A` | Encrypted direct-message live video packet |
| Outer private packet | `MessageType.NOISE_ENCRYPTED` | `0x11` | Existing recipient-directed Noise envelope |

Outer types `0x2A` and `0x2B` are reserved for courier spray ack and decline,
so live video does not use them.

Receivers cap the decoded `VIDEO_FRAME` payload at 4 KiB, the same control
ceiling as `VOICE_FRAME` (see [PACKET_PAYLOAD_LIMITS.md](PACKET_PAYLOAD_LIMITS.md)).
Clients that do not know these values ignore them.

## Transport envelopes

Envelopes, signatures, admission and relay rules are the same as live voice v1,
with `VIDEO_FRAME` substituted:

- **Public mesh.** Version 1 packet, conservative origin TTL 1 (2 hops
  maximum: direct neighbors plus at most one relay hop), Ed25519-signed.
  Media and control packets carry the broadcast recipient. A viewer report
  (`FEEDBACK`) carries the streamer's peer ID as recipient instead. Receivers
  accept a packet only from a known peer with a verified announcement and
  within 30 seconds of their own clock, and reject media that is addressed to
  one peer and reports that are broadcast. Rejected packets are not relayed.
  A report addressed to another peer is relayed if it is well formed and is
  never read. Clients without a video player (Wear OS) still validate the
  packet structure and relay it.
- **Direct message.** `[0x0A][VideoBurstPacket]`, encrypted in a
  recipient-directed `NOISE_ENCRYPTED` packet with conservative origin TTL 1
  (2 hops maximum: direct peer plus at most one relay hop) over an established
  Noise session. Because Noise AEAD already authenticates DM frames, senders
  omit the redundant outer Ed25519 signature and 512-byte BLE padding on live
  media packets. The viewer's reports travel the same way in the other
  direction.
- **Relays.** Same jitter (8–25 ms, applied off the per-peer processing queue),
  never added to gossip sync, and exempt from the `ttl >= 4` always-relay
  bypass so adaptive relay probability applies in dense meshes. Relayed
  `VIDEO_FRAME` packets clamp outgoing TTL to `0` (enforcing the 2-hop maximum
  even if a remote sender originates with a higher TTL). A relay skips
  forwarding a live video packet to neighbors that its mesh graph shows are
  directly connected to the packet's origin, falling back to forwarding if
  pruning would suppress every remaining path.
- **Single public streamer guard.** `MediaCaptureSheet` observes active non-reconnecting
  public streams via `LiveVideoManager.activePublicStreamer` and disables
  starting a second simultaneous public live stream while another peer is live
  on the public mesh (DM live and clip recording remain available).

## `VideoBurstPacket`

```text
+-------------+-------------+-------------+------------------+
| streamID    | sequence    | kind        | body             |
| 8 bytes     | UInt16 BE   | UInt8       | kind-specific    |
+-------------+-------------+-------------+------------------+
```

`streamID` is random per stream. `sequence` increments with every packet of
any kind the streamer sends (starting at 0) and is used for loss statistics
and duplicate suppression. Reports count separately per viewer. A whole
packet is at most **352 bytes**. That keeps a Noise-wrapped, signed packet
with up to four source-route hops below the 512-byte BLE fragmentation
threshold. Receivers reject larger packets.

### START (`kind = 0x01`)

```text
[version: UInt8 = 1][videoCodec: UInt8][width: UInt16][height: UInt16]
[fps: UInt8][bitrateKbps: UInt16][audioCodec: UInt8][repairWindowMs: UInt16]
```

| Field | Values |
| --- | --- |
| `videoCodec` | `0x01` H.264 Annex B, `0x02` HEVC Annex B |
| `audioCodec` | `0x00` none, `0x01` raw AAC-LC 16 kHz mono, `0x02` Opus 16 kHz mono |
| `width`, `height` | even, 16…1920 |
| `fps` | 1…60 |
| `repairWindowMs` | 0…5000 |

`repairWindowMs` is the longest time between a source shard leaving the
sender and the last parity packet that can rebuild it. A viewer holds
pictures and sound back by this much plus 250 ms.

START is sent at sequence 0 and repeated immediately before every keyframe's
block, so a viewer who joins mid-stream configures itself at its first
keyframe. A START with different parameters reconfigures the decoder. A
packet with an unknown version, codec or an out-of-range field is rejected.

### DATA (`kind = 0x00`)

```text
[block: UInt16][index: UInt8][entries region]
```

`index` is the shard's position (0-based, below 32) among the source shards
of `block`. The entries region holds one or more entries:

```text
[flags: UInt8][unitSeq: UInt16][ptsMs: UInt32][fragIndex: UInt8]
[fragCount: UInt8][length: UInt16][bytes: length]
```

`flags`:

| Bits | Name | Meaning |
| --- | --- | --- |
| 0–1 | track | `0` video, `1` audio |
| 2 | keyframe | video only; decodable without any other picture |
| 3 | discardable | video only; no other picture is predicted from this one |
| 4–6 | referenceBack | video only; see below |
| 7 | reserved | must be 0 |

- `referenceBack` is 0 for keyframes and audio. For every other picture it is
  1…7 and names the picture this one is predicted from: the unit with
  `unitSeq − referenceBack`. A sender that withholds a picture it could not
  send must not let a later picture name it; if it has no usable reference
  within 7 units it sends a keyframe.
- An entry with the reserved bit set, an audio entry with the keyframe or
  discardable bit or a reference, a keyframe with a reference or the
  discardable bit, or any other picture without a reference is invalid, and
  the whole packet is rejected.
- `unitSeq`: per-track unit counter, starting at 0 and wrapping at 2^16.
- `ptsMs`: capture time from the start of the stream.
- `fragIndex < fragCount ≤ 255`; `length ≥ 1`.

A video unit is one access unit in Annex B. Keyframes carry their parameter
sets (H.264: SPS, PPS; HEVC: VPS, SPS, PPS). The entries region is at most
332 bytes.

An audio unit depends on `audioCodec`:

- **AAC** (`0x01`): one raw AAC-LC access unit, covering 64 ms.
- **Opus** (`0x02`): one to six Opus packets of 20 ms each, every one behind
  its length: `[length: UInt8 ≥ 1][packet]`, repeated. A unit therefore
  covers 20…120 ms starting at `ptsMs`. The Opus stream is mono, 16 kHz
  input, with no pre-skip signalled; decoders use the standard 48 kHz Opus
  header with zero pre-skip.

A sender may leave sound out while there is nothing to hear. `unitSeq` then
simply continues with the next unit sent; the gap shows only in `ptsMs`, and
the viewer plays silence for it.

### PARITY (`kind = 0x03`)

```text
[block: UInt16][parityIndex: UInt8][k: UInt8][r: UInt8][symbolLen: UInt16][symbol]
```

The FEC symbol of source shard `i` is `[regionLength: UInt16][entries region]`,
zero-padded to `symbolLen`, which is 2 plus the longest region in the block.
Parity row `j` is computed over GF(2^8) with field polynomial `0x11D`:

```text
parity_j = Σ_i  inv(i XOR (k + j)) · symbol_i      for 0 ≤ i < k, 0 ≤ j < r
```

That is a Cauchy generator, so the code is MDS. Bounds are
`1 ≤ k ≤ 32`, `1 ≤ r ≤ 16`, and `symbolLen ≤ 334`. Blocks follow one another;
a block is closed when it reaches the sender's shard limit, when its time
window passes, or just before a keyframe, and its parity follows at once.
The time from a block's first shard to its last parity packet must stay
within the `repairWindowMs` the sender announced.

### END (`kind = 0x02`)

```text
[durationMs: UInt32][videoUnits: UInt16][audioUnits: UInt16][packets: UInt16]
```

These are the unit totals per track and the total packets sent before END.
Receivers finish once both tracks have released or skipped up to the totals.
Senders emit END three times (consecutive sequence numbers, same body), so a
single lost END cannot leave viewers waiting. Receivers ignore the copies.

### CANCELED (`kind = 0x04`)

No body. Receivers discard the stream (including any silence-closed replay),
remove its bubble, and retain a bounded terminal record so late out-of-order
media packets cannot recreate it.

### FEEDBACK (`kind = 0x05`)

Sent by a viewer to the streamer, never by the streamer.

```text
[flags: UInt8][queueDelayMs: UInt16][received: UInt16][expected: UInt16]
```

- `flags`: bit 0 set when the viewer cannot show pictures until it gets a
  keyframe. Any other bit set is invalid.
- `queueDelayMs`: how much longer the latest packets took to arrive than the
  fastest packets the viewer has seen from this stream. It measures queues on
  the way, not distance, and needs no shared clock: the viewer subtracts the
  outer packet timestamp from each packet's arrival time, takes the smallest
  such value among the packets of the last 300 ms, and reports how far that
  is above the smallest value of the last 30–60 seconds. Saturates at 65535.
- `received`, `expected`: packets of the stream that arrived since the
  viewer's last report, and how many the stream's `sequence` numbers say were
  sent in that time. `received ≤ expected`.
- `streamID` is the stream reported on. `sequence` counts the viewer's own
  reports for that stream from 0.

A report never creates a stream at its receiver. A streamer ignores reports
for streams it is not sending, reports for a private stream from anyone but
its viewer, and private reports for a public stream. A public streamer
accepts reports from any verified peer, because it cannot know who watches;
reports can therefore only lower its rate to the floor and ask for keyframes
at the limited rate below, never raise anything above the preset.

## Receiver behavior (Android)

- Source shards are parsed when they arrive. Parity rebuilds missing shards as
  soon as `k` symbols of a block are present.
- **Playout clock.** The first fragment of each unit that arrived on its own
  (not rebuilt) gives one observation of capture time against arrival time.
  The clock keeps the smallest offset of the last 4–8 seconds, so it follows
  the fastest packets and ignores queued ones. A unit captured at `ptsMs` is
  due `repairWindowMs + 250 ms` after that offset says it was captured
  (900 ms until a START has been seen). Pictures and sound use the same
  clock.
- **Order and gaps.** Units are released per track in `unitSeq` order. A
  missing unit is waited for until the next unit that is ready comes within
  40 ms of being due, and no longer: by then every repair that could have
  rebuilt it has arrived.
- **References.** A picture is released only if it is a keyframe or the
  picture it names was released. The viewer asks for a keyframe when a
  picture had to be withheld, and when it joins a stream without one.
- **Pictures.** Each decoded picture is held until it is due and then shown.
  With a UI `Surface` (`TextureView`) attached, `MediaCodec` renders directly
  to it. Headless streams sample luma directly from the Y plane without CPU
  RGB conversion.
- **Sound.** Units are decoded when they arrive and played by the clock,
  allowing for what is still in the speaker's buffer: silence fills gaps and
  suppressed stretches, and playback is realigned when it drifts more than
  80 ms from the clock.
- **Reports.** While it watches, a viewer sends FEEDBACK once a second. On a
  public stream with nothing to report (no keyframe needed, at least 95 % of
  packets arriving, queue delay under 120 ms) it sends one every two seconds.
  The moment it starts to need a keyframe it reports at once, but no sooner
  than 200 ms after its previous report.
- Released units are muxed asynchronously on a dedicated writer thread into a
  local MP4 (`video_<streamID>_…mp4`), with the sound re-encoded as AAC. This
  is the viewer's copy if no final file arrives. Its sound track has no holes,
  because many players would skip the pictures across one: silent AAC frames
  stand for sound that was suppressed, was lost, started late or ended early.
  `ptsMs` is the sender's word, so a recording is filled no further than the
  time that went by at the viewer since it began, plus 30 s.
- Resource bounds: 4 concurrent streams, 24 MiB per stream, 96 kB/s per stream
  with a 3 s allowance, 48 tracked blocks, and 192 pending or ready units per
  track. Duplicate packets are dropped via O(1) sliding sequence bitmaps
  (256-packet in `SecurityManager`, 512-packet in `LiveVideoManager`).
- **Dropouts.** A stream that goes quiet for 4 s is shown as reconnecting,
  releases its BLE link boost so normal peer scanning/discovery resumes
  immediately, and stays open to continue (re-acquiring link boost) at the next
  keyframe when packets return. A quiet stream whose END has arrived finishes
  instead. A stream with no END closes after 90 s of silence. If packets for
  that stream ID arrive later, the same chat bubble goes live again in a new
  recording segment, and the segments are joined into one MP4 when the stream
  finishes. A stream ended by END or CANCELED (or closed for exceeding a bound)
  never reopens.
- **Blocked senders.** Android phones do not play, show or report on live video
  from a sender the user has blocked, on the public mesh or in a direct message,
  and discard the final file that follows. Blocking someone ends their running
  streams. As with live voice, a valid public packet from a blocked sender
  remains eligible for relay, and finalized direct file transfers are still
  acknowledged.

## Sender behavior (Android)

| Preset | Size | fps | Video | Audio | Parity (delta / key) | Repair window |
| --- | --- | --- | --- | --- | --- | --- |
| Low (default) | 144×192 | 8 | 18 kbps | 12 kbps | 0.20 / 0.30 | 800 ms |
| Medium | 240×320 | 15 | 56 kbps | 16 kbps | 0.20 / 0.30 | 650 ms |
| High | 480×640 | 30 | 360 kbps | 24 kbps | 0.15 / 0.25 | 460 ms |

- **Video encoder.** HEVC when the phone has a hardware HEVC encoder that
  accepts the size, otherwise H.264 High, otherwise H.264 Constrained
  Baseline. Software HEVC encoders are not used. The encoder is asked for two
  temporal layers, so every other picture is one nothing depends on; those
  are marked discardable and are the first thing dropped when the sender
  falls behind. Whether a picture is discardable is read from the bitstream
  (H.264 `nal_ref_idc == 0`; HEVC temporal ID above 0), so an encoder that
  ignores the request simply produces none.
- **Keyframes.** One every 8 seconds, plus one when a viewer asks, at most
  one per 1.5 seconds. A sender that could not send a picture others depend
  on withholds every later picture until its next keyframe, which it requests
  from its encoder at once.
- **Pictures.** Frames are chosen by the camera's own timestamps, so a 30 fps
  camera feeding an 8, 15 or 30 fps stream gives evenly spaced pictures.
  Downscaling averages the source pixels each output pixel covers.
- **Sound.** Opus at the preset's audio bitrate on Android 10 and later, three
  20 ms packets per unit; AAC-LC otherwise. Sound below the speech threshold
  (an adaptive noise floor) is not sent. The first half second of a stream
  always goes out, and sound continues for 400 ms after speech stops. The sender's own recording keeps the whole
  sound track as AAC.
- **Parity.** `r = ceil(k · ratio)`, at least 1, and at least 2 from `k = 6`
  up so two packets lost in a row are repaired. One block is open at a time.
  When a viewer reports that 2 % or more of the packets went missing while no
  queue stands (queue delay under 300 ms), the ratio is multiplied by
  `1 + 15 · loss`, up to 2.5 times: at once when loss appears, and back down
  by a quarter every 3 seconds once it stops.
- **Pacing and rate control.** The sender starts at the route's packet
  budget: 24 packets/s over BLE 1M PHY (48 over BLE 2M PHY, shared between
  direct broadcast peers down to a 6 packets/s floor), or 300 over Wi-Fi
  Aware. Viewer reports then move it:
  - With fresh reports (no older than 3.5 s) showing at most 60 ms queue
    delay, and the stream actually using at least 70 % of its packet rate,
    the rate rises by about 8 % a second, up to four times the starting
    budget.
  - A queue delay of 300 ms or more, from any viewer, cuts the rate once a
    second unless the delay is already falling. The packet rate drops to 85 %
    of the rate at which that viewer received packets, because that is what
    the path carried while its queue stood; never to less than half in one
    step, and never above 80 % of the previous rate. The video bitrate
    follows.
  - From 1.2 s the sender stops sending pictures until the queue has drained,
    then restarts with a keyframe; sound continues.
  - Without reports the rate returns to the starting budget.

  The video bitrate never exceeds what the packet rate can carry after sound
  and parity. The sender's own queues (its pacing queue and the busiest link
  queue) drive the same controller, so a sender with no viewer reports still
  backs off.
- **Under pressure**, in this order: delta parity is shed, discardable
  pictures are dropped, the capture frame rate steps down, the bitrate
  drops, pictures stop. Media that waited longer than 1.2 s in the pacing
  queue, or 1.5 s in a BLE link queue, is dropped; control packets
  (`START`/`END`/`CANCELED`) never are.
- **Link usage and queue priority.** Live packets prefer Wi-Fi Aware when
  ready, skip 512-byte BLE padding, and go to each BLE neighbor once. Where a
  neighbor is reachable both ways, the notification (GATT server) link is
  used, because it carries several packets per connection event; the GATT
  client link is used when the neighbor is not subscribed, or when it has
  observed a direct announcement more than 30 s more recently. Per BLE link,
  live media is capped at 32 queued sends (out of 256). When that cap is hit
  the oldest waiting packet of the lowest class is given up for the new one:
  parity before media, and control never. Non-live traffic (chat, Noise
  handshakes, announcements, control) is inserted ahead of queued live
  packets behind the single in-flight GATT operation so messaging never
  starves during a stream.
- **Link boost.** While a stream is active, the links that carry it request
  high connection priority and BLE 2M PHY: the viewer's link for a private
  stream, the streamer's link for a viewer, every link for a public
  streamer. Other links are set back to balanced priority so they do not
  take radio time from the stream. The request is repeated after 1 s, 3 s
  and then every 10 s, because controllers sometimes refuse or drop it.
  Active BLE scanning and new connections are paused while connected links
  carry live media.

- **Capture surface.** The composer's "+" opens one tray and camera
  (`MediaCaptureSheet`) for photos and video. Tapping the shutter takes a
  photo; holding it records video (slide to the lock to continue hands-free),
  or VIDEO mode toggles on tap. Video is recorded as a clip unless the user
  switched the live broadcast on in VIDEO mode, or opened the camera with
  "Go live"; it then streams while a live target exists. A held shutter in
  PHOTO mode never streams. Photos and clips are reviewed before they are
  kept, and either end of a clip can be cut. The lens can flip mid-stream: the
  encoder rescales whatever geometry and rotation the new lens delivers, so the
  wire format is unchanged. Front-lens frames are streamed unmirrored; only the
  sender's own preview (and captured selfie photos) are mirrored.
  Its look is described under "Tray, camera and video" in
  `docs/soft-paper-design.md`.
- **Where video is offered.** Video, live or as a file, travels over the mesh
  only. The internet media format carries photos and voice notes, so in private
  groups and for contacts who are not on the mesh the tray and camera offer
  photos only, and a video is never sent there by another route.
- **Destination.** A photo, clip or stream goes to the conversation the tray was
  opened in, even if another one is on screen by the time it is ready. The top
  of the camera names it. The recording of a stream is sent when it stops, as its
  viewers have seen it. Photos and clips wait above the message field until the
  user sends them, whether they come from the camera or the gallery; videos from
  the gallery are transcoded first.

### Final file

The sender muxes the same encoded pictures, with the sound as AAC, into
`video_<streamID>.mp4` (the stream ID as 16 lowercase hex characters). If the
file fits one mesh file transfer (at most 100 KiB, because file transfers are
limited to 256 fragments), it is sent as an ordinary `video/mp4` file, and
receivers replace their live bubble with it, exactly as finalized voice notes
do. Longer streams are not resent: viewers keep their reconstruction, and the
sender shows its own recording locally.

Recorded clips and gallery videos are sent as ordinary `video/mp4` files named
`clip_*.mp4`, never `video_<16 hex>.mp4`. They are H.264 Constrained Baseline
with AAC, so every player opens them, and are transcoded to fit 100 KiB: the
bitrate comes from the duration, the source is trimmed to 60 s, the aspect
ratio is kept in 16-pixel blocks, and audio is dropped below about 30 kbps.

## Golden vectors

For stream ID `01 02 03 04 05 06 07 08`:

```text
# START, seq 0: H.264, 144x192, 8 fps, 24 kbps, Opus, repair window 800 ms
01 02 03 04 05 06 07 08 00 00 01 01 01 00 90 00 C0 08 00 18 02 03 20

# START, seq 0: HEVC, 480x640, 30 fps, 360 kbps, AAC, repair window 480 ms
01 02 03 04 05 06 07 08 00 00 01 01 02 01 E0 02 80 1E 01 68 01 01 E0

# DATA, seq 5, block 2, shard 0: one video keyframe entry, unit 1, pts 64, bytes DE AD BE
01 02 03 04 05 06 07 08 00 05 00 00 02 00 04 00 01 00 00 00 40 00 01 00 03 DE AD BE

# DATA, seq 7, block 2, shard 1: picture unit 2 predicted from unit 1, pts 125, bytes CA FE
01 02 03 04 05 06 07 08 00 07 00 00 02 01 10 00 02 00 00 00 7D 00 01 00 02 CA FE

# DATA, seq 8, block 2, shard 2: discardable picture unit 3 predicted from unit 1, pts 250, byte 7F
01 02 03 04 05 06 07 08 00 08 00 00 02 02 28 00 03 00 00 00 FA 00 01 00 01 7F

# PARITY, seq 6, block 2, row 0 of k=1 r=1, symbol AA BB CC
01 02 03 04 05 06 07 08 00 06 03 00 02 00 01 01 00 03 AA BB CC

# END, seq 42: 2688 ms, 16 video units, 41 audio units, 42 packets
01 02 03 04 05 06 07 08 00 2A 02 00 00 0A 80 00 10 00 29 00 2A

# CANCELED, seq 3
01 02 03 04 05 06 07 08 00 03 04

# FEEDBACK, seq 4: keyframe needed, queue delay 420 ms, 37 of 40 packets arrived
01 02 03 04 05 06 07 08 00 04 05 01 01 A4 00 25 00 28

# Opus audio unit (entry bytes): packets 0A 0B 0C and 0D 0E
03 0A 0B 0C 02 0D 0E
```

The executable vectors are `VideoBurstPacketTest.goldenVectorsMatchSpecification`.

### Reed-Solomon parity vector

For `k = 3`, `r = 2`, field polynomial `0x11D`, `coefficient(i, j) = inv(i XOR (k + j))`:

```text
source 0  00 01 02 03 04 05 06 07
source 1  80 40 20 10 08 04 02 01
source 2  ff de ad be ef 00 1d c3
parity 0  bf 0a 48 b7 1c 01 1e bb   # coefficients 244, 142, 1
parity 1  dd d0 9f 5e 07 e0 57 c1   # coefficients 71, 167, 122
```

The executable vector is `ReedSolomonErasureTest.pinnedParityVectorMatchesSpecification`.

## Implementation references

- `core/mesh/src/main/java/com/bitchat/android/features/video/VideoBurstPacket.kt`: wire format (shared by `:app` and `:wear` via `:core:mesh`)
- `.../features/video/ReedSolomonErasure.kt`: GF(2^8) Cauchy erasure code
- `.../features/video/VideoStreamPacketizer.kt`, `VideoStreamAssembler.kt`: sender and receiver state machines
- `.../features/video/LivePlayoutClock.kt`: playout clock and queue delay estimate
- `.../features/video/LiveVideoCapture.kt`, `LiveVideoCongestionController.kt`: capture, pacing, rate control
- `.../features/video/LiveVideoCodecs.kt`, `LiveVideoBitstream.kt`, `LiveAudioCodecs.kt`: encoders, bitstream inspection, Opus and the silence gate
- `.../features/video/LiveVideoManager.kt`, `LiveVideoDecoder.kt`, `LiveAudioPlayout.kt`: receive, decode, playout, reports, reconstruction
- `.../features/video/VideoTranscoder.kt`: clip and gallery transcoding, and cutting clips
- `core/mesh/src/main/java/com/bitchat/android/mesh/LiveMediaLinkBoost.kt`, `BluetoothPacketBroadcaster.kt`: link boost, link choice and queue priority
- `app/src/test/java/com/bitchat/android/features/video/`: wire, FEC, loss-simulation, playout and rate-control tests
