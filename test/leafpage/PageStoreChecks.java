package leafpage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static leafpage.WalFrame.*;
public final class PageStoreChecks {
    private static byte[] leaf(String value) {
        return LeafPage.encode(new LeafPage.Leaf(-1, List.of(new LeafPage.Row(1, value))));
    }
    private static Frame oldFrame() { return new Frame(0, List.of(new Update(0, leaf("old")))); }
    private static Frame newFrame() {
        return new Frame(1, List.of(new Update(0, leaf("new")), new Update(1, leaf("root"))));
    }
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
    private static int child(String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.add("-cp"); cmd.add(System.getProperty("java.class.path"));
        cmd.add(PageStoreChecks.class.getName()); cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).inheritIO().start();
        if (!p.waitFor(15, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new AssertionError("child timeout"); }
        return p.exitValue();
    }
    private static void initialize(Path dir) throws Exception {
        try (PageStore s = PageStore.open(dir)) { s.commit(oldFrame()); }
    }
    private static void verify(Path dir, boolean newer) throws Exception {
        try (PageStore s = PageStore.open(dir)) {
            check(s.root() == (newer ? 1 : 0), "root boundary");
            check(Arrays.equals(s.read(0), leaf(newer ? "new" : "old")), "page 0 boundary");
            if (newer) check(Arrays.equals(s.read(1), leaf("root")), "page 1 boundary");
            else {
                try { s.read(1); throw new AssertionError("uncommitted page visible"); }
                catch (IOException expected) { }
            }
        }
    }
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            Path dir = Path.of(args[1]);
            if (args[0].equals("lock")) {
                try (PageStore ignored = PageStore.open(dir)) { System.exit(2); }
                catch (IOException locked) { return; }
            }
            try (PageStore s = PageStore.open(dir)) {
                s.commit(newFrame(), point -> { if (point.equals(args[2])) Runtime.getRuntime().halt(55); });
            }
            throw new AssertionError("hook not reached");
        }
        Path base = Files.createTempDirectory("leaf-store-check-");
        try {
            String[] points = {"before-log-write", "half-log-written", "after-log-write",
                    "before-log-force", "after-log-force", "before-page-0", "after-page-0",
                    "before-page-1", "after-page-1", "before-root", "after-root"};
            for (int i = 0; i < points.length; i++) {
                Path dir = base.resolve("case" + i);
                initialize(dir);
                check(child("crash", dir.toString(), points[i]) == 55, "halt " + points[i]);
                verify(dir, i >= 2);
                verify(dir, i >= 2);
            }
            Path locked = base.resolve("locked"); initialize(locked);
            Path alias = base.resolve("alias"); Files.createSymbolicLink(alias, locked);
            try (PageStore s = PageStore.open(locked)) {
                try { PageStore.open(alias); throw new AssertionError("duplicate open"); }
                catch (IOException expected) { }
                check(child("lock", locked.toString()) == 0, "OS lock retained");
                check(s.root() == 0, "owner intact");
                s.close(); s.close();
            }
            verify(locked, false);
            Path poison = base.resolve("poison"); initialize(poison);
            try (PageStore s = PageStore.open(poison)) {
                try { s.commit(newFrame(), p -> { if (p.equals("half-log-written")) throw new IllegalStateException("injected"); }); }
                catch (IllegalStateException expected) { }
                try { s.root(); throw new AssertionError("poison not enforced"); }
                catch (IllegalStateException expected) { }
            }
            verify(poison, false);
            Path tail = base.resolve("tail"); initialize(tail);
            Path wal = tail.resolve("pages.wal"); long valid = Files.size(wal);
            Files.write(wal, new byte[]{1, 2, 3, 4, 5}, StandardOpenOption.APPEND);
            verify(tail, false);
            check(Files.size(wal) == valid, "partial header truncated");
            byte[] bad = Files.readAllBytes(wal); bad[bad.length - 1] ^= 1; Files.write(wal, bad);
            for (int i = 0; i < 2; i++) {
                try { PageStore.open(tail); throw new AssertionError("corrupt complete record accepted"); }
                catch (IOException expected) { check(Files.size(wal) == valid, "corruption not truncated"); }
            }
            Path repair = base.resolve("repair"); initialize(repair);
            Files.write(repair.resolve("pages.dat"), new byte[4096]);
            verify(repair, false);
            System.out.println("PASS redo store: 11 process halts, lock, tail vs corruption, data replay");
        } finally {
            try (var paths = Files.walk(base)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
}
