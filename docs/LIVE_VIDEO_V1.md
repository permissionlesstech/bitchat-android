# Live video v1 wire protocol

This document defines live video streaming over the bitchat mesh. It follows
the shape of [live voice v1](LIVE_VOICE_V1.md): live packets are ephemeral and
best-effort, and when the recording is small enough the sender follows the
stream with an ordinary, reliable video file that replaces the viewers' live
copy.

All multi-byte integers use network byte order (big-endian).

## Design summary

- **Codecs.** Video is H.264 Constrained Baseline in Annex B. Every IDR access
  unit carries its SPS and PPS in-band, so any keyframe can start decoding.
  Audio is optional raw AAC-LC at 16 kHz mono, the same encoding live voice
  uses. These are the hardware codecs every Android device has.
- **Loss resilience.** Media units are aggregated (small) or fragmented
  (large) into self-describing shards, in the spirit of RTP STAP-A/FU-A. Each
  shard fits one unfragmented BLE packet, so a lost packet damages only the
  units it carried. Consecutive shards form a block protected by systematic
  Reed-Solomon parity. Any `k` of a block's `k + r` packets rebuild it, and
  parity costs latency only when something is actually lost.
- **Error containment.** A video unit is released to the decoder only if it
  is a keyframe or if every reference before it arrived. Otherwise the viewer
  holds the last good picture until the next keyframe, rather than showing
  corrupted frames.
- **No feedback channel.** Public streams have many receivers and none of
  them answer. Senders bound latency locally: they pace to a per-route packet
  budget, back the encoder off when their own queue grows, and drop packets
  that are older than a deadline instead of sending them late.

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

- **Public mesh.** Version 1 packet, broadcast recipient, conservative origin TTL 1
  (2 hops maximum: direct neighbors plus at most one relay hop), Ed25519-signed.
  Receivers accept it only from a known peer with a verified announcement, with
  a broadcast recipient, and within 30 seconds of their own clock. Rejected
  packets are not relayed. Clients without a video player (Wear OS) still
  validate the packet structure and relay it.
- **Direct message.** `[0x0A][VideoBurstPacket]`, encrypted in a
  recipient-directed `NOISE_ENCRYPTED` packet with conservative origin TTL 1
  (2 hops maximum: direct peer plus at most one relay hop) over an established
  Noise session. Because Noise AEAD already authenticates DM frames, senders
  omit the redundant outer Ed25519 signature and 512-byte BLE padding on live
  media packets.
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
any kind (starting at 0) and is used only for loss statistics. A whole packet
is at most **352 bytes**. That keeps a Noise-wrapped, signed packet with up to
four source-route hops below the 512-byte BLE fragmentation threshold.
Receivers reject larger packets.

### START (`kind = 0x01`)

```text
[version: UInt8 = 1][videoCodec: UInt8][width: UInt16][height: UInt16]
[fps: UInt8][bitrateKbps: UInt16][audioCodec: UInt8]
```

| Field | Values |
| --- | --- |
| `videoCodec` | `0x01` H.264 Annex B |
| `audioCodec` | `0x00` none, `0x01` raw AAC-LC 16 kHz mono |
| `width`, `height` | even, 16…1920 |
| `fps` | 1…60 |

START is sent at sequence 0 and repeated immediately before every keyframe's
block, so a viewer who joins mid-stream configures itself at its first
keyframe. A START with different parameters reconfigures the decoder.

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

- `flags`: bits 0–1 track (`0` video, `1` audio), bit 2 keyframe (video only).
  Any other bit set is invalid.
- `unitSeq`: per-track unit counter, starting at 0 and wrapping at 2^16.
- `ptsMs`: presentation time from the start of the stream.
- `fragIndex < fragCount ≤ 255`; `length ≥ 1`.

A video unit is one H.264 access unit. An audio unit is one raw AAC access
unit, covering 64 ms. The entries region is at most 332 bytes.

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
`1 ≤ k ≤ 32`, `1 ≤ r ≤ 16`, and `symbolLen ≤ 334`. Senders may interleave up
to four concurrent blocks round-robin across consecutive shards (Android uses
depth 3 so a 6-packet consecutive burst produces at most 2 erasures per block)
with no wire-format changes. A block is closed when it reaches the sender's
shard limit, when its time window passes, or just before a keyframe (which
starts cleanly after closing prior delta blocks). Senders choose `r` from a
parity ratio, with at least two parity shards once `k ≥ 3` (interleaved) or
`k ≥ 4` (single-block). Keyframe blocks use a higher ratio.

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

## Receiver behavior (Android)

- Source shards are parsed when they arrive. Parity rebuilds missing shards as
  soon as `k` symbols of a block are present.
- Units are released per track in `unitSeq` order. A gap is skipped after
  1,100 ms, which is longer than the widest interleaved block window plus
  multi-hop relay jitter.
- After any skipped video unit, delta frames are withheld until the next
  keyframe.
- When a UI `Surface` (`TextureView`) is attached, `MediaCodec` renders
  directly to the GPU with hardware timestamp pacing behind a 350 ms jitter
  buffer (rebasing if a frame is more than 1.5 s late). Headless streams sample
  luma directly from the Y plane without CPU RGB conversion.
- Released units are muxed asynchronously on a dedicated writer thread into a
  local MP4 (`video_<streamID>_…mp4`). This is the viewer's copy if no final
  file arrives.
- Resource bounds: 4 concurrent streams, 24 MiB per stream, 96 kB/s per stream
  with a 3 s allowance, 48 tracked blocks, and 192 pending or ready units per
  track. Duplicate packets are dropped via O(1) sliding sequence bitmaps
  (256-packet in `SecurityManager`, 512-packet in `WireSequenceWindow`).
