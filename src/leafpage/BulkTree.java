package leafpage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static leafpage.LeafPage.Row;
import static leafpage.WalFrame.*;

/** Immutable, single-transaction bulk-loaded page tree. */
public final class BulkTree {
    private static final int PAYLOAD = 4096 - 16 - 4;
    private final PageStore store;
    private final LinkedHashMap<Integer, byte[]> cache = new LinkedHashMap<>(16, .75f, true);
    private long cachedGeneration = -1;
    private int cachedCapacity = -1;
    private record Ref(int id, int min) {}
    public BulkTree(PageStore store) { this.store = Objects.requireNonNull(store); }
    public void build(List<Row> input, int fanout) throws IOException { synchronized (store) { buildLocked(input, fanout); } }
    private void buildLocked(List<Row> input, int fanout) throws IOException {
        if (store.root() != -1 || !store.pageIds().isEmpty()) throw new IllegalStateException("store not empty");
        if (fanout < 3 || fanout > 510) throw new IllegalArgumentException("fanout");
        List<List<Row>> groups = new ArrayList<>();
        List<Row> group = new ArrayList<>();
        int used = 0;
        Integer previous = null;
        for (Row row : input) {
            Objects.requireNonNull(row);
            if (previous != null && row.key() <= previous) throw new IllegalArgumentException("key order");
            LeafPage.encode(new LeafPage.Leaf(-1, List.of(row)));
            int size = 8 + row.value().getBytes(StandardCharsets.UTF_8).length;
            if (!group.isEmpty() && used + size > PAYLOAD) {
                groups.add(group); group = new ArrayList<>(); used = 0;
                if (groups.size() >= WalFrame.MAX_UPDATES) throw new IllegalArgumentException("dataset exceeds frame");
            }
            group.add(row); used += size; previous = row.key();
        }
        groups.add(group);
        List<Update> updates = new ArrayList<>();
        List<Ref> level = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            List<Row> rows = groups.get(i);
            int next = i + 1 < groups.size() ? i + 1 : -1;
            updates.add(new Update(i, LeafPage.encode(new LeafPage.Leaf(next, rows))));
            level.add(new Ref(i, rows.isEmpty() ? 0 : rows.get(0).key()));
        }
        while (level.size() > 1) {
            int count = (level.size() + fanout - 1) / fanout;
            int base = level.size() / count, extra = level.size() % count, at = 0;
            List<Ref> parent = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int length = base + (i < extra ? 1 : 0);
                List<Integer> ids = new ArrayList<>(), keys = new ArrayList<>();
                for (int j = 0; j < length; j++) {
                    Ref child = level.get(at + j); ids.add(child.id());
                    if (j > 0) keys.add(child.min());
                }
                int id = updates.size();
                if (id >= WalFrame.MAX_UPDATES) throw new IllegalArgumentException("dataset exceeds frame");
                updates.add(new Update(id, InternalPage.encode(new InternalPage.Page(keys, ids))));
                parent.add(new Ref(id, level.get(at).min())); at += length;
            }
            level = parent;
        }
        store.commit(new Frame(level.get(0).id(), updates));
    }
    public record Result(List<Row> rows, List<Integer> visits, int hits, int fileReads, long nanos) {
        public Result { rows = List.copyOf(rows); visits = List.copyOf(visits); }
    }
    private final class Reader {
        final int capacity;
        final List<Integer> visits = new ArrayList<>();
        int hits, reads;
        Reader(int capacity) { this.capacity = capacity; long g = store.generation(); if (g != cachedGeneration || capacity != cachedCapacity) { cache.clear(); cachedGeneration = g; cachedCapacity = capacity; } }
        byte[] get(int id) throws IOException {
            visits.add(id);
            byte[] bytes = cache.get(id);
            if (bytes != null) { hits++; return bytes; }
            bytes = store.read(id); reads++;
            if (capacity > 0) {
                cache.put(id, bytes);
                if (cache.size() > capacity) cache.remove(cache.keySet().iterator().next());
            }
            return bytes;
        }
    }
    private static LeafPage.Leaf asLeaf(byte[] bytes) {
        try { return LeafPage.decode(bytes); }
        catch (IllegalArgumentException notLeaf) { return null; }
    }
    public synchronized Result select(boolean indexed, int low, int high, int capacity) throws IOException { synchronized (store) { return selectLocked(indexed, low, high, capacity); } }
    public synchronized void clearCache() { cache.clear(); }
    private Result selectLocked(boolean indexed, int low, int high, int capacity) throws IOException {
        if (capacity < 0 || capacity > 64) throw new IllegalArgumentException("capacity");
        if (store.root() < 0) throw new IllegalStateException("tree not built");
        long start = System.nanoTime();
        Reader reader = new Reader(capacity);
        List<Row> rows = new ArrayList<>();
        if (low <= high) {
            int id = indexed ? store.root() : 0;
            Set<Integer> seen = new HashSet<>();
            LeafPage.Leaf leaf;
            while (true) {
                if (!seen.add(id)) throw new IOException("cycle");
                byte[] bytes = reader.get(id);
                leaf = asLeaf(bytes);
                if (leaf != null) break;
                InternalPage.Page page = InternalPage.decode(bytes);
                int child = 0;
                while (child < page.keys().size() && page.keys().get(child) <= low) child++;
                id = page.children().get(child);
            }
            while (true) {
                boolean past = false;
                for (Row row : leaf.rows()) {
                    if (row.key() >= low && row.key() <= high) rows.add(row);
                    if (row.key() > high) past = true;
                }
                if ((indexed && past) || leaf.next() == -1) break;
                id = leaf.next();
                if (!seen.add(id)) throw new IOException("cycle");
                leaf = asLeaf(reader.get(id));
                if (leaf == null) throw new IOException("leaf link points to branch");
            }
        }
        return new Result(rows, reader.visits, reader.hits, reader.reads, System.nanoTime() - start);
    }
    private record Link(int id, int next) {}
    private record Summary(Integer min, Integer max, int height) {}
    public int verify() throws IOException { synchronized (store) { return verifyLocked(); } }
    private int verifyLocked() throws IOException {
        if (store.root() < 0) throw new IllegalStateException("tree not built");
        Set<Integer> visited = new HashSet<>();
        List<Link> leaves = new ArrayList<>();
        Summary root = verifyNode(store.root(), visited, leaves);
        if (!visited.equals(store.pageIds())) throw new IOException("page ownership");
        for (int i = 0; i < leaves.size(); i++) {
            int expected = i + 1 < leaves.size() ? leaves.get(i + 1).id() : -1;
            if (leaves.get(i).next() != expected) throw new IOException("leaf link");
        }
        if (leaves.isEmpty() || leaves.get(0).id() != 0) throw new IOException("first leaf");
        return root.height();
    }
    private Summary verifyNode(int id, Set<Integer> visited, List<Link> leaves) throws IOException {
        if (!visited.add(id)) throw new IOException("duplicate page ownership");
        byte[] bytes = store.read(id);
        LeafPage.Leaf leaf = asLeaf(bytes);
        if (leaf != null) {
            leaves.add(new Link(id, leaf.next()));
            List<Row> rows = leaf.rows();
            return new Summary(rows.isEmpty() ? null : rows.get(0).key(),
                    rows.isEmpty() ? null : rows.get(rows.size() - 1).key(), 1);
        }
        InternalPage.Page branch = InternalPage.decode(bytes);
        if (branch.children().size() < 2) throw new IOException("unary branch");
        Summary first = null, previous = null;
        for (int i = 0; i < branch.children().size(); i++) {
            Summary child = verifyNode(branch.children().get(i), visited, leaves);
            if (child.min() == null) throw new IOException("empty non-root leaf");
            if (previous != null) {
                if (child.height() != previous.height()) throw new IOException("leaf depth");
                if (previous.max() >= child.min() || !branch.keys().get(i - 1).equals(child.min()))
                    throw new IOException("separator or order");
            } else first = child;
            previous = child;
        }
        return new Summary(first.min(), previous.max(), first.height() + 1);
    }
}
