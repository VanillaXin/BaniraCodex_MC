package xin.vanilla.banira.common.network;

import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 每个通道的每种消息、每个接收方向独占一个接收器。所有接收器共享连接和进程预算。
 */
public final class SplitReceiver<T extends SplitPacket> {
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(10);
    private static final int MIB = 1024 * 1024;
    private static final Map<Object, Budget> CONNECTIONS = new IdentityHashMap<>();
    // 按首次到达排序，后续分片不延长寿命。只检查到队首第一个未过期的传输。
    private static final Set<Transfer> PENDING = new LinkedHashSet<>();
    private static final Budget GLOBAL = new Budget();

    private final Class<T> type;
    private final boolean clientSide;
    private int pending;

    public SplitReceiver(Class<T> type, boolean clientSide) {
        this.type = type;
        this.clientSide = clientSide;
    }

    public T accept(BaniraNetworkContext context, T part) {
        if (part == null || context.isClientSide() != clientSide || context.isServerSide() == clientSide) return null;
        return receive(context.connectionKey(), part, -1, part.wireBytes(), 12 * MIB);
    }

    /**
     * 完整快照每个连接只保留最新一组。调用方先校验权限、版本和文档头，再按实际正文大小计费。
     */
    public T acceptLatest(Object connection, T part, long revision, int bytes, int documentLimit) {
        if (revision < 0 || bytes <= 0 || documentLimit < bytes) return null;
        return receive(connection, part, revision, bytes, documentLimit);
    }

    private T receive(Object connection, T part, long revision, int bytes, int limit) {
        if (connection == null || part == null || part.getClass() != type || !part.validHeader()) return null;
        List<T> complete;
        synchronized (PENDING) {
            long now = System.nanoTime();
            expireLocked(now);
            Budget budget = CONNECTIONS.get(connection);
            Transfer transfer = budget == null ? null : budget.find(this, part.getId(), revision >= 0);
            if (transfer != null && !transfer.id.equals(part.getId())) {
                if (revision < transfer.revision) return null;
                drop(transfer);
                transfer = null;
                budget = CONNECTIONS.get(connection);
            }
            if (transfer != null && (transfer.revision != revision || transfer.total != part.getTotal()
                    || transfer.parts.containsKey(part.getSort()))) {
                drop(transfer);
                return null;
            }
            if (budget == null) budget = new Budget();
            int entries = revision >= 0 ? 1 : part.entries();
            if (bytes < 0 || entries < 0 || bytes > limit - (transfer == null ? 0 : transfer.bytes)
                    || !GLOBAL.fits(entries, bytes, 8192, 262144, 16 * MIB)
                    || !budget.fits(entries, bytes, 4096, 65536, 12 * MIB)) {
                if (transfer != null) drop(transfer);
                return null;
            }
            if (transfer == null) {
                if (PENDING.size() >= 128 || pending >= 32 || budget.transfers.size() >= 8)
                    return null;
                transfer = new Transfer(this, connection, part, revision, now);
                if (budget.transfers.isEmpty()) CONNECTIONS.put(connection, budget);
                budget.transfers.add(transfer);
                PENDING.add(transfer);
                pending++;
            }
            transfer.parts.put(part.getSort(), part);
            transfer.entries += entries;
            transfer.bytes += bytes;
            budget.add(1, entries, bytes);
            GLOBAL.add(1, entries, bytes);
            if (transfer.parts.size() != transfer.total) return null;

            drop(transfer);
            complete = new ArrayList<>(transfer.total);
            for (SplitPacket packet : transfer.parts.values()) complete.add(type.cast(packet));
        }
        return complete.size() == 1 && revision < 0 ? complete.get(0) : SplitPacket.merge(complete);
    }

    public void remove(Object connection) {
        synchronized (PENDING) {
            Budget budget = CONNECTIONS.get(connection);
            if (budget == null) return;
            for (int i = budget.transfers.size() - 1; i >= 0; i--) {
                Transfer transfer = budget.transfers.get(i);
                if (transfer.receiver == this) drop(transfer);
            }
        }
    }

    public void clear() {
        synchronized (PENDING) {
            for (Transfer transfer : new ArrayList<>(PENDING)) {
                if (transfer.receiver == this) drop(transfer);
            }
        }
    }

    public static void clearClient() {
        synchronized (PENDING) {
            for (Transfer transfer : new ArrayList<>(PENDING)) {
                if (transfer.receiver.clientSide) drop(transfer);
            }
        }
    }

    public static void expire() {
        expire(System.nanoTime());
    }

    static void expire(long now) {
        synchronized (PENDING) {
            expireLocked(now);
        }
    }

    private static void expireLocked(long now) {
        while (!PENDING.isEmpty()) {
            Transfer oldest = PENDING.iterator().next();
            if (now - oldest.started < TIMEOUT) break;
            drop(oldest);
        }
    }

    int pending() {
        synchronized (PENDING) {
            return pending;
        }
    }

    private static void drop(Transfer transfer) {
        PENDING.remove(transfer);
        transfer.receiver.pending--;
        Budget budget = CONNECTIONS.get(transfer.connection);
        budget.transfers.remove(transfer);
        if (budget.transfers.isEmpty()) CONNECTIONS.remove(transfer.connection);
        int parts = transfer.parts.size();
        budget.add(-parts, -transfer.entries, -transfer.bytes);
        GLOBAL.add(-parts, -transfer.entries, -transfer.bytes);
    }

    private static final class Budget {
        final List<Transfer> transfers = new ArrayList<>();
        int parts, entries, bytes;

        Transfer find(SplitReceiver<?> receiver, String id, boolean latest) {
            for (Transfer transfer : transfers) {
                if (transfer.receiver == receiver && (latest || transfer.id.equals(id))) return transfer;
            }
            return null;
        }

        boolean fits(int count, int size, int maxParts, int maxEntries, int maxBytes) {
            return parts < maxParts && count <= maxEntries - entries && size <= maxBytes - bytes;
        }

        void add(int parts, int entries, int bytes) {
            this.parts += parts;
            this.entries += entries;
            this.bytes += bytes;
        }
    }

    private static final class Transfer {
        final SplitReceiver<?> receiver;
        final Object connection;
        final String id;
        final long revision, started;
        final int total;
        final Map<Integer, SplitPacket> parts = new TreeMap<>();
        int entries, bytes;

        Transfer(SplitReceiver<?> receiver, Object connection, SplitPacket part, long revision, long started) {
            this.receiver = receiver;
            this.connection = connection;
            this.id = part.getId();
            this.revision = revision;
            this.started = started;
            this.total = part.getTotal();
        }
    }
}
