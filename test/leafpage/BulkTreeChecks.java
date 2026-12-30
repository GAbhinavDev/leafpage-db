package leafpage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static leafpage.LeafPage.*;
import static leafpage.WalFrame.*;
public final class BulkTreeChecks {
    private static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    interface Action { void run() throws Exception; }
    private static void invalid(Action a) throws Exception {
        try { a.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected invalid input");
    }
    private static void broken(BulkTree tree) throws Exception {
        try { tree.verify(); } catch (IOException expected) { return; }
        throw new AssertionError("invariant not detected");
    }
    private static List<Row> expected(TreeMap<Integer,String> ref, int low, int high) {
        if (low > high) return List.of();
        List<Row> rows = new ArrayList<>();
        ref.subMap(low, true, high, true).forEach((k,v) -> rows.add(new Row(k,v)));
        return rows;
    }
    private static void compare(BulkTree tree, TreeMap<Integer,String> ref) throws Exception {
        check(tree.verify() >= 3, "multi-level tree");
        Random random = new Random(0x1EAFL);
        for (int i = 0; i < 500; i++) {
            int a = random.nextInt(8001) - 4000, b = random.nextInt(8001) - 4000;
            int low = Math.min(a,b), high = Math.max(a,b);
            List<Row> want = expected(ref, low, high);
            check(tree.select(false, low, high, 64).rows().equals(want), "scan " + i);
            check(tree.select(true, low, high, 64).rows().equals(want), "index " + i);
        }
        check(tree.select(true, 2, 1, 0).rows().isEmpty(), "reversed bounds");
        check(tree.select(true, Integer.MIN_VALUE, Integer.MAX_VALUE, 0).rows().equals(expected(ref, Integer.MIN_VALUE, Integer.MAX_VALUE)), "boundary keys");
        tree.clearCache();
        BulkTree.Result cold = tree.select(true, 0, 0, 64);
        BulkTree.Result warm = tree.select(true, 0, 0, 64);
        check(cold.hits() == 0 && cold.fileReads() == cold.visits().size(), "cold accounting");
        check(warm.hits() > 0 && warm.hits() + warm.fileReads() == warm.visits().size(), "warm accounting");
        tree.clearCache();
        BulkTree.Result scan = tree.select(false, 0, 0, 0);
        BulkTree.Result index = tree.select(true, 0, 0, 0);
        check(index.fileReads() < scan.fileReads(), "selective index reads fewer pages");
    }
    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("bulk-tree-check-");
        try {
            TreeMap<Integer,String> ref = new TreeMap<>();
            ref.put(Integer.MIN_VALUE, "min"); ref.put(Integer.MAX_VALUE, "max");
            for (int i = 0; i < 2000; i++) ref.put((i - 1000) * 3, "é" + "x".repeat(55) + i);
            List<Row> rows = expected(ref, Integer.MIN_VALUE, Integer.MAX_VALUE);
            Path data = base.resolve("data");
            try (PageStore store = PageStore.open(data)) {
                BulkTree tree = new BulkTree(store);
                invalid(() -> tree.build(rows, 2));
                invalid(() -> tree.build(List.of(new Row(2,"b"), new Row(1,"a")), 4));
                invalid(() -> tree.build(List.of(new Row(1,"a"), new Row(1,"b")), 4));
                invalid(() -> tree.build(List.of(new Row(1,"x".repeat(5000))), 4));
                List<Row> tooLarge = new ArrayList<>();
                for (int i = 0; i < 3000; i++) tooLarge.add(new Row(i, "x".repeat(200)));
                invalid(() -> tree.build(tooLarge, 4));
                check(store.root() == -1 && store.pageIds().isEmpty(), "rejection is before commit");
                tree.build(rows, 4);
                compare(tree, ref);
                try { tree.build(rows, 4); throw new AssertionError("second build"); }
                catch (IllegalStateException expected) { }
            }
            try (PageStore reopened = PageStore.open(data)) { compare(new BulkTree(reopened), ref); }
            try (PageStore store = PageStore.open(base.resolve("empty"))) {
                BulkTree tree = new BulkTree(store); tree.build(List.of(), 4);
                check(tree.verify() == 1 && tree.select(true, -1, 1, 0).rows().isEmpty(), "empty tree");
            }
            try (PageStore store = PageStore.open(base.resolve("changed"))) {
                BulkTree tree = new BulkTree(store); tree.build(List.of(new Row(7,"old")), 4);
                check(tree.select(true, 7, 7, 64).rows().equals(List.of(new Row(7,"old"))), "initial");
                check(tree.select(true, 7, 7, 64).hits() > 0, "cached");
                byte[] changed = LeafPage.encode(new Leaf(-1, List.of(new Row(7,"new"))));
                store.commit(new Frame(0, List.of(new Update(0, changed))));
                check(tree.select(true, 7, 7, 64).rows().equals(List.of(new Row(7,"new"))), "generation invalidation");
                check(tree.verify() == 1, "changed leaf valid");
                store.commit(new Frame(0, List.of(new Update(1, LeafPage.encode(new Leaf(-1, List.of(new Row(8,"orphan"))))))));
                broken(tree);
            }
            System.out.println("PASS bulk tree: seeded scan/index reference, reopen, cache, bounds and invariant");
        } finally {
            try (var paths = Files.walk(base)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
