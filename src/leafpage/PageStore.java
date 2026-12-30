package leafpage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.StandardOpenOption.*;

/** Single-writer redo store. The complete WAL is authoritative; no checkpoint yet. */
public final class PageStore implements AutoCloseable {
    public interface Hook { void at(String point); }
    record RecoveryEvent(String action, long offset, int page, int root, byte[] image) {
        RecoveryEvent { image = image == null ? null : image.clone(); }
        @Override public byte[] image() { return image == null ? null : image.clone(); }
    }
    interface RecoveryHook { void at(RecoveryEvent event); }
    private static final Set<Path> OPEN = new HashSet<>();
    private static final int HEADER = 20, SIZE = 4096, MAX_PAGE = 1_000_000;
    private final Path directory;
    private FileChannel wal, pages;
    private FileLock lock;
    private final Set<Integer> known = new HashSet<>();
    private int root = -1;
    private long generation;
    private boolean closed, poisoned;
    private PageStore(Path directory) { this.directory = directory; }

    public static PageStore open(Path path) throws IOException { return open(path, null); }
    static PageStore open(Path path, RecoveryHook hook) throws IOException {
        Path directory = Files.createDirectories(path.toAbsolutePath().normalize()).toRealPath();
        synchronized (OPEN) {
            if (!OPEN.add(directory)) throw new IOException("store already open");
        }
        PageStore s = new PageStore(directory);
        try {
            s.wal = FileChannel.open(directory.resolve("pages.wal"), CREATE, READ, WRITE);
            try { s.lock = s.wal.tryLock(); }
            catch (OverlappingFileLockException e) { throw new IOException("store locked", e); }
            if (s.lock == null) throw new IOException("store locked");
            s.pages = FileChannel.open(directory.resolve("pages.dat"), CREATE, READ, WRITE);
            s.recover(hook);
            return s;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException close) { e.addSuppressed(close); }
            throw e;
        }
    }
    public synchronized int root() { ensure(); return root; }
    synchronized Set<Integer> pageIds() { ensure(); return Set.copyOf(known); }
    synchronized long generation() { ensure(); return generation; }
    public synchronized byte[] read(int id) throws IOException {
        ensure(); checkId(id);
        if (!known.contains(id)) throw new IOException("unknown page " + id);
        byte[] bytes = readFully(pages, (long) id * SIZE, SIZE);
        try { validatePage(bytes); }
        catch (IllegalArgumentException e) { throw new IOException("corrupt page " + id, e); }
        return bytes;
    }
    public synchronized void commit(WalFrame.Frame frame) throws IOException {
        commit(frame, point -> {});
    }
    public synchronized void commit(WalFrame.Frame frame, Hook hook) throws IOException {
        ensure(); Objects.requireNonNull(hook);
        byte[] encoded = WalFrame.encode(frame);
        validateIds(frame);
        long offset = wal.size();
        try {
            hook.at("before-log-write");
            int half = encoded.length / 2;
            writeFully(wal, offset, Arrays.copyOfRange(encoded, 0, half));
            hook.at("half-log-written");
            writeFully(wal, offset + half, Arrays.copyOfRange(encoded, half, encoded.length));
            hook.at("after-log-write");
            hook.at("before-log-force");
            wal.force(true);
            hook.at("after-log-force");
            for (WalFrame.Update update : frame.updates()) {
                hook.at("before-page-" + update.id());
                writeFully(pages, (long) update.id() * SIZE, update.image());
                known.add(update.id());
                hook.at("after-page-" + update.id());
            }
            hook.at("before-root");
            root = frame.root(); generation++;
            hook.at("after-root");
        } catch (IOException | RuntimeException e) {
            poisoned = true;
            throw e;
        }
    }
    private void recover(RecoveryHook hook) throws IOException {
        long offset = 0, size = wal.size();
        while (offset < size) {
            long remaining = size - offset;
            if (remaining < HEADER) { truncateTail(offset); if (hook != null) hook.at(new RecoveryEvent("truncate", offset, -1, root, null)); break; }
            byte[] header = readFully(wal, offset, HEADER);
            final int length;
            try { length = WalFrame.expectedLength(header); }
            catch (IllegalArgumentException e) { throw new IOException("corrupt WAL header at " + offset, e); }
            if (remaining < length) { truncateTail(offset); if (hook != null) hook.at(new RecoveryEvent("truncate", offset, -1, root, null)); break; }
            final WalFrame.Frame frame;
            try {
                frame = WalFrame.decode(readFully(wal, offset, length));
                validateIds(frame);
            } catch (IllegalArgumentException e) {
                throw new IOException("corrupt WAL record at " + offset, e);
            }
            for (WalFrame.Update update : frame.updates()) {
                writeFully(pages, (long) update.id() * SIZE, update.image());
                known.add(update.id());
                if (hook != null) hook.at(new RecoveryEvent("page", offset, update.id(), frame.root(), update.image()));
            }
            root = frame.root(); generation++;
            if (hook != null) hook.at(new RecoveryEvent("root", offset, -1, root, null));
            offset += length;
        }
        pages.force(true);
        if (hook != null) hook.at(new RecoveryEvent("force", -1, -1, root, null));
    }
    private void truncateTail(long offset) throws IOException {
        wal.truncate(offset); wal.force(true);
    }
    private void validateIds(WalFrame.Frame frame) {
        checkId(frame.root());
        boolean rootExists = known.contains(frame.root());
        for (WalFrame.Update u : frame.updates()) {
            checkId(u.id());
            if (u.id() == frame.root()) rootExists = true;
        }
        if (!rootExists) throw new IllegalArgumentException("unknown root");
    }
    private static void checkId(int id) {
        if (id < 0 || id >= MAX_PAGE) throw new IllegalArgumentException("page ID out of range");
    }
    private static void validatePage(byte[] bytes) {
        try { LeafPage.decode(bytes); }
        catch (IllegalArgumentException e) { InternalPage.decode(bytes); }
    }
    private static byte[] readFully(FileChannel c, long pos, int length) throws IOException {
        byte[] bytes = new byte[length]; ByteBuffer b = ByteBuffer.wrap(bytes);
        while (b.hasRemaining()) {
            int n = c.read(b, pos + b.position());
            if (n <= 0) throw new IOException("short read");
        }
        return bytes;
    }
    private static void writeFully(FileChannel c, long pos, byte[] bytes) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(bytes);
        while (b.hasRemaining()) {
            int n = c.write(b, pos + b.position());
            if (n <= 0) throw new IOException("short write");
        }
    }
    private void ensure() {
        if (closed || poisoned) throw new IllegalStateException("store closed or requires reopen");
    }
    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        IOException failure = null;
        try { if (pages != null) pages.close(); } catch (IOException e) { failure = e; }
        try { if (lock != null) lock.release(); } catch (IOException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
        try { if (wal != null) wal.close(); } catch (IOException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
        synchronized (OPEN) { OPEN.remove(directory); }
        if (failure != null) throw failure;
    }
}
