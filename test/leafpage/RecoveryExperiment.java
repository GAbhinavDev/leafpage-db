package leafpage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static leafpage.WalFrame.*;
public final class RecoveryExperiment {
    private static byte[] leaf(String value) { return LeafPage.encode(new LeafPage.Leaf(-1, List.of(new LeafPage.Row(1, value)))); }
    private static Frame oldFrame() { return new Frame(0, List.of(new Update(0, leaf("old")))); }
    private static Frame newFrame() { return new Frame(1, List.of(new Update(0, leaf("new")), new Update(1, leaf("root")))); }
    private static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    private static String value(byte[] page) { return LeafPage.decode(page).rows().get(0).value(); }
    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("child")) {
            try (PageStore s = PageStore.open(Path.of(args[1]))) {
                s.commit(newFrame(), point -> { if (point.equals(args[2])) Runtime.getRuntime().halt(55); });
            }
            throw new AssertionError("hook not reached");
        }
        if (args.length != 1) throw new IllegalArgumentException("output path required");
        Path base = Files.createTempDirectory("recovery-experiment-");
        try {
            StringBuilder out = new StringBuilder("window.RECOVERY_RUN = [");
            String[] hooks = {"half-log-written", "after-page-0"};
            for (int i = 0; i < hooks.length; i++) {
                Path dir = base.resolve("case" + i);
                try (PageStore s = PageStore.open(dir)) { s.commit(oldFrame()); }
                long before = Files.size(dir.resolve("pages.wal"));
                Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"), RecoveryExperiment.class.getName(), "child", dir.toString(), hooks[i]).inheritIO().start();
                if (!p.waitFor(15, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new AssertionError("child timeout"); }
                check(p.exitValue() == 55, "halt");
                long after = Files.size(dir.resolve("pages.wal"));
                byte[] raw = Files.readAllBytes(dir.resolve("pages.dat"));
                check(raw.length == LeafPage.SIZE, "raw page count");
                String raw0 = value(raw);
                check(raw0.equals(i == 0 ? "old" : "new"), "raw page 0");
                int root; String page0; String page1;
                List<PageStore.RecoveryEvent> events = new ArrayList<>();
                try (PageStore s = PageStore.open(dir, events::add)) {
                    root = s.root(); page0 = value(s.read(0));
                    if (root == 1) page1 = value(s.read(1)); else {
                        try { s.read(1); throw new AssertionError("unexpected page 1"); }
                        catch (java.io.IOException expected) { page1 = "absent"; }
                    }
                }
                check(root == i && page0.equals(i == 0 ? "old" : "new") && page1.equals(i == 0 ? "absent" : "root"), "recovery");
                List<String> actual = events.stream().map(e -> e.action() + ":" + e.page() + ":" + e.root()).toList();
                List<String> expected = i == 0
                    ? List.of("page:0:0", "root:-1:0", "truncate:-1:0", "force:-1:0")
                    : List.of("page:0:0", "root:-1:0", "page:0:1", "page:1:1", "root:-1:1", "force:-1:1");
                check(actual.equals(expected), "recovery event order: " + actual);
                check(value(events.get(0).image()).equals("old"), "old replay image");
                if (i == 1) check(value(events.get(2).image()).equals("new") && value(events.get(3).image()).equals("root"), "new replay images");
                long recovered = Files.size(dir.resolve("pages.wal"));
                if (i == 0) check(recovered == before && after > before, "short tail truncation");
                else check(recovered == after && after > before, "complete frame retained");
                if (i > 0) out.append(',');
                out.append("{\"hook\":\"").append(hooks[i]).append("\",\"walBefore\":").append(before).append(",\"walAtHalt\":").append(after).append(",\"walAfter\":").append(recovered).append(",\"raw0\":\"").append(raw0).append("\",\"raw1\":\"absent\",\"root\":").append(root).append(",\"page0\":\"").append(page0).append("\",\"page1\":\"").append(page1).append("\",\"events\":[");
                for (int j = 0; j < events.size(); j++) {
                    PageStore.RecoveryEvent e = events.get(j);
                    if (j > 0) out.append(',');
                    String label = switch (e.action()) {
                        case "page" -> "Redo page #" + e.page() + " = " + value(e.image()) + " from frame at WAL byte " + e.offset();
                        case "root" -> "Set recovered root to #" + e.root() + " from frame at WAL byte " + e.offset();
                        case "truncate" -> "Truncate incomplete WAL tail at byte " + e.offset();
                        case "force" -> "Force page file (recovered root #" + e.root() + ")";
                        default -> throw new AssertionError("unexpected event");
                    };
                    out.append('\"').append(label).append('\"');
                }
                out.append("]}");
            }
            out.append("];\n"); Files.writeString(Path.of(args[0]), out);
            System.out.println("PASS recovery experiment: two process halts, raw pages and reopened state");
        } finally {
            try (var paths = Files.walk(base)) { for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
        }
    }
}
