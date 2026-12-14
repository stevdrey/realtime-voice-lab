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
Realtime session context stays in memory. It includes model configuration, the active turn, tool-call IDs, aggregate usage and bounded redacted event history. No default transcript or audio exports. Credentials come from the local environment. Model and network failures must not lead to automatic retry loops.

### Local memory contracts

[RVL-027](https://github.com/stevdrey/realtime-voice-lab/issues/60) adds a standalone memory package under [ADR-007](ADR-007-Embedded-Memory.md). `WorkingMemory` holds bounded text turns for one session and clears its buffer on close. The session owner chooses capacity from its turn and text budget and discards any snapshots when the scope or session ends. Its turn type is separate from durable records.

`MemoryStore` accepts three kinds of selected text. Episodic records hold a summary of an occurrence, semantic records hold a fact or concept, and profile records hold a local preference key and a text value. Each record includes an opaque ID, whether an operator authored or reviewed it, an opaque local source reference, a creation timestamp and an expiration timestamp. Profile keys describe preferences such as `story.palette`.

Durable operations use one exact partition made from a local profile ID, role, optional project ID and audience. A scope without a project has its own partition. Every scope starts with durable memory off. A trusted caller can record an explicit adult or parental grant. Comic Creator always uses child scopes. Save checks the grant in the same SQL statement that inserts the record. Listing filters by scope, matching grant, kind and expiration before it applies the limit. Listing returns the most recently saved record first. Saving a profile key replaces its previous value in that scope. Deleting a record requires its exact scope and ID. Revocation deletes that scope's grant and all its records in one statement and leaves other scopes available.

`SqliteMemoryStore` initializes and checks a dedicated database when opened. Each operation verifies the application ID, schema version, primary keys, permitted unique indexes and cascading consent foreign key in its own transaction. Opening the store and explicit maintenance purge expired rows across scopes. Listing purges expired rows in the requested scope in the same transaction as the lookup. A later clock rollback cannot restore purged rows. Each operation closes its JDBC connection. Only the local explorer can open this store from the desktop.

[RVL-028](https://github.com/stevdrey/realtime-voice-lab/issues/61) adds schema version 2 and `VectorStore`, which `SqliteMemoryStore` also implements. `put` attaches one vector to an existing record, and `search` ranks the eligible vectors by exact cosine. Indexed records of the same kind in a scope share one embedding model and dimension count. Schema checks require TEXT for the model, INTEGER for dimensions and BLOB for the vector. Search skips unindexed rows with all three fields NULL and checks the SQLite storage classes of each candidate before JDBC conversion. Both operations commit an initial expiry purge for the scope. After acquiring the write lock, they check the clock again and delete any newly expired rows. A SQLite savepoint separates this second purge from the vector work. If the operation fails or is interrupted, the store rolls back the vector work and commits the purge. A thread interrupt cancels vector operations only. Deletion and revocation still commit.

`EmbeddingProvider` turns one approved text into a vector. `Fake` is the offline implementation, and `OpenAiEmbeddingProvider` is an optional paid integration. `EmbeddingWorker` runs provider and vector store calls on one bounded background thread that its session owner closes. The explorer uses its own single pending JavaFX task for both local vector computation and SQLite operations.

### Memory explorer

[RVL-029](https://github.com/stevdrey/realtime-voice-lab/issues/62) opens a modal explorer while disconnected. The role comes from saved workspace settings. Numbered profile and project slots map to stable, namespaced UUIDs. They are independent of theme profiles and saved story filenames. Comic Creator always uses the child audience. Reopening, changing slots, switching notes, starting a new note and closing the explorer ask before discarding unsaved text. Cancelling keeps the current scope, selection and text. Switching slots clears the results and requires opening the new scope. Parent access remains a separate confirmation. Closing cancels pending reads and discards late completions. Confirmed writes finish on a non-daemon thread even if the application window closes.

`MemoryExplorer` indexes explicit notes with `local:word-count-v1`. It normalizes text with NFKC, lowercases with the root locale and hashes Unicode words into 1,024 count buckets. Han, Japanese, Thai, Lao, Khmer and Myanmar runs are indexed as overlapping character pairs, so searches in those scripts need at least two characters. This offline baseline measures lexical overlap. Hash collisions can produce false matches and synonyms can be missed. Existing unindexed rows are available through paged browsing. An incompatible embedding space fails search. Creation never overwrites an existing preference key. An unchanged edit preserves the ID and vector. If JavaFX filters stored characters on load, the explorer warns the operator and requires explicit confirmation before replacing the original with the displayed text. A text change replaces the text and vector in one transaction, keeps the source reference and original lifetime, marks the revision operator-authored and changes the record ID to reject stale operations.

`MemoryRetrieval.retrieve` filters by exact scope, grant, kind and expiry before ranking. It reads the matching text and provenance in the same SQLite snapshot. The explorer considers the top 10, accepts any positive cosine score and skips whole records that cannot fit the remaining 4,096 UTF-8 bytes of text and preference keys. It reports how many of those matches were skipped. Scores and provenance are separate metadata. These are lab defaults. Browsing lists 25 records per page independently of search. A revocation in another process leaves the displayed snapshot visible until refreshed. Subsequent reads and writes check the current grant. Reopen to refresh the consent controls. Granting consent again cannot restore deleted IDs.

## Declarative workspace mutations

The `ui.mutation` package treats a layout change as data. Logical component IDs are exact, case-sensitive contract values, independent of FXML IDs and CSS selectors. The registry accepts these pairs.

| Component ID | Operation | Allowed values | Initial value |
|---|---|---|---|
| `transcript` | Move the conversation panel | `LEFT`, `RIGHT` | `LEFT` |
| `message-input` | Resize the composer text field | `STANDARD`, `LARGE` | `STANDARD` |
| `toy-workspace` | Set the optional toy panel's visibility preference | `WHEN_AVAILABLE`, `HIDDEN` | `WHEN_AVAILABLE` |
| `turn-count` | Show the number of retained conversation turns | Present or absent | Absent |
| `input-transcription` | Show the selected input transcription model or Off | Present or absent | Absent |

`WHEN_AVAILABLE` defers to the existing tool preset. The microphone, turn cancellation and connection controls are outside the mutation registry. The typed values carry layout intent without accepting code, CSS, selectors, arbitrary dimensions or JavaFX objects.

Construct typed operations and a batch before evaluating them. Constructors reject null IDs, values, operation lists and list entries with `NullPointerException`. A negative expected version or a batch size outside one to three operations raises `IllegalArgumentException`.

The registry evaluates a well-formed batch against the current immutable snapshot. It checks the expected version, the component and property allowlist, and whether each target appears at most once. Evaluation returns fixed statuses without echoing input. An accepted change returns a new snapshot and advances the version once. An unchanged or rejected batch returns the original snapshot.

[RVL-019](https://github.com/stevdrey/realtime-voice-lab/issues/52) defines the domain contract. [RVL-020](https://github.com/stevdrey/realtime-voice-lab/issues/53) connects it to the local **Layout** menu. The workspace evaluates each batch against its current snapshot, applies the view changes and then commits the snapshot in one FX Application Thread action. If a view update throws, the committed snapshot stays in place and the workspace attempts to restore the view. A failed rollback can leave the view partially updated. Moving the conversation mirrors the split pane slots while keeping the panel subtrees attached and their contents left-to-right. The optional panel consumes layout space only when its preset makes it available and the operator has chosen to show it. Because only the slots are mirrored, Tab order stays conversation first and the divider's arrow keys follow the mirrored direction. The workspace is left-to-right only.

[RVL-021](https://github.com/stevdrey/realtime-voice-lab/issues/54) registers two read-only FXML widgets. The registry rejects duplicate widget IDs in a batch and an add for a widget already present. Removing an absent widget leaves the layout revision unchanged. The operator can undo the latest committed layout change or reset to defaults. Reset can itself be undone. Each successful change, undo or reset advances the revision, even when it restores earlier values. The workspace keeps up to 16 undo snapshots and eight audit outcomes in memory for the life of the window. Audit entries hold the origin, action, registered widget ID when available, fixed outcome and local revision. Provider IDs, raw arguments, exception messages and conversation content are excluded.

The opt-in **Toy workspace and themes** preset exposes `setWorkspaceWidget` with allowlisted `widget` and `action` values. Each tool call requests one widget change through the same registry and FX transaction as the local menu. The session records the layout revision when it requests the response. Tool results must still belong to the active session and turn and match the captured layout revision. The session checks both deadlines before each widget transaction. If rendering uses up either deadline, the session stops processing the remaining calls. The operator can undo a committed widget change while its output acknowledgment is pending or after expiry. Undo and reset are operator controls.

## Built-in roles

Each `RoleDefinition` has a stable local ID, a default prompt and an allowlist of tool presets. Session settings retain the operator's role selection when they edit a prompt. The selected tool preset determines whether the role can use the toy workspace. English Coach retains both existing tool choices and the existing text and audio modes. Restricted Interviewer keeps its fixed prompt, text-only input and disabled tools.

Each connection attempt owns a `RoleSession` with its effective capability and transient state. Confirming a different role closes the existing attempt, including during a response. The bounded shutdown cancels pending generation and stops audio. Once the old socket closes or aborts, the app saves the selected role and clears the previous conversation, redacted event history, toy workspace and audio latency. The operator explicitly opens the next connection, which starts a fresh provider conversation and negotiates the new role's tool set. The app retains the closed session's usage estimate and elapsed time until the next connection.

Same-role settings still support idle updates and take effect after the provider acknowledgment when the wire configuration changes. A queued workspace batch must match the active connection, role, turn and tool exchange before it can run on the FX Application Thread. The tool registry checks the active role grant and validates the individual tool and arguments before applying mutations. The window owns the layout and committed theme across role changes. A temporary theme preview is discarded on close.

See [RVL-022](https://github.com/stevdrey/realtime-voice-lab/issues/55) for the role contracts and [RVL-023](https://github.com/stevdrey/realtime-voice-lab/issues/56) for role switching and capability-scoped tools.