- **Dropouts.** A stream that goes quiet for 4 s is shown as reconnecting,
  releases its BLE link boost so normal peer scanning/discovery resumes
  immediately, and stays open to continue (re-acquiring link boost) at the next
  keyframe when packets return. A quiet stream whose END has arrived finishes
  instead. A stream with no END closes after 90 s of silence. If packets for
  that stream ID arrive later, the same chat bubble goes live again in a new
  recording segment, and the segments are joined into one MP4 when the stream
  finishes. A stream ended by END or CANCELED (or closed for exceeding a bound)
  never reopens.

## Sender behavior (Android)

| Preset | Size | fps | Video | Audio | Parity (delta / key) |
| --- | --- | --- | --- | --- | --- |
| Low (default) | 144×192 | 8 | 18 kbps | 12 kbps | 0.20 / 0.40 |
| Medium | 240×320 | 12 | 56 kbps | 16 kbps | 0.20 / 0.35 |
| High | 480×640 | 24 | 360 kbps | 24 kbps | 0.15 / 0.30 |

- **Pacing.** The sender paces to the lower of the preset's rate and the
  route's packet budget: 24 packets/s over BLE 1M PHY (48 over BLE 2M PHY,
  scaled by direct broadcast fan-out down to a 6 packets/s floor), or 300 over
  Wi-Fi Aware.
- **Congestion control.** The controller reacts to the deeper of its own
  pacing queue and the busiest link queue. Under pressure it backs H.264
  bitrate off multiplicatively (down to a floor capped at 12 kbps so high
  presets can adapt cleanly to BLE), sheds delta FEC parity first (and drops
  queued parity before source shards expire), steps down capture FPS pre-encode,
  probes back up additively once the queue stays short, and skips video (audio
  continues) when the queue is far behind. Stale media packets that wait longer
  than 1.2 s in the pacing queue, or 1.5 s in a BLE link queue, are dropped
  while preserving control packets (`START`/`END`/`CANCELED`).
- **Link usage & queue priority.** Live packets prefer Wi-Fi Aware when ready,
  skip 512-byte BLE padding, and go to each BLE neighbor once (preferring the
  GATT client link unless a subscribed server link has observed a direct
  announcement more than 30 s more recently, avoiding orphaned client links
  after peer restarts or RPA rotations). Per BLE link, live media is capped at
  32 queued sends (out of 256) and non-live traffic (chat, Noise handshakes,
  announcements, control) is inserted ahead of queued live frames behind the
  single in-flight GATT operation so messaging never starves during a stream.
  While a stream is active, client links request high connection priority and
  BLE 2M PHY, and active BLE scanning/new connections are paused while
  connected links carry live media.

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

The sender muxes the same encoded samples into `video_<streamID>.mp4` (the
stream ID as 16 lowercase hex characters). If the file fits one mesh file
transfer (at most 100 KiB, because file transfers are limited to 256
fragments), it is sent as an ordinary `video/mp4` file, and receivers replace
their live bubble with it, exactly as finalized voice notes do. Longer streams
are not resent: viewers keep their reconstruction, and the sender shows its
own recording locally.

Recorded clips and gallery videos are sent as ordinary `video/mp4` files named
`clip_*.mp4`, never `video_<16 hex>.mp4`. They are transcoded to fit 100 KiB:
the bitrate comes from the duration, the source is trimmed to 60 s, the aspect
ratio is kept in 16-pixel blocks, and audio is dropped below about 30 kbps.

## Golden vectors

For stream ID `01 02 03 04 05 06 07 08`:

```text
# START, seq 0: H.264, 144x192, 8 fps, 24 kbps, AAC
01 02 03 04 05 06 07 08 00 00 01 01 01 00 90 00 C0 08 00 18 01

# DATA, seq 5, block 2, shard 0: one video keyframe entry, unit 1, pts 64, bytes DE AD BE
01 02 03 04 05 06 07 08 00 05 00 00 02 00 04 00 01 00 00 00 40 00 01 00 03 DE AD BE

# PARITY, seq 6, block 2, row 0 of k=1 r=1, symbol AA BB CC
01 02 03 04 05 06 07 08 00 06 03 00 02 00 01 01 00 03 AA BB CC

# END, seq 42: 2688 ms, 16 video units, 41 audio units, 42 packets
01 02 03 04 05 06 07 08 00 2A 02 00 00 0A 80 00 10 00 29 00 2A

# CANCELED, seq 3
01 02 03 04 05 06 07 08 00 03 04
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

- `core/protocol/src/main/java/com/bitchat/android/features/video/VideoBurstPacket.kt`: wire format (shared by `:app` and `:wear` via `:core:protocol`)
- `.../features/video/ReedSolomonErasure.kt`: GF(2^8) Cauchy erasure code
- `.../features/video/VideoStreamPacketizer.kt`, `VideoStreamAssembler.kt`: sender and receiver state machines
- `.../features/video/LiveVideoCapture.kt`, `LiveVideoCongestionController.kt`: capture, pacing, congestion control
- `.../features/video/LiveVideoManager.kt`, `LiveVideoStream.kt`, `LiveVideoDecoder.kt`: receive, decode, reconstruction
- `.../features/video/VideoTranscoder.kt`: clip and gallery transcoding, and cutting clips
- `app/src/test/java/com/bitchat/android/features/video/`: wire, FEC, loss-simulation and congestion tests
