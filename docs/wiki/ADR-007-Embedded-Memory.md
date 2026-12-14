# ADR-007 — Embedded SQLite for local memory

Accepted on 2026-12-08 under [RVL-027](https://github.com/stevdrey/realtime-voice-lab/issues/60) and [EPIC-11](https://github.com/stevdrey/realtime-voice-lab/issues/43).

## Context

The memory experiments need to test durable consent, provenance, scope isolation and retention across restarts. Working history belongs to the active session. Durable records represent text deliberately selected for later use.

## Alternatives

- An in-memory store cannot exercise restart, migration or corruption handling.
- JSON files suit individual story projects. Applying revocation, retention and cross-process locking together would require application-level transactions.
- A separate database process or service adds configuration and an external runtime boundary.

## Decision

Use the pinned Xerial JDBC driver for embedded SQLite in the existing Java desktop module. This supersedes ADR-001's exclusion of a database for this dedicated local memory store. Store approved episodic summaries, semantic text and keyed profile preferences with one value per key. Keep working history in memory. Apply exact scope and consent checks in the store, use explicit TTLs, and delete all records in the affected scope when consent is revoked.

Mark the database with a dedicated SQLite application ID and schema version. Initialize version 1 transactionally from an empty file. An explicit integer primary key records save order, and listing uses it so wall-clock changes cannot reorder records. Profile keys are unique per scope. In each operation's transaction, verify the ID, version, primary keys and cascading consent foreign key. The only permitted unique indexes cover the consent scope, the record ID within a scope and the profile key within a scope. Reject incompatible files and preserve them for operator recovery.

## Consequences

The driver includes native SQLite libraries and needs native access on the JVM module path. A storage caller supplies a file in a trusted local directory and runs database operations off the FX Application Thread. The database holds readable text. The application must choose and review what it sends to durable storage before a future integration enables it. A memory explorer is tracked in [RVL-029](https://github.com/stevdrey/realtime-voice-lab/issues/62).

## Schema version 2 (2026-12-12)

[RVL-028](https://github.com/stevdrey/realtime-voice-lab/issues/61) adds exact vector search over the stored records. Each record row can hold one Float32 vector with its model ID and dimensions, so vectors share the text's scope, expiry, deletion and consent revocation. A separate vector table or index would need its own cleanup rules.

New files are initialized at version 2. Opening a compatible version 1 file upgrades it in one transaction and leaves its records unindexed. Builds that only support version 1 reject upgraded files, and there is no downgrade.
