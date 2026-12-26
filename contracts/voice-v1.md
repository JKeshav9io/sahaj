# Settings voice protocol v1

The shared contract covers a local deterministic Settings test and an authenticated debug USB Saaras transport. The text-only test uses a labeled sample command when a push-to-talk press ends inside Sahaj. It opens no network connection and records no samples.

## Input turns

One WebSocket connection scopes a session. Send UTF-8 JSON controls of at most 1,024 bytes. All fields below are required and extra fields are rejected. IDs are integers. `epoch` starts at zero and increases by one per accepted press in this increment. A press receives fresh positive `turn_id` and `stream_id` values, each strictly increasing for the session. End, cancel and microphone frames must carry the exact binding of that press. The local bridge also binds the press to the native session generation.

| Type | Fields in addition to `v: 1` and `type` | Effect |
| --- | --- | --- |
| `turn.begin` | `epoch`, `turn_id`, `stream_id` | Open input and invalidate older output. |
| `turn.end` | Same binding | Close input for processing. |
| `turn.cancel` | Same binding | Cancel input, pending work and playback. Repeat for the same binding is safe. |
| `session.stop` | `epoch` | Close the session and discard pending work. Accepts epoch zero before the first press. |

Each audio frame is 657 bytes. The 17-byte header is version (unsigned byte), epoch, turn ID, stream ID and sequence (four unsigned big-endian integers). The payload is 640 bytes of mono PCM16LE at 16 kHz, representing 20 ms. Sequence starts at zero for each new stream. Reject frames with incorrect lengths, bindings or sequence, and frames outside an open press. The transport must bound buffers and reject malformed frames before forwarding PCM.

## Screen and guidance

A classified `screen.updated` JSON object carries exactly `v`, `type`, `screen_revision`, `eligible`, `target_id`, `baseline_font_scale` and `font_scale`. The revision is a positive session-local integer. The Settings target ID is `font_size` or null. Both scales are finite positive numbers when the semantic target is present and null otherwise. A target cannot be present on an ineligible screen. Occlusion can block rendering while leaving verified scale evidence available. Kotlin still checks overlay eligibility separately.

A proposal for a specific target carries `v`, `type: guidance.proposed`, `epoch`, `screen_revision`, `target_id` and `instruction`. Responses carry `v`, `type: guidance.accepted` or `guidance.rejected`, and the proposal's `epoch`, `screen_revision` and `target_id`. A rejection also carries `reason`. Check these conditions in order:

| Reason | Condition |
| --- | --- |
| `STALE_EPOCH` | Proposal belongs to an older or otherwise mismatched epoch. |
| `UNSAFE_SCREEN` | The current screen or output state does not allow this guidance. |
| `STALE_SCREEN` | Current eligible screen revision differs from the proposal. |
| `MISSING_TARGET` | The requested target is absent on the current eligible screen. |

At most one target proposal per epoch and screen revision is in scope for this increment. Provider audio output and remote delivery of these events remain future work. [JSON fixture](voice-v1-fixture.json) shows control and screen messages. [Shared Kotlin and Python fixture](voice-v1-shared.properties) covers the wire header, scale fields and rejection reasons.
## USB Saaras milestone

The debug client opens an authenticated USB loopback socket for each spoken press.
This narrower transport scopes the epoch to the connection, so the epoch is 1 on each
socket. Turn and stream IDs still increase within the native test session. After a
validated begin and provider readiness, the gateway returns a `turn.ready` message.
A `transcript.final` message adds `text`. Both carry the same version, epoch, turn
ID and stream ID as the accepted begin. Kotlin waits for readiness before recording
and accepts at most one matching final after release.

Stop, loss of app focus and cancellation immediately abort the socket and native
capture. The gateway observes disconnect and cancels the owned provider stream. The
text-only mode remains separate. This probe publishes no guidance or playback events
and accepts no remote screen context.

## USB 105B guidance

The debug client opens a separate `/guidance` WebSocket on the same loopback port with the same local bearer token. The first message binds that socket to one native session. This does not change `/ptt` or the audio frame format.

Each message carries `v: 1`, `type`, `session_id` (decimal string), `epoch` (response epoch), `turn_id`, `goal_revision`, `screen_revision` and `generation` (output generation). These IDs are assigned by Android. `screen_revision` is zero before Settings and increases on material changes or invalidation. `generation` increases on every new request or cancellation. Replies echo all binding fields. Guidance messages are bounded to 8 KiB.

| Message | Additional fields |
| --- | --- |
| `intent.request` | `text`, the accepted Saaras final, up to 1,024 characters. |
| `intent.result` | `decision`, one of `INCREASE_FONT_SIZE`, `ASK_CLARIFICATION` or `OUT_OF_SCOPE`. |
| `guidance.request` | `target_id: font_size`, `baseline_font_scale`, `font_scale`. Send only for a live eligible target, after an accepted goal. |
| `guidance.result` | `decision: INCREASE_ONE_STEP`, `target_id: font_size`, `expected_outcome: FONT_SCALE_INCREASE`, `instruction: Increase Font size one step.`, or `decision: WAIT` with null target/outcome and no instruction. |
| `guidance.cancel` | No extra fields. Retires prior work on the socket. |
| `guidance.accepted` | No extra fields. Acknowledges the current model proposal after native overlay verification. |
| `guidance.rejected` | No extra fields. Retires an acknowledgement for a rejected proposal. |
| `guidance.error` | No extra fields. Provider or proposal validation failure. |

### Accepted guidance playback

Only an exact current `guidance.accepted` may consume the pending proposal and start one
Bulbul request for its stored instruction. The accepted guidance binding identifies the output
generation. Each output control uses the full guidance binding above and travels over `/guidance`.

| Message | Additional fields |
| --- | --- |
| `audio.output.start` (server) | `stream_id` (positive uint32 unique on this socket), `encoding: pcm_s16le`, `sample_rate: 16000`, `channels: 1`, `chunk_bytes: 640`. |
| `audio.output.ack` (client) | `stream_id`, `sequence` through the last chunk fully queued to the audio device. |
| `audio.output.end` (server) | `stream_id`, `chunks`, `pcm_bytes`. |
| `audio.output.error` (server) | `stream_id` or null before start, `category` set to `timeout` or `provider`. |
| `audio.output.cancel` (client) | `stream_id`. Stops a failed local stream while allowing its current caption to remain. |

Output binary messages begin with a 10-byte header: version (uint8, 1), kind
(uint8, 2), stream ID (uint32, big-endian), sequence (uint32, big-endian, starting
at zero). The payload is signed PCM16 little-endian, mono at 16 kHz. Every
chunk carries 640 PCM bytes except a final chunk, which may carry fewer positive,
even bytes. The 12-chunk send window limits unacknowledged output. Total PCM is
capped at 256,000 bytes. The first usable PCM has a five-second startup deadline.
After startup, a two-second timeout bounds the next PCM read or a wait for window
capacity. Total synthesis is bounded by twelve seconds.

Successful end drains through the last rendered sample before releasing playback.
Cancellation, errors and invalidation discard queued samples immediately. Drop stale
frames and callbacks using the connection, guidance binding and stream ID. Disconnect
discards in-flight output. The Saaras input contract and its binary format still apply
only to `/ptt`.

Only one model request runs per guidance connection. Kotlin owns the native session, current screen and result rendering. Invalidate local replies before cancelling backend work. Stop closes the guidance socket. Settings snapshots settle for 300 ms and include only primitive verified Font size evidence. Kotlin checks the live target on the current window before rendering. A model decision has no device action or completion authority. [Shared guidance fixture](settings-guidance-v1.properties)
