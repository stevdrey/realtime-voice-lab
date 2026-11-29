# Architecture

Single Gradle application, Java 27 and JavaFX CSS. Choose compatible pinned JavaFX/Gradle/Jackson/JUnit versions in RVL-001.

```mermaid
flowchart TD
    UI[JavaFX UI] --> C[Session controller]
    C --> T[Realtime transport]
    C --> A[Audio capture and playback]
    C --> R[Allowlisted local tools]
    C --> U[Usage and limits]
    C --> E[Redacted event inspector]
    T <-->|GA WebSocket JSON| O[OpenAI Realtime]
```

## Suggested packages
- ui: views, settings, FX presentation state
- realtime: socket transport, JSON codec, event routing, session controller
- audio: Java Sound devices and bounded PCM queues
- tools: small explicit registry and toy workspace
- usage: usage accounting, limits, metrics

Keep test seams small: transport interface, audio input/output abstraction and injectable clock. Do not introduce DI framework or speculative provider abstraction. Use JDK WebSocket demand control and handle fragmented text frames; bound message size, serialize outbound sends, apply timeouts. Offload blocking capture/playback to dedicated workers (virtual threads where appropriate); mutate UI only via JavaFX Application Thread. Batch deltas/inspector updates. Use bounded queues with explicit overflow failure instead of silent speech corruption.

## State
DISCONNECTED → CONNECTING → READY → CAPTURING / RESPONDING → READY → CLOSING → DISCONNECTED. Error is a recoverable terminal transition with cleanup; use independent playback/response state for audio still queued after response.done. Once closing begins, no new generation. Session generation IDs prevent stale callbacks changing a new session.

## Data
In-memory session context only, no durable database. Model configuration, active turn, tool-call IDs, aggregate usage and bounded redacted event history. No default transcript or audio exports. Credentials from local environment. Model/network failures must not lead to automatic retry loops.

## Declarative workspace mutations

The `ui.mutation` package treats a layout change as data. Logical component IDs are exact, case-sensitive contract values, independent of FXML IDs and CSS selectors. The registry accepts these pairs.

| Component ID | Operation | Allowed values | Initial value |
|---|---|---|---|
| `transcript` | Move the conversation panel | `LEFT`, `RIGHT` | `LEFT` |
| `message-input` | Resize the composer text field | `STANDARD`, `LARGE` | `STANDARD` |
| `toy-workspace` | Set the optional toy panel's visibility preference | `WHEN_AVAILABLE`, `HIDDEN` | `WHEN_AVAILABLE` |

`WHEN_AVAILABLE` defers to the existing tool preset. The microphone, turn cancellation and connection controls are outside the mutation registry. The typed values carry layout intent without accepting code, CSS, selectors, arbitrary dimensions or JavaFX objects.

Construct typed operations and a batch before evaluating them. Constructors reject null IDs, values, operation lists and list entries with `NullPointerException`. A negative expected version or a batch size outside one to three operations raises `IllegalArgumentException`. Future tool adapters must translate malformed untrusted input, including construction failures, into a fixed rejection that omits raw input and exception details.

The registry evaluates a well-formed batch against the current immutable snapshot. It checks the expected version, the component and property allowlist, and whether each target appears at most once. Evaluation returns fixed statuses without echoing input. An accepted change returns a new snapshot and advances the version once. An unchanged or rejected batch returns the original snapshot.

[RVL-019](https://github.com/stevdrey/realtime-voice-lab/issues/52) defines the domain contract. [RVL-020](https://github.com/stevdrey/realtime-voice-lab/issues/53) connects it to the local **Layout** menu. The workspace evaluates each batch against its current snapshot, applies the view changes and then commits the snapshot in one FX Application Thread action. If a view update throws, the workspace restores the last committed layout. Moving the conversation mirrors the split pane slots while keeping the panel subtrees attached and their contents left-to-right. The optional panel consumes layout space only when its preset makes it available and the operator has chosen to show it. Because only the slots are mirrored, Tab order stays conversation first and the divider's arrow keys follow the mirrored direction. The workspace is left-to-right only.

Layout preferences last for the open workspace. The local menu does not grant any Realtime tool permissions. Existing session authorization and cancellation still govern any future voice entry point.
