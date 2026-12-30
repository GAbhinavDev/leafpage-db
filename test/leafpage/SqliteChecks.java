package leafpage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static leafpage.LeafPage.Row;
public final class SqliteChecks {
    private static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    private static void runCase(Path base, String name, int size, boolean skew) throws Exception {
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            int key = skew && i >= size * 9 / 10 ? 1000000 + (i - size * 9 / 10) * 1000 : (skew ? i : i * 10);
            rows.add(new Row(key, "v" + i + "x".repeat(64)));
        }
        int[][] ranges = {{0,0}, {0,10}, {0,1000}, {0,50000}, {-10,-1}, {1,1},
            {100000,1000000}, {0,1399}, {1300,1500}, {1000000,1140000},
            {Integer.MIN_VALUE,Integer.MAX_VALUE}, {99,1}};
        StringBuilder sql = new StringBuilder(".bail on\nCREATE TABLE t(k INTEGER PRIMARY KEY, v TEXT NOT NULL);\nBEGIN;\n");
        for (Row row : rows) sql.append("INSERT INTO t VALUES(").append(row.key()).append(",'").append(row.value()).append("');\n");
        sql.append("COMMIT;\n");
        StringBuilder expected = new StringBuilder();
        try (PageStore store = PageStore.open(base.resolve(name))) {
            BulkTree tree = new BulkTree(store); tree.build(rows, 4); tree.verify();
            for (int i = 0; i < ranges.length; i++) {
                int low = ranges[i][0], high = ranges[i][1];
                List<Row> scan = tree.select(false, low, high, 0).rows();
                List<Row> index = tree.select(true, low, high, 0).rows();
                check(scan.equals(index), name + " paths " + i);
                expected.append("Q").append(i).append('\n');
                for (Row row : scan) expected.append(row.key()).append('|').append(row.value()).append('\n');
                sql.append(".print Q").append(i).append("\nSELECT k,v FROM t WHERE k BETWEEN ")
                    .append(low).append(" AND ").append(high).append(" ORDER BY k;\n");
            }
        }
        Path script = base.resolve(name + ".sql"), out = base.resolve(name + ".out"), err = base.resolve(name + ".err");
        Files.writeString(script, sql.toString());
        Process process = new ProcessBuilder("sqlite3", ":memory:").redirectInput(script.toFile())
            .redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) { process.destroyForcibly(); throw new AssertionError("SQLite timeout"); }
        check(process.exitValue() == 0, "SQLite failed: " + Files.readString(err));
        check(Files.readString(out).equals(expected.toString()), name + " differs from SQLite");
    }
    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("leaf-sqlite-check-");
        try {
            runCase(base, "small-uniform", 128, false);
            runCase(base, "large-uniform", 1400, false);
            runCase(base, "large-skew", 1400, true);
            System.out.println("PASS SQLite reference: three fixed datasets, 12 ranges each, scan and index");
        } finally {
            try (var paths = Files.walk(base)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
