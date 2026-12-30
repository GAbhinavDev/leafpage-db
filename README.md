# LeafPage

An early local foundation for an embedded Java 21 database experiment. This repository contains a checked 4 KiB leaf codec and a volatile B+ tree prototype; it is not yet a database.

## Run

With JDK 21 or newer, run `sh run test`. No dependencies are downloaded. The tests use a temporary page file, delete it, and compile to the ignored `build/` directory.

## Page format (version 1)

Four big-endian 32-bit fields hold magic, version, next-page ID (-1 means none), and row count. Each sorted, unique integer key is followed by a 32-bit byte length and strict UTF-8 bytes. Unused bytes are zero. The final four bytes hold CRC32C over the preceding 4092 bytes. A page may contain at most 509 empty rows or one 4068-byte value. Larger values are rejected.

The decoder rejects wrong length, checksum, format, order, lengths, UTF-8 and nonzero padding. CRC detects accidental corruption, not malicious modification. Page-level validation cannot establish link or tree consistency.

## Volatile tree prototype

`MemoryTree` inserts unique integer keys into linked leaves and splits leaves by encoded size. Internal nodes route by the minimum key of each child and split by a configurable fanout. `verify()` checks unique IDs, equal leaf depth, sorted rows, leaf links and encodability. It has no deletion, concurrency control or minimum occupancy guarantee. Nodes and rows are Java objects; branches are not serialized, and nothing survives process exit.

Selection can start at the first leaf or descend the index, then follow links. Its visit list counts in-memory nodes, not physical disk reads or buffer hits. The scan visits every leaf. It is not an EXPLAIN implementation.

Tests compare both selection paths with a TreeMap after 10,000 seeded shuffled inserts plus boundary keys, across 500 seeded ranges. They cover a three-way leaf split caused by an oversized-to-pair row, duplicate and malformed input rejection, and tree invariants. This is a bounded local test, not evidence of persistence or crash recovery.

## Not implemented

Disk-backed allocation and tree pages, write-ahead log and recovery, SQL, physical-read instrumentation, benchmarks and the browser replay remain. No remote or deployment is configured.

## Internal page codec (version 1)

A distinct magic, version and child count precede the first nonnegative child ID, followed by increasing 32-bit separators and their right-child IDs. One to 510 distinct child IDs fit. Padding is zero and the final four bytes hold CRC32C. Decoding checks those local constraints and rejects corruption; it cannot validate child pages, separator minima, ownership or cycles. The volatile tree does not yet use this codec. The internal codec test covers both capacity boundaries, one flipped bit at every byte, malformed pages with recomputed checksums, and 1000 seeded roundtrips.

## Transaction frame prototype
`WalFrame` is a pure codec for a bounded batch of up to 64 distinct page images and a root ID. It checks a length/complement and CRC32C-protected header before allocating, validates both frame and page checksums and rejects malformed pages. A full frame has its own CRC32C; it is not a cryptographic authenticity check. `sh run test` tests every cut and single-bit flip of one two-page frame, malformed fields and defensive copies. This is format work only: it does not write a WAL, commit a transaction, recover a tree or guarantee durability.
