# LeafPage

An early local foundation for an embedded Java 21 database experiment. This repository currently contains only a 4 KiB leaf-page codec and its tests; it is not yet a database.

## Run

With a JDK 21 or newer, run `sh run test`. No dependencies are downloaded. The test writes and deletes one temporary page file and compiles into the ignored `build/` directory.

## Page format (version 1)

Four big-endian 32-bit fields hold magic, version, next-page ID (-1 means none), and row count. Each sorted, unique integer key is followed by a 32-bit byte length and strict UTF-8 bytes. Unused bytes are zero. The final four bytes hold CRC32C over the preceding 4092 bytes. A page may contain at most 509 empty rows or one 4068-byte value. Larger values are rejected rather than split.

The decoder rejects wrong length, checksum, format, order, lengths, UTF-8 and nonzero padding. CRC detects accidental corruption, not malicious modification. Page-level validation cannot establish link or tree consistency.

The checks include exact capacity, invalid inputs, one bit flipped at each byte offset, malformed pages with recomputed checksums, file roundtrip and 1000 seeded valid-page roundtrips (seed 0x1eaf). They do not establish crash durability.

## Not implemented

Allocation, B+ tree insertion and split, page storage, WAL and recovery, SQL, scans, instrumentation, benchmarks, and a browser replay remain. No remote or deployment is configured.
