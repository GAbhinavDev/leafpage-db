package leafpage;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32C;

/** Fixed-size leaf codec; no allocation, tree or durability protocol yet. */
public final class LeafPage {
    public static final int SIZE = 4096;
    private static final int END = SIZE - Integer.BYTES;
    private static final int MAGIC = 0x4c465031; // LFP1
    private static final int VERSION = 1;
    private static final int HEADER = 16;
    private LeafPage() {}

    public record Row(int key, String value) {
        public Row { Objects.requireNonNull(value); }
    }
    public record Leaf(int next, List<Row> rows) {
        public Leaf { rows = List.copyOf(rows); }
    }

    public static byte[] encode(Leaf leaf) {
        Objects.requireNonNull(leaf);
        if (leaf.next() < -1) throw new IllegalArgumentException("invalid next page");
        if (leaf.rows().size() > (END - HEADER) / 8) throw new IllegalArgumentException("too many rows");
        byte[] out = new byte[SIZE];
        ByteBuffer b = ByteBuffer.wrap(out);
        b.putInt(MAGIC).putInt(VERSION).putInt(leaf.next()).putInt(leaf.rows().size());
        boolean first = true;
        int previous = 0;
        for (Row row : leaf.rows()) {
            if (!first && row.key() <= previous) throw new IllegalArgumentException("keys must increase");
            first = false;
            previous = row.key();
            ByteBuffer value = utf8(row.value());
            if (value.remaining() > END - b.position() - 8) throw new IllegalArgumentException("page full");
            b.putInt(row.key()).putInt(value.remaining()).put(value);
        }
        b.putInt(END, checksum(out));
        return out;
    }

    public static Leaf decode(byte[] bytes) {
        Objects.requireNonNull(bytes);
        if (bytes.length != SIZE) throw new IllegalArgumentException("wrong page size");
        ByteBuffer b = ByteBuffer.wrap(bytes);
        if (b.getInt(END) != checksum(bytes)) throw new IllegalArgumentException("bad checksum");
        if (b.getInt() != MAGIC || b.getInt() != VERSION) throw new IllegalArgumentException("page format");
        int next = b.getInt();
        int count = b.getInt();
        if (next < -1 || count < 0 || count > (END - HEADER) / 8) throw new IllegalArgumentException("page header");
        List<Row> rows = new ArrayList<>(count);
        int previous = 0;
        for (int i = 0; i < count; i++) {
            if (b.position() > END - 8) throw new IllegalArgumentException("truncated row");
            int key = b.getInt();
            int length = b.getInt();
            if (i > 0 && key <= previous) throw new IllegalArgumentException("keys must increase");
            previous = key;
            if (length < 0 || length > END - b.position()) throw new IllegalArgumentException("row length");
            String value;
            try {
                value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, b.position(), length)).toString();
            } catch (CharacterCodingException e) {
                throw new IllegalArgumentException("invalid UTF-8", e);
            }
            b.position(b.position() + length);
            rows.add(new Row(key, value));
        }
        while (b.position() < END) {
            if (b.get() != 0) throw new IllegalArgumentException("nonzero padding");
        }
        return new Leaf(next, rows);
    }

    private static ByteBuffer utf8(String value) {
        try {
            return StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(value));
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("invalid string", e);
        }
    }

    private static int checksum(byte[] bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, END);
        return (int) crc.getValue();
    }
}
