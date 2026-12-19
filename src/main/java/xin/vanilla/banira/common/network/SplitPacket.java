package xin.vanilla.banira.common.network;

import lombok.Getter;
import lombok.Setter;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

public abstract class SplitPacket {
    private static final int MAX_PART_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PARTS = 4096;
    private int wireBytes;
    private int entries;

    @Getter
    @Setter
    private String id;

    @Getter
    @Setter
    private int total;

    @Getter
    @Setter
    private int sort;

    protected SplitPacket() {
        id = UUID.randomUUID().toString();
    }

    protected SplitPacket(BaniraPacketBuffer buf) {
        wireBytes = buf.readableBytes();
        if (wireBytes <= 0 || wireBytes > MAX_PART_BYTES)
            throw new IllegalArgumentException("Invalid split frame size");
        id = buf.readUtf(64);
        total = buf.readInt();
        sort = buf.readInt();
        if (!validHeader()) throw new IllegalArgumentException("Invalid split header");
    }

    final boolean validHeader() {
        return id != null && id.length() <= 64 && !id.trim().isEmpty()
                && total > 0 && total <= MAX_PARTS && sort >= 0 && sort < total;
    }

    /**
     * 在创建集合或解码元素前检查数量，嵌套列表也计入该分片。
     */
    protected final int checkedCount(int count, int maximum) {
        if (count < 0 || count > maximum || count > 65536 - entries || count > wireBytes - entries)
            throw new IllegalArgumentException("Invalid split entry count");
        entries += count;
        return count;
    }

    final int wireBytes() {
        return wireBytes;
    }

    final int entries() {
        return entries;
    }

    @SuppressWarnings("unchecked")
    static <T extends SplitPacket> T merge(List<T> packets) {
        T first = packets.get(0);
        return ((MergeableSplitPacket<T>) first).mergePackets(packets);
    }

    @SuppressWarnings("unchecked")
    public <T extends SplitPacket> List<T> split() {
        if (this instanceof SplittableSplitPacket) {
            return ((SplittableSplitPacket<T>) this).splitPacket();
        }
        return Collections.singletonList((T) this);
    }

    protected void toBytes(BaniraPacketBuffer buf) {
        buf.writeUtf(id);
        buf.writeInt(total);
        buf.writeInt(sort);
    }

    public abstract int getChunkSize();

    public interface MergeableSplitPacket<T extends SplitPacket> {
        T mergePackets(List<T> packets);
    }

    public interface SplittableSplitPacket<T extends SplitPacket> {
        List<T> splitPacket();
    }
}
