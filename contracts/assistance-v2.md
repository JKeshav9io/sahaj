# Assistance protocol v2

The opt-in debug client opens one authenticated `/guidance/v2` WebSocket. USB and hosted gateways share the same actor and control frames. The [v1 Settings route, PTT presses and PCM format](voice-v1.md) remain available. Hosted v1 and v2 compete for the same single owner and share the existing limits. Never replay input or output after replacing a socket.

## Binding and ownership

Every text message is a UTF-8 JSON object of at most 8,192 bytes. Require exactly the listed fields. Reject duplicate keys, unknown fields, invalid enum values, booleans or fractions in integer positions, and extra or missing data. All IDs except `session_id` are nonnegative signed 64-bit integers.

| Required field | Meaning |
| --- | --- |
| `v`, `type` | Integer 2 and a message type from the tables below. |
| `session_id` | A string of 1–20 ASCII decimal digits bound to this connection. The socket and native source must also match. |
| `epoch` | Positive output authority. Advance on invalidation or interruption. PTT has independent press ownership. |
| `turn_id` | Last input turn, initially zero. Each new conversation turn is positive and newer than the last submitted turn. |
| `goal_revision` | Last committed goal revision, initially zero. |
| `screen_revision` | Material screen revision. A screen projection outside Sahaj requires a positive value. |
| `generation` | Positive request or retirement sequence. Advance on each turn, screen update, cancellation, pause, resume and stop. |

Reject stale requests without changing current output. Every proposal echoes its request binding. Only a matching acceptance commits its goal, question, preferences and step history. The new revision is the old revision plus one for a changed goal and is unchanged otherwise. Use this committed revision from the next request onwards. The acceptance itself, speech and audio controls still use the original proposal binding. A newer request retires unaccepted work and revokes playback before cancellation. A rejected proposal cannot be accepted later. On disconnect discard task, press, provider work and output.

## Controls

| Direction and type | Additional required fields |
| --- | --- |
| Client `conversation.turn` | `text`, `context`, `candidates`, `fact`. One nonblank final or explicit sample/control, 1–1,024 Unicode code points, no C0 controls, DEL or unpaired surrogates. |
| Client `screen.updated` | `context`, `candidates`, `fact`. Only for a live eligible, stable projection. Semantic observations are included in `fact`. |
| Client `guidance.accepted` | `speak` (boolean). A false value commits without synthesis. |
| Client `guidance.rejected` | None. Discard the proposed change and its audio authority. |
| Client `guidance.cancel`, `session.pause`, `session.resume`, `session.stop` | None. Retire output. Pause suspends planning until explicit resume and fresh evidence. Stop terminates. Socket close also terminates. |
| Server `guidance.proposed` | `goal`, `next_goal_revision`, `template`, `language`, `target_id`, `expected_outcome`. All required even when null. |
| Server `guidance.error` | `category` of `timeout`, `provider`, `limit` or `schema`. No goal change. |

## Screen projection

`candidates` is a JSON array of unique current allowlisted aliases. Each alias identifies one live control only within the bound revision. Missing, partial, hidden or ambiguous controls do not become candidates. Never send labels, coordinates, application IDs, resource IDs, display values, chat text, contact details, selected file data or picker contents. Unclassified and restricted surfaces pause before projection.

| `context` | Permitted candidates | Permitted `fact` values |
| --- | --- | --- |
| `home`, `display` | None | `none`, `unavailable` |
| `settings` | `font_size` | `none`, `unavailable`, `decreased`, `display_changed`, `increased` |
| `generic` | `digit` (2), `add`, `equals` | `none`, `unavailable`, `preview`, `final` |
| `chat` | `attach` | `none`, `unavailable`, `wrong_chat`, `ambiguous`, `verified_chat`, `gallery` |
| `menu` | `document` | Same as `chat` |

`unavailable` requires no candidates. A settings comparison is made locally against the current task baseline. A generic `final` means Kotlin independently observed the same-window preview-to-final transition. It never verifies a number. Chat and menu are restricted to synthetic tests. Identity must be independently verified in the same context for each dependent step. Return from private selection never establishes staging, identity, sending or delivery. `gallery` is for a safely classified wrong route only. Private surfaces require local suspension and explicit resume.

## Proposed decisions

`goal` is one of `none`, `size`, `font`, `attachment`, `document`, `digit`, `add`, `equals`, `calculate`. `language` is `en`, `hi` or `hinglish`. Both ends use [the same reviewed phrases](../backend/app/reasoning/phrases/assistance.json). Neither provider text nor screen text is rendered. Resolve the candidate and validate the goal, evidence, outcome and context again immediately before presentation. Application actions are manual.

| `template` | `target_id` | `expected_outcome` |
| --- | --- | --- |
| `font`, `decreased`, `display_changed` | `font_size` | `font_increase` |
| `digit`, `start_sum` | `digit` | `screen_change` |
| `add` | `add` | `screen_change` |
| `equals` | `equals` | `final` |
| `attach` | `attach` | `menu` |
| `document` | `document` | `private_picker` |
| `ask_size`, `ask_direction`, `ask_mode`, `ask_again`, `open_settings`, `open_font`, `increased`, `why_font`, `open_generic`, `observed`, `why_generic`, `open_chat`, `check_chat`, `wrong_chat`, `gallery`, `why_document`, `reported`, `handoff`, `unsupported`, `pause`, `stop`, `cancel`, `wait` | null | null |

A `wait` commits silently. A report is never independent evidence. Correcting the goal retires prior outcomes. Why and Repeat preserve the task and use the current projection. Consequential actions and numeric or identity claims cannot be inferred from a successful press.

## Playback

Reuse [v1 accepted playback](voice-v1.md#accepted-guidance-playback) with the v2 JSON binding above for `audio.output.start`, `audio.output.ack`, `audio.output.cancel`, `audio.output.end` and `audio.output.error`. Binary version stays **1** and kind stays **2**. Keep mono PCM16LE at 16 kHz, the 640-byte chunk, 12-chunk window, 256,000-byte cap, and 5/2/12 second first-chunk, stall and total deadlines. Discard stale controls by source, binding and stream ID. A synthesis failure leaves current approved text available.

[Shared examples](assistance-v2.properties) are `key=JSON` lines. `turn → proposal → accept → screen → step → play` is a valid sequence. `stale` replays an old generation. `duplicate`, `wrong_type`, `extra`, `missing`, `bad_target`, `bad_screen` and `duplicate_turn` must fail validation.
