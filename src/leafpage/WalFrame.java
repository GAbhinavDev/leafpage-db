package leafpage;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32C;

/** Pure transaction frame codec. It does not perform I/O or commit anything. */
public final class WalFrame {
    private static final int MAGIC = 0x4c505731;
    private static final int VERSION = 1;
    public static final int HEADER = 20;
    private static final int IMAGE = 4 + 4096;
    private static final int BASE = 32;
    public static final int MAX_UPDATES = 64;
    private WalFrame() {}
    public record Update(int id, byte[] image) {
        public Update { image = Objects.requireNonNull(image).clone(); }
        @Override public byte[] image() { return image.clone(); }
    }
    public record Frame(int root, List<Update> updates) {
        public Frame { updates = List.copyOf(updates); }
    }
    public static byte[] encode(Frame frame) {
        validate(Objects.requireNonNull(frame));
        int length = BASE + IMAGE * frame.updates().size();
        byte[] bytes = new byte[length];
        ByteBuffer b = ByteBuffer.wrap(bytes);
        b.putInt(MAGIC).putInt(VERSION).putInt(length).putInt(~length);
        b.putInt(crc(bytes, 16));
        b.putInt(frame.root()).putInt(frame.updates().size());
        for (Update update : frame.updates()) b.putInt(update.id()).put(update.image());
        b.putInt(crc(bytes, length - 4));
        return bytes;
    }
    /** -1 for a short header; a complete malformed header throws. */
    public static int expectedLength(byte[] prefix) {
        Objects.requireNonNull(prefix);
        if (prefix.length < HEADER) return -1;
        ByteBuffer b = ByteBuffer.wrap(prefix);
        int magic = b.getInt(), version = b.getInt(), length = b.getInt(), inverse = b.getInt();
        int headerCrc = b.getInt();
        if (magic != MAGIC || version != VERSION || inverse != ~length || headerCrc != crc(prefix, 16))
            throw new IllegalArgumentException("bad frame header");
        if (length < BASE + IMAGE || length > BASE + IMAGE * MAX_UPDATES ||
                (length - BASE) % IMAGE != 0)
            throw new IllegalArgumentException("bad frame length");
        return length;
    }
    public static Frame decode(byte[] bytes) {
        int length = expectedLength(bytes);
        if (length == -1 || bytes.length != length) throw new IllegalArgumentException("incomplete frame");
        ByteBuffer b = ByteBuffer.wrap(bytes);
        if (b.getInt(length - 4) != crc(bytes, length - 4)) throw new IllegalArgumentException("bad frame checksum");
        b.position(HEADER);
        int root = b.getInt(), count = b.getInt();
        if (count != (length - BASE) / IMAGE) throw new IllegalArgumentException("update count");
        List<Update> updates = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int id = b.getInt();
            byte[] image = new byte[4096];
            b.get(image);
            updates.add(new Update(id, image));
        }
        Frame frame = new Frame(root, updates);
        validate(frame);
        return frame;
    }
    private static void validate(Frame frame) {
        if (frame.root() < 0 || frame.updates().isEmpty() || frame.updates().size() > MAX_UPDATES)
            throw new IllegalArgumentException("frame bounds");
        HashSet<Integer> ids = new HashSet<>();
        for (Update update : frame.updates()) {
            if (update.id() < 0 || !ids.add(update.id())) throw new IllegalArgumentException("page ID");
            byte[] image = update.image();
            if (image.length != 4096) throw new IllegalArgumentException("page size");
            try { LeafPage.decode(image); }
            catch (IllegalArgumentException notLeaf) { InternalPage.decode(image); }
        }
    }
    private static int crc(byte[] bytes, int length) {
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }
}
