package leafpage;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32C;
import static leafpage.InternalPage.Page;

public final class InternalPageChecks {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected rejection");
    }
    private static void roundtrip(Page page) {
        check(InternalPage.decode(InternalPage.encode(page)).equals(page), "roundtrip");
    }
    private static byte[] altered(byte[] original, int offset, int value) {
        byte[] bytes = original.clone();
        ByteBuffer.wrap(bytes).putInt(offset, value);
        CRC32C crc = new CRC32C();
        crc.update(bytes, 0, 4092);
        ByteBuffer.wrap(bytes).putInt(4092, (int) crc.getValue());
        return bytes;
    }
    public static void main(String[] args) {
        roundtrip(new Page(List.of(), List.of(0)));
        roundtrip(new Page(List.of(Integer.MIN_VALUE, Integer.MAX_VALUE), List.of(2, 1, 0)));
        rejects(() -> InternalPage.encode(new Page(List.of(), List.of())));
        rejects(() -> InternalPage.encode(new Page(List.of(1), List.of(0))));
        rejects(() -> InternalPage.encode(new Page(List.of(1, 1), List.of(0, 1, 2))));
        rejects(() -> InternalPage.encode(new Page(List.of(1), List.of(0, 0))));
        rejects(() -> InternalPage.encode(new Page(List.of(), List.of(-1))));
        rejects(() -> InternalPage.decode(new byte[4095]));
        List<Integer> keys = new ArrayList<>();
        List<Integer> children = new ArrayList<>();
        for (int i = 0; i < 510; i++) {
            children.add(i);
            if (i > 0) keys.add(i - 255);
        }
        Page full = new Page(keys, children);
        roundtrip(full);
        List<Integer> tooManyKeys = new ArrayList<>(keys);
        List<Integer> tooManyChildren = new ArrayList<>(children);
        tooManyKeys.add(999);
        tooManyChildren.add(510);
        rejects(() -> InternalPage.encode(new Page(tooManyKeys, tooManyChildren)));
        byte[] encoded = InternalPage.encode(full);
        for (int i = 0; i < encoded.length; i++) {
            byte[] changed = encoded.clone();
            changed[i] ^= 1;
            rejects(() -> InternalPage.decode(changed));
        }
        byte[] small = InternalPage.encode(new Page(List.of(-10, 10), List.of(1, 2, 3)));
        rejects(() -> InternalPage.decode(altered(small, 0, 0)));
        rejects(() -> InternalPage.decode(altered(small, 4, 2)));
        rejects(() -> InternalPage.decode(altered(small, 8, 0)));
        rejects(() -> InternalPage.decode(altered(small, 8, 511)));
        rejects(() -> InternalPage.decode(altered(small, 12, -1)));
        rejects(() -> InternalPage.decode(altered(small, 20, 1)));
        rejects(() -> InternalPage.decode(altered(small, 24, -10)));
        rejects(() -> InternalPage.decode(altered(small, 32, 1)));
        Random random = new Random(0x1a7eL);
        for (int trial = 0; trial < 1000; trial++) {
            int n = 1 + random.nextInt(510);
            List<Integer> ks = new ArrayList<>();
            List<Integer> cs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                cs.add(i);
                if (i > 0) ks.add(i - 255);
            }
            Collections.shuffle(cs, random);
            roundtrip(new Page(ks, cs));
        }
        System.out.println("PASS internal codec: boundaries, corruption, malformed pages and 1000 roundtrips");
    }
}
