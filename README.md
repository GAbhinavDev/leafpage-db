# LeafPage

An early Java 21 storage experiment: checked page codecs, a volatile B+ tree, a redo page store and a bounded immutable page tree. It is not a finished database.

## Run

With JDK 21 or newer and sqlite3 on PATH, run `sh run test`. No dependencies are downloaded. Tests use temporary files and compile to the ignored `build` directory.

## Page format (version 1)

Four big-endian 32-bit fields hold magic, version, next-page ID (-1 means none), and row count. Each sorted, unique integer key is followed by a 32-bit byte length and strict UTF-8 bytes. Unused bytes are zero. The final four bytes hold CRC32C over the preceding 4092 bytes. A page may contain at most 509 empty rows or one 4068-byte value. Larger values are rejected.

The decoder rejects wrong length, checksum, format, order, lengths, UTF-8 and nonzero padding. CRC detects accidental corruption, not malicious modification. Page-level validation cannot establish link or tree consistency.

## Volatile tree prototype

`MemoryTree` inserts unique integer keys into linked leaves and splits leaves by encoded size. Internal nodes route by the minimum key of each child and split by a configurable fanout. `verify()` checks unique IDs, equal leaf depth, sorted rows, leaf links and encodability. It has no deletion, concurrency control or minimum occupancy guarantee. Nodes and rows are Java objects; branches are not serialized, and nothing survives process exit.

Selection can start at the first leaf or descend the index, then follow links. Its visit list counts in-memory nodes, not physical disk reads or buffer hits. The scan visits every leaf. It is not an EXPLAIN implementation.

Tests compare both selection paths with a TreeMap after 10,000 seeded shuffled inserts plus boundary keys, across 500 seeded ranges. They cover a three-way leaf split caused by an oversized-to-pair row, duplicate and malformed input rejection, and tree invariants. This is a bounded local test, not evidence of persistence or crash recovery.

## Not implemented

Mutable disk-backed tree operations, SQL, a benchmark and browser replay remain. No remote or deployment is configured.

## Internal page codec (version 1)

A distinct magic, version and child count precede the first nonnegative child ID, followed by increasing 32-bit separators and their right-child IDs. One to 510 distinct child IDs fit. Padding is zero and the final four bytes hold CRC32C. Decoding checks those local constraints and rejects corruption; it cannot validate child pages, separator minima, ownership or cycles. The volatile tree does not yet use this codec. The internal codec test covers both capacity boundaries, one flipped bit at every byte, malformed pages with recomputed checksums, and 1000 seeded roundtrips.

## Transaction frame prototype
`WalFrame` is a pure codec for a bounded batch of up to 64 distinct page images and a root ID. It checks a length/complement and CRC32C-protected header before allocating, validates both frame and page checksums and rejects malformed pages. A full frame has its own CRC32C; it is not a cryptographic authenticity check. `sh run test` tests every cut and single-bit flip of one two-page frame, malformed fields and defensive copies. This is format work only: it does not write a WAL, commit a transaction, recover a tree or guarantee durability.

## Redo page-store prototype
`PageStore` appends a complete checked frame to its WAL and forces it before applying page images and updating the in-memory root. On reopen it replays all complete frames in order. A short final header or a body shorter than a valid header declares is truncated; a complete bad header or complete frame checksum failure stops opening without truncation. An unacknowledged complete frame may be recovered, so a failed or interrupted commit has an ambiguous outcome. A failed I/O or injected interruption poisons that instance until close and reopen. The root is reconstructed from the WAL, not written as a separate on-disk root page.

The test halts child JVMs at 11 points around log writes and force, two page writes and the root update, then reopens twice and checks the old or new batch. It also checks partial-tail versus full-record corruption, replays over a damaged data page, and probes the OS lock after a duplicate symlink-path open is rejected. These are process-halt tests on the local OS, not simulated power loss or a proof of storage ordering. The implementation assumes a filesystem that honors `force`, cooperative exclusive access and no external tampering. Directory entries are not explicitly synced, so initial creation is not a power-failure guarantee. Path aliases beyond resolved directory symlinks, including hard links and extra same-JVM channels to the WAL, are unsupported.

