package leafpage;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.HashSet;
import static leafpage.LeafPage.Row;

/** A single-writer, volatile prototype. Branches are not serialized. */
public final class MemoryTree {
    private static final int PAYLOAD = 4096 - 16 - 4;
    private final int fanout;
    private int nextId;
    private abstract static class Node {
        final int id;
        Node(int id) { this.id = id; }
        abstract int min();
    }
    private static final class Leaf extends Node {
        List<Row> rows = new ArrayList<>();
        Leaf next;
        Leaf(int id) { super(id); }
        int min() { return rows.get(0).key(); }
    }
    private static final class Branch extends Node {
        final List<Node> children;
        Branch(int id, List<Node> children) { super(id); this.children = new ArrayList<>(children); }
        int min() { return children.get(0).min(); }
    }
    public record Result(List<Row> rows, List<Integer> visits) {
        public Result { rows = List.copyOf(rows); visits = List.copyOf(visits); }
    }
    private final Leaf first;
    private Node root;
    public MemoryTree(int fanout) {
        if (fanout < 3 || fanout > 510) throw new IllegalArgumentException("fanout");
        this.fanout = fanout;
        first = new Leaf(nextId++);
        root = first;
    }
    public void insert(int key, String value) {
        Row row = new Row(key, Objects.requireNonNull(value));
        LeafPage.encode(new LeafPage.Leaf(-1, List.of(row))); // validate before mutation
        List<Node> replacements = insert(root, row);
        if (replacements.size() > 1) root = new Branch(nextId++, replacements);
    }
    private List<Node> insert(Node node, Row row) {
        if (node instanceof Leaf leaf) {
            int at = 0;
            while (at < leaf.rows.size() && leaf.rows.get(at).key() < row.key()) at++;
            if (at < leaf.rows.size() && leaf.rows.get(at).key() == row.key())
                throw new IllegalArgumentException("duplicate key");
            List<Row> all = new ArrayList<>(leaf.rows);
            all.add(at, row);
            List<List<Row>> groups = new ArrayList<>();
            List<Row> group = new ArrayList<>();
            int used = 0;
            for (Row r : all) {
                int size = 8 + r.value().getBytes(StandardCharsets.UTF_8).length;
                if (!group.isEmpty() && used + size > PAYLOAD) {
                    groups.add(group);
                    group = new ArrayList<>();
                    used = 0;
                }
                group.add(r);
                used += size;
            }
            groups.add(group);
            List<Node> result = new ArrayList<>();
            Leaf oldNext = leaf.next;
            Leaf previous = leaf;
            leaf.rows = groups.get(0);
            result.add(leaf);
            for (int i = 1; i < groups.size(); i++) {
                Leaf sibling = new Leaf(nextId++);
                sibling.rows = groups.get(i);
                previous.next = sibling;
                previous = sibling;
                result.add(sibling);
            }
            previous.next = oldNext;
            return result;
        }
        Branch branch = (Branch) node;
        int child = childFor(branch, row.key());
        List<Node> changed = insert(branch.children.get(child), row);
        branch.children.remove(child);
        branch.children.addAll(child, changed);
        if (branch.children.size() <= fanout) return List.of(branch);
        List<Node> children = new ArrayList<>(branch.children);
        List<Node> result = new ArrayList<>();
        branch.children.clear();
        branch.children.addAll(children.subList(0, fanout));
        result.add(branch);
        for (int at = fanout; at < children.size(); at += fanout)
            result.add(new Branch(nextId++, children.subList(at, Math.min(at + fanout, children.size()))));
        return result;
    }
    private static int childFor(Branch branch, int key) {
        int i = 0;
        while (i + 1 < branch.children.size() && branch.children.get(i + 1).min() <= key) i++;
        return i;
    }
    public Result select(boolean indexed, int low, int high) {
        List<Row> rows = new ArrayList<>();
        List<Integer> visits = new ArrayList<>();
        if (low > high) return new Result(rows, visits);
        Leaf leaf = first;
        if (indexed) {
            Node node = root;
            while (node instanceof Branch branch) {
                visits.add(branch.id);
                node = branch.children.get(childFor(branch, low));
            }
            leaf = (Leaf) node;
        }
        while (leaf != null) {
            visits.add(leaf.id);
            boolean past = false;
            for (Row row : leaf.rows) {
                if (row.key() >= low && row.key() <= high) rows.add(row);
                if (row.key() >= high) past = true;
            }
            if (indexed && past) break;
            leaf = leaf.next;
        }
        return new Result(rows, visits);
    }
    /** Check ordering, links, unique IDs, equal depths and leaf encoding. */
    public int verify() {
        List<Leaf> leaves = new ArrayList<>();
        int height = verifyNode(root, new HashSet<>(), leaves);
        if (leaves.isEmpty() || leaves.get(0) != first) throw new IllegalStateException("first leaf");
        Integer previous = null;
        for (int i = 0; i < leaves.size(); i++) {
            Leaf leaf = leaves.get(i);
            Leaf expected = i + 1 < leaves.size() ? leaves.get(i + 1) : null;
            if (leaf.next != expected) throw new IllegalStateException("leaf link");
            if (leaf.rows.isEmpty() && leaves.size() != 1) throw new IllegalStateException("empty leaf");
            LeafPage.encode(new LeafPage.Leaf(expected == null ? -1 : expected.id, leaf.rows));
            for (Row row : leaf.rows) {
                if (previous != null && row.key() <= previous) throw new IllegalStateException("order");
                previous = row.key();
            }
        }
        return height;
    }
    private int verifyNode(Node node, HashSet<Integer> ids, List<Leaf> leaves) {
        if (!ids.add(node.id)) throw new IllegalStateException("duplicate page");
        if (node instanceof Leaf leaf) { leaves.add(leaf); return 1; }
        Branch branch = (Branch) node;
        if (branch.children.isEmpty() || branch.children.size() > fanout)
            throw new IllegalStateException("fanout");
        int height = -1;
        for (Node child : branch.children) {
            int childHeight = verifyNode(child, ids, leaves);
            if (height != -1 && height != childHeight) throw new IllegalStateException("depth");
            height = childHeight;
        }
        return height + 1;
    }
}
