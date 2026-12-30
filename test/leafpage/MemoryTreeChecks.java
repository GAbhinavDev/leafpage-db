package leafpage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import static leafpage.LeafPage.Row;

public final class MemoryTreeChecks {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected rejection");
    }
    private static List<Row> expected(TreeMap<Integer, String> map, int lo, int hi) {
        List<Row> rows = new ArrayList<>();
        if (lo <= hi) map.subMap(lo, true, hi, true).forEach((k, v) -> rows.add(new Row(k, v)));
        return rows;
    }
    private static void compare(MemoryTree tree, TreeMap<Integer, String> map, int lo, int hi) {
        List<Row> want = expected(map, lo, hi);
        check(tree.select(false, lo, hi).rows().equals(want), "scan " + lo + ".." + hi);
        check(tree.select(true, lo, hi).rows().equals(want), "index " + lo + ".." + hi);
    }
    public static void main(String[] args) {
        MemoryTree empty = new MemoryTree(3);
        check(empty.verify() == 1, "empty height");
        compare(empty, new TreeMap<>(), Integer.MIN_VALUE, Integer.MAX_VALUE);
        check(empty.select(true, 2, 1).visits().isEmpty(), "reversed range");
        MemoryTree large = new MemoryTree(3);
        large.insert(1, "a".repeat(2000));
        large.insert(3, "c".repeat(2000));
        large.insert(2, "b".repeat(4068)); // needs three leaf groups
        check(large.verify() == 2, "three-way split");
        List<Row> before = large.select(false, 1, 3).rows();
        rejects(() -> large.insert(2, "duplicate"));
        rejects(() -> large.insert(4, "z".repeat(4069)));
        rejects(() -> large.insert(4, String.valueOf((char) 0xd800)));
        check(large.select(false, 1, 3).rows().equals(before), "rejection changed data");
        large.verify();
        MemoryTree tree = new MemoryTree(4);
        TreeMap<Integer, String> reference = new TreeMap<>();
        List<Integer> keys = new ArrayList<>();
        for (int i = 0; i < 10000; i++) keys.add(i * 2 - 10000);
        Collections.shuffle(keys, new Random(0x1eafcafeL));
        int count = 0;
        for (int key : keys) {
            String value = "row:" + key + ":" + "x".repeat(Math.floorMod(key, 117));
            tree.insert(key, value);
            reference.put(key, value);
            if (++count % 1000 == 0) tree.verify();
        }
        tree.insert(Integer.MIN_VALUE, "min");
        tree.insert(Integer.MAX_VALUE, "max");
        reference.put(Integer.MIN_VALUE, "min");
        reference.put(Integer.MAX_VALUE, "max");
        check(tree.verify() >= 3, "branch split not exercised");
        compare(tree, reference, Integer.MIN_VALUE, Integer.MAX_VALUE);
        compare(tree, reference, Integer.MIN_VALUE, Integer.MIN_VALUE);
        compare(tree, reference, Integer.MAX_VALUE, Integer.MAX_VALUE);
        compare(tree, reference, 1, 0);
        Random random = new Random(0x51ec7L);
        for (int i = 0; i < 500; i++) {
            int a = random.nextInt(24000) - 12000;
            int b = random.nextInt(24000) - 12000;
            compare(tree, reference, Math.min(a, b), Math.max(a, b));
        }
        int scan = tree.select(false, 0, 0).visits().size();
        int index = tree.select(true, 0, 0).visits().size();
        check(index < scan, "narrow traversal should visit fewer nodes in this dataset");
        System.out.println("PASS volatile tree: 10000 shuffled inserts, splits, links and 500 ranges");
    }
}
