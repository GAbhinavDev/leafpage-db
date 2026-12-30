package leafpage;
import java.nio.file.*;
import java.util.*;
import static leafpage.LeafPage.*;
public final class Experiment {
    private static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    private static void result(StringBuilder out, BulkTree.Result r) {
        out.append("{\"rows\":").append(r.rows().size()).append(",\"visits\":").append(r.visits())
            .append(",\"hits\":").append(r.hits()).append(",\"reads\":").append(r.fileReads())
            .append(",\"nanos\":").append(r.nanos()).append("}");
    }
    private static void pair(StringBuilder out, BulkTree tree, boolean indexed, int low, int high, List<Row> expected) throws Exception {
        tree.clearCache();
        BulkTree.Result cold = tree.select(indexed, low, high, 8);
        BulkTree.Result warm = tree.select(indexed, low, high, 8);
        check(cold.rows().equals(expected) && warm.rows().equals(expected), "result mismatch");
        out.append("{\"cold\":"); result(out, cold); out.append(",\"warm\":"); result(out, warm); out.append("}");
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("output path required");
        Path base = Files.createTempDirectory("leaf-experiment-");
        try {
            List<Row> rows = new ArrayList<>();
            for (int i = 0; i < 1400; i++) rows.add(new Row(i * 10, "v" + i + "x".repeat(64)));
            StringBuilder out = new StringBuilder("window.LEAF_RUN = {");
            try (PageStore store = PageStore.open(base.resolve("pages"))) {
                BulkTree tree = new BulkTree(store); tree.build(rows, 4);
                int height = tree.verify();
                out.append("\"root\":").append(store.root()).append(",\"height\":").append(height).append(",\"pages\":[");
                boolean first = true;
                for (int id : new TreeSet<>(store.pageIds())) {
                    if (!first) out.append(','); first = false;
                    byte[] bytes = store.read(id);
                    Leaf leaf = null;
                    try { leaf = LeafPage.decode(bytes); } catch (IllegalArgumentException notLeaf) { }
                    if (leaf != null) {
                        out.append("{\"id\":").append(id).append(",\"kind\":\"leaf\",\"count\":").append(leaf.rows().size())
                            .append(",\"first\":").append(leaf.rows().get(0).key()).append(",\"last\":")
                            .append(leaf.rows().get(leaf.rows().size()-1).key()).append(",\"next\":").append(leaf.next()).append("}");
                    } else {
                        InternalPage.Page branch = InternalPage.decode(bytes);
                        out.append("{\"id\":").append(id).append(",\"kind\":\"branch\",\"keys\":")
                            .append(branch.keys()).append(",\"children\":").append(branch.children()).append("}");
                    }
                }
                out.append("],\"cases\":[");
                int[][] ranges = {{7000,7000}, {6300,7690}, {3500,10490}, {0,13990}};
                String[] labels = {"One row", "10%", "Half", "All rows"};
                for (int i = 0; i < ranges.length; i++) {
                    int low = ranges[i][0], high = ranges[i][1];
                    List<Row> expected = rows.stream().filter(r -> r.key() >= low && r.key() <= high).toList();
                    if (i > 0) out.append(',');
                    out.append("{\"label\":\"").append(labels[i]).append("\",\"low\":").append(low).append(",\"high\":").append(high).append(",\"scan\":");
                    pair(out, tree, false, low, high, expected);
                    out.append(",\"index\":"); pair(out, tree, true, low, high, expected); out.append("}");
                }
                out.append("]};\n");
            }
            Files.writeString(Path.of(args[0]), out.toString());
            System.out.println("PASS page experiment: verified pages and equal cold/warm results");
        } finally {
            try (var paths = Files.walk(base)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