There is no checkpoint or log truncation after successful transactions: the WAL grows without bound and recovery replays all of it. The store does not validate tree links, ownership or depth, and is not yet wired to the volatile tree. It is an experimental page transaction layer, not a finished database.

## Immutable bulk page tree prototype
`BulkTree` builds sorted, unique integer-key rows into linked checked leaf pages and checked internal pages in one `PageStore` frame. It rejects invalid rows, fanout outside 3–510, and datasets exceeding the 64-page frame before committing. The empty tree is a single leaf. It only builds into an empty store: there are no incremental inserts, deletes, splits, checkpoints, SQL, or multi-frame builds. It is not the mutable volatile prototype above.

`select` either scans the leaf chain from page zero or descends separators then follows links for an inclusive range. Results include visited page IDs, LRU hits, calls to `PageStore.read`, and elapsed nanoseconds. A file-read call is not necessarily a physical disk read: the OS may cache it. The optional 0–64-page cache is per tree object and clears when capacity or store generation changes; it does not model an OS cache. `verify` explicitly walks the tree and checks ownership, depth, separators, ordering and leaf links. It is not automatically run for each query, and arbitrary direct `PageStore` commits can violate tree invariants. The store assumptions and recovery limits above still apply.

The tests build 2,002 rows including integer boundaries, compare 500 fixed-seed ranges through both paths with a `TreeMap`, repeat after a normal reopen, check an empty tree and rejection before commit, inspect cache accounting and generation invalidation, and inject an orphan page with a valid checksum to exercise ownership verification. One selective query checks fewer file-read calls for the index than the scan; it is not a general latency claim. The page-store halt tests exercise generic frames separately, not an interrupted bulk-tree build or power loss.

SQLite is used only in tests. Three fixed datasets (128 and 1,400 uniformly spaced keys, and 1,400 keys with 90% dense and 10% sparse) are loaded independently into SQLite and the bulk tree. Twelve inclusive ranges per dataset compare complete ordered key/value results through both scan and index paths. Values are synthetic ASCII; this is not a SQLite performance or durability comparison. The test fails if sqlite3 is unavailable.

## Local page experiment

Run `sh run experiment`, then open `docs/index.html`. The command runs the checks and exports decoded page summaries and actual scan/index observations from a verified 1,400-row uniform snapshot. Four fixed inclusive ranges cover one row to all rows. Both query paths must match the complete expected row list before export. The page shows ordered visits, unique pages, buffer hits, file-read calls and one elapsed sample for a cleared or immediately repeated query in an eight-page LRU.

Clearing the application buffer does not clear the operating-system cache; file-read calls are not physical disk reads. Single timings vary with the environment and are not a benchmark. The all-row traversal adds branch visits in this dataset while the selective traversal avoids unrelated leaves; this is a structural comparison, not a general latency crossover. The renderer is local and makes no network requests. It does not make this immutable, bounded snapshot into a mutable SQL database.

The experiment command also checks the renderer against the export with a Node DOM test double (Node is required for this step). It is not a substitute for browser testing.

The recovery comparison is generated by two child-JVM halts at `half-log-written` and `after-page-0`. It records raw page bytes and WAL length before reopening and checks pages, root and WAL length after recovery. The new frame did not return to its caller; it may nevertheless be recovered if complete. These process halts do not establish power-loss behavior. See `PageStoreChecks` for additional halt boundaries and the WAL/frame caveats above.

The recovery cards step through callbacks captured after actual redo page writes, root updates, tail truncation and final page-file force in the two generated process-halt cases. The export asserts event order and page images; it does not simulate power loss or prove tree recovery. `test/replay.cjs` checks the control sequence with a DOM double.
