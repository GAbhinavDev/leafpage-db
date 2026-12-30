package leafpage;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import java.util.zip.CRC32C;
import static leafpage.LeafPage.*;

public final class LeafPageChecks {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected rejection");
    }
    private static void seal(byte[] page) {
        CRC32C crc = new CRC32C();
        crc.update(page, 0, SIZE - 4);
        ByteBuffer.wrap(page).putInt(SIZE - 4, (int) crc.getValue());
    }
    private static void badPage(Consumer<ByteBuffer> mutation) {
        byte[] page = encode(new Leaf(-1, List.of(new Row(1, "x"))));
        mutation.accept(ByteBuffer.wrap(page));
        seal(page);
        rejects(() -> decode(page));
    }
    public static void main(String[] args) throws Exception {
        Leaf empty = new Leaf(-1, List.of());
        check(decode(encode(empty)).equals(empty), "empty");
        Leaf example = new Leaf(7, List.of(new Row(Integer.MIN_VALUE, ""), new Row(0, "café"), new Row(Integer.MAX_VALUE, "seat")));
        byte[] page = encode(example);
        check(page.length == SIZE, "size");
        check(decode(page).equals(example), "roundtrip");
        check(Arrays.equals(page, encode(decode(page))), "canonical encoding");
        Path file = Files.createTempFile("leafpage-check", ".page");
        try {
            Files.write(file, page);
            check(decode(Files.readAllBytes(file)).equals(example), "file roundtrip");
        } finally { Files.deleteIfExists(file); }
        Leaf full = new Leaf(-1, List.of(new Row(4, "a".repeat(4068))));
        check(decode(encode(full)).equals(full), "exact fit");
        rejects(() -> encode(new Leaf(-1, List.of(new Row(4, "a".repeat(4069))))));
        rejects(() -> encode(new Leaf(-2, List.of())));
        rejects(() -> encode(new Leaf(-1, List.of(new Row(1, "x"), new Row(1, "y")))));
        rejects(() -> encode(new Leaf(-1, List.of(new Row(2, "x"), new Row(1, "y")))));
        rejects(() -> encode(new Leaf(-1, List.of(new Row(1, "\uD800")))));
        rejects(() -> decode(new byte[SIZE - 1]));
        byte[] flipped = page.clone();
        flipped[42] ^= 1;
        rejects(() -> decode(flipped));
        badPage(b -> b.putInt(0, 0));
        badPage(b -> b.putInt(4, 2));
        badPage(b -> b.putInt(8, -2));
        badPage(b -> b.putInt(12, -1));
        badPage(b -> b.putInt(12, 510));
        badPage(b -> b.putInt(20, -1));
        badPage(b -> b.putInt(20, SIZE));
        badPage(b -> b.put(24, (byte) 0xff));
        badPage(b -> b.put(25, (byte) 1));
        byte[] duplicate = encode(new Leaf(-1, List.of(new Row(1, "x"), new Row(2, "y"))));
        ByteBuffer.wrap(duplicate).putInt(25, 1);
        seal(duplicate);
        rejects(() -> decode(duplicate));
        List<Row> mutable = new ArrayList<>();
        Leaf snapshot = new Leaf(-1, mutable);
        mutable.add(new Row(1, "later"));
        check(snapshot.rows().isEmpty(), "defensive copy");
        byte[] singleBit = page.clone();
        for (int i = 0; i < SIZE; i++) {
            singleBit[i] ^= 1;
            rejects(() -> decode(singleBit));
            singleBit[i] ^= 1;
        }
        Random random = new Random(0x1eafL);
        for (int trial = 0; trial < 1000; trial++) {
            List<Row> rows = new ArrayList<>();
            int count = random.nextInt(40);
            int key = -1000;
            for (int i = 0; i < count; i++) {
                key += 1 + random.nextInt(10);
                rows.add(new Row(key, "v" + random.nextInt() + "é"));
            }
            Leaf input = new Leaf(trial, rows);
            byte[] encoded = encode(input);
            check(decode(encoded).equals(input), "seeded roundtrip " + trial);
            check(Arrays.equals(encoded, encode(decode(encoded))), "seeded canonical " + trial);
        }
        System.out.println("PASS leaf codec: boundaries, corruption, malformed pages and 1000 seeded roundtrips");
    }
}
