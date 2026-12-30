package leafpage;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32C;

/** Checked 4 KiB internal page; separators are minima of right children. */
public final class InternalPage {
    public static final int SIZE = 4096;
    private static final int END = SIZE - 4;
    private static final int MAGIC = 0x4c504931;
    private static final int VERSION = 1;
    private static final int MAX_CHILDREN = 510;
    private InternalPage() {}
    public record Page(List<Integer> keys, List<Integer> children) {
        public Page { keys = List.copyOf(keys); children = List.copyOf(children); }
    }
    public static byte[] encode(Page page) {
        validate(Objects.requireNonNull(page));
        byte[] bytes = new byte[SIZE];
        ByteBuffer b = ByteBuffer.wrap(bytes);
        b.putInt(MAGIC).putInt(VERSION).putInt(page.children().size());
        b.putInt(page.children().get(0));
        for (int i = 0; i < page.keys().size(); i++)
            b.putInt(page.keys().get(i)).putInt(page.children().get(i + 1));
        b.putInt(END, checksum(bytes));
        return bytes;
    }
    public static Page decode(byte[] bytes) {
        Objects.requireNonNull(bytes);
        if (bytes.length != SIZE) throw new IllegalArgumentException("wrong page size");
        ByteBuffer b = ByteBuffer.wrap(bytes);
        if (b.getInt(END) != checksum(bytes)) throw new IllegalArgumentException("bad checksum");
        if (b.getInt() != MAGIC || b.getInt() != VERSION) throw new IllegalArgumentException("page format");
        int count = b.getInt();
        if (count < 1 || count > MAX_CHILDREN) throw new IllegalArgumentException("child count");
        List<Integer> keys = new ArrayList<>(count - 1);
        List<Integer> children = new ArrayList<>(count);
        children.add(b.getInt());
        for (int i = 1; i < count; i++) {
            keys.add(b.getInt());
            children.add(b.getInt());
        }
        while (b.position() < END)
            if (b.get() != 0) throw new IllegalArgumentException("nonzero padding");
        Page page = new Page(keys, children);
        validate(page);
        return page;
    }
    private static void validate(Page page) {
        if (page.children().isEmpty() || page.children().size() > MAX_CHILDREN ||
                page.keys().size() != page.children().size() - 1)
            throw new IllegalArgumentException("child count");
        HashSet<Integer> ids = new HashSet<>();
        for (int id : page.children())
            if (id < 0 || !ids.add(id)) throw new IllegalArgumentException("child ID");
        for (int i = 1; i < page.keys().size(); i++)
            if (page.keys().get(i) <= page.keys().get(i - 1))
                throw new IllegalArgumentException("separator order");
    }
    private static int checksum(byte[] bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, END);
        return (int) crc.getValue();
    }
}
