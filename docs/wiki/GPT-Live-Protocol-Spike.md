# RVL-015 — GPT-Live 1.1 protocol spike

Reviewed 2026-11-29 against the [GPT-Live primary WebSocket reference](https://developers.openai.com/api/reference/resources/live/primary-websocket) and the [GA Realtime event reference](https://developers.openai.com/api/reference/resources/realtime/client-events). [Issue #21](https://github.com/stevdrey/realtime-voice-lab/issues/21) follows the [verified offline MVP](MVP-Learning-Guide.md).

## Protocol differences

| Boundary | Realtime desktop lab | GPT-Live 1.1 primary WebSocket |
| --- | --- | --- |
| Start | Connect to `/v1/realtime?model=…`, receive `session.created`, then send settings and wait for `session.updated`. | Connect to `/v1/live/sessions` with bearer authentication, send `session.start` with the model and client delegation mode, then wait for `session.started`. Model, startup audio settings and delegation mode are fixed for that session. |
| Audio and turns | `input_audio_buffer.append` feeds the input buffer. Push-to-talk release commits it, or VAD commits it automatically. The lab requests each response after the commit. Audio arrives in `response.output_audio.delta` with response and item IDs. | `session.input_audio.append` streams while `session.output_audio.delta` can arrive on the same connection. Live controls when to speak. Primary audio output arrives in delivery order without turn IDs, timestamps or a speech-done event. Both paths support 24 kHz mono PCM16 little-endian. |
| Input and transcript | The lab submits typed user items and correlates audio and transcripts to items. Microphone transcription is optional. | `session.input_transcript.delta` and `session.output_transcript.delta` have session-relative time ranges and can split phrases without marking turn boundaries. Startup text can seed Live context. Ongoing typed work can go to the application backend, which can then supply context to Live. |
| Tools | The model emits a named function call with arguments. The lab validates it, sends a `function_call_output` item, and waits for its acknowledgment before requesting a follow-up. | `session.delegation.created` with target `client` carries an ID and timeline metadata. The application resolves the task from transcript and local state, validates it, and sends the verified result via `session.commentary.append` using the delegation ID. Its acknowledgment confirms receipt of the context. Audio and playback are separate observations. Live `response.create` is for managed Responses delegation. |
| Interruption | VAD can interrupt an active reply. The lab stops playback, cancels generation if still active, and reconciles unheard audio with `conversation.item.truncate`. | The voice model can hear a correction while it talks. The application owns local playback and can stop, replace or discard its delegated work independently of speech. Output and work can continue with input muted. The primary stream provides no response/item truncation handshake. |
| Close and usage | The lab closes its transport. It aggregates response token usage from `response.done` and uses dated rates for its estimate. | Send `session.close` and keep receiving until `session.closed` or a local deadline. `session.usage.updated` and the terminal usage are cumulative duration snapshots. If the transport drops first, final usage is unconfirmed. Delegated backend usage is separate. |

[WebSocket audio and lifecycle](https://developers.openai.com/api/docs/guides/voice-websockets) · [Live session management](https://developers.openai.com/api/docs/guides/live-conversations) · [Client delegation](https://developers.openai.com/api/docs/guides/live-delegation) · [Typed input and migration](https://developers.openai.com/api/docs/guides/live-migration) · [Lab protocol](Realtime-Protocol.md)

## Matched offline scenarios

The JUnit replay encodes Live client commands and feeds synthetic server JSON into in-memory sinks. The comparable Realtime cases drive the existing session with a fake transport and synthetic devices. The same tasks expose different event and ownership boundaries.

| Short scenario | Realtime evidence | GPT-Live replay evidence |
| --- | --- | --- |
| Speak a short request and play the reply in order. | `RealtimeAudioOutputTest` requests a reply after commit and sends ordered PCM to a fake speaker. | Waits for `session.started`, interleaves input appends and ordered output audio, and rejects bad PCM without passing it to the playback sink. |
| Correct a request while the assistant is speaking. | `RealtimeBargeInTest` verifies cancellation, playback flush and truncation acknowledgment before the next response. | While audio is flowing, the application discards the superseded delegation and returns the replacement result under its own ID. The replay explicitly supplies the cancellation decision. It assigns transcript fragments to a delegation by `end_ms <= offset_ms`, so a late notice still gets its own request. |
| Ask the demo counter to calculate 40 plus 2, then try a change of 11. | `RealtimeToolCallingTest` exercises the local counter and rejects invalid function arguments. | Resolves the scripted transcript, uses the same read-only validator, and returns 42 or a fixed refusal. A repeated delegation ID leaves the next request's transcript intact. A delegation notice alone cannot supply arguments. |
| Disconnect normally or lose the connection. | `RealtimeSafetyTest` covers close deadlines. `RealtimeUsageTest` covers usage on a closing session and missing terminal usage. | Stops admitting audio and local results on close. Keeps the latest 5-second snapshot when the terminal total is 3 seconds and leaves final usage unconfirmed. A valid terminal event confirms the final total. |

```sh
env -u OPENAI_API_KEY -u DISPLAY -u WAYLAND_DISPLAY ./gradlew --offline --no-daemon test \
  --tests '*LiveProtocolSpikeTest' --tests '*RealtimeAudioOutputTest' \
  --tests '*RealtimeBargeInTest' --tests '*RealtimeToolCallingTest' \
  --tests '*RealtimeUsageTest' --tests '*RealtimeSafetyTest'
```

The Live fixtures exercise protocol handling and a deterministic script matcher. Closing before `session.started` is a synthetic application policy for cancelling startup and keeping audio disabled. Provider handling of an early `session.close` remains unverified. The documented primary WebSocket flow waits for `session.started` before sending other commands. [Live WebSocket startup](https://developers.openai.com/api/reference/resources/live/primary-websocket#session-start)

Model detection of corrections, delegation timing, speech intelligibility, physical playback, network timing and billing remain unverified.

## Latency and cost

Provider latency and charges were unmeasured. A future comparison should use the same short speech scripts, voice and devices, record trial counts and outcomes, and use **end of user speech to first useful audible answer** for both protocols. Track delegation notice to verified result separately from model speech and any acknowledgment. The desktop's existing `response.create` to first playable PCM metric measures a different interval. See the [MVP metric definitions](MVP-Learning-Guide.md#read-metrics-and-record-sanitized-evidence) and [OpenAI's voice evaluation guidance](https://developers.openai.com/api/docs/guides/live-migration#validate-the-migration).

The published GPT-Live 1.1 active voice rate was USD 0.05 per minute, billed per second. Silence and backend wait can accrue active time. The USD 0.02 per minute standby rate applies to eligible paused WebRTC sessions. Estimate the primary WebSocket voice cost using the final billable seconds at the active rate and track any backend charges separately. For a local calculation there is no remote backend call. Realtime uses token rates, with input transcription billed separately when enabled. Report estimates and attributable charges separately. [OpenAI pricing](https://developers.openai.com/api/docs/pricing#gpt-live) · [Voice cost optimization](https://developers.openai.com/api/docs/guides/voice-latency-cost)

## Decision and constraints

Keep GPT-Live as an offline experiment and defer a desktop integration. The PCM format and the pure counter calculation can be reused without changing the Realtime client. The different turn, playback, delegation and billing lifecycles give insufficient evidence for a shared session abstraction. Continue the single-module desktop scope under [ADR-006](ADR-006-Provider-Evolution.md).

Revisit only with a bounded desktop experiment and explicit approval for any manual paid run. A runnable probe would need one active connection, verified project/model availability, local deadlines for startup, capture, session and shutdown, bounded playback and context queues, and a Live-specific budget that covers close time and any remote backend work. The Realtime token cutoff cannot cap a Live session. Keep Live storage off, use synthetic or consenting adult audio, and retain only sanitized event counts, timings and outcomes. A real client also needs a policy for ambiguous or late transcript fragments, independent cancellation and playback cleanup, and an echo-safe capture path. [Lab safety constraints](Security-and-Cost.md) · [Live session management](https://developers.openai.com/api/docs/guides/live-conversations)
