package leafpage;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.CRC32C;
import static leafpage.WalFrame.*;
public final class WalFrameChecks {
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }
    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected rejection");
    }
    private static int crc(byte[] b, int n) {
        CRC32C c = new CRC32C(); c.update(b, 0, n); return (int)c.getValue();
    }
    private static void seal(byte[] b) {
        ByteBuffer.wrap(b).putInt(b.length - 4, crc(b, b.length - 4));
    }
    public static void main(String[] args) {
        byte[] leaf = LeafPage.encode(new LeafPage.Leaf(-1, List.of(new LeafPage.Row(7, "A"))));
        byte[] branch = InternalPage.encode(new InternalPage.Page(List.of(7), List.of(1, 2)));
        Frame frame = new Frame(3, List.of(new Update(1, leaf), new Update(3, branch)));
        byte[] bytes = encode(frame);
        Frame decoded = decode(bytes);
        check(decoded.root() == 3 && decoded.updates().size() == 2, "roundtrip metadata");
        check(Arrays.equals(decoded.updates().get(0).image(), leaf), "roundtrip leaf");
        check(Arrays.equals(decoded.updates().get(1).image(), branch), "roundtrip branch");
        byte[] exposed = decoded.updates().get(0).image(); exposed[0] ^= 1;
        check(Arrays.equals(decoded.updates().get(0).image(), leaf), "defensive copy");
        for (int n = 0; n < bytes.length; n++) {
            byte[] prefix = Arrays.copyOf(bytes, n);
            if (n < 20) check(expectedLength(prefix) == -1, "short header");
            else check(expectedLength(prefix) == bytes.length, "bounded length");
            rejects(() -> decode(prefix));
        }
        for (int i = 0; i < bytes.length; i++) {
            byte[] corrupt = bytes.clone(); corrupt[i] ^= 1;
            rejects(() -> decode(corrupt));
        }
        byte[] badCount = bytes.clone(); ByteBuffer.wrap(badCount).putInt(24, 1); seal(badCount);
        rejects(() -> decode(badCount));
        byte[] duplicate = bytes.clone(); ByteBuffer.wrap(duplicate).putInt(28 + 4100, 1); seal(duplicate);
        rejects(() -> decode(duplicate));
        byte[] badPage = bytes.clone(); badPage[32] ^= 1; seal(badPage);
        rejects(() -> decode(badPage));
        rejects(() -> encode(new Frame(-1, List.of(new Update(1, leaf)))));
        rejects(() -> encode(new Frame(1, List.of())));
        rejects(() -> encode(new Frame(1, List.of(new Update(1, leaf), new Update(1, leaf)))));
        rejects(() -> encode(new Frame(1, List.of(new Update(1, new byte[4096])))));
        byte[] malformed = bytes.clone(); ByteBuffer.wrap(malformed).putInt(8, Integer.MAX_VALUE);
        ByteBuffer.wrap(malformed).putInt(12, ~Integer.MAX_VALUE).putInt(16, crc(malformed, 16));
        rejects(() -> expectedLength(malformed));
        System.out.println("PASS WAL frame: every cut and bit flip, bounded and malformed inputs");
    }
}
