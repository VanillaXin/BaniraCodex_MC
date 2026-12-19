package xin.vanilla.banira.common.network;

import org.junit.After;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SplitReceiverTest {
    private final SplitReceiver<Frame> receiver = new SplitReceiver<>(Frame.class, true);
    private final Object connection = new Object();

    private static final class Frame extends SplitPacket implements SplitPacket.MergeableSplitPacket<Frame> {
        Frame(String id, int total, int index, int bytes, int count) {
            super(buffer(id, total, index, bytes));
            checkedCount(count, 1024);
        }

        @Override
        public int getChunkSize() {
            return 1024;
        }

        @Override
        public Frame mergePackets(List<Frame> frames) {
            for (int i = 0; i < frames.size(); i++) assertEquals(i, frames.get(i).getSort());
            return frames.get(0);
        }

        private static BaniraPacketBuffer buffer(String id, int total, int index, int bytes) {
            int[] calls = {0};
            return (BaniraPacketBuffer) Proxy.newProxyInstance(Frame.class.getClassLoader(),
                    new Class<?>[]{BaniraPacketBuffer.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "readableBytes":
                                return bytes;
                            case "readUtf":
                                return id;
                            case "readInt":
                                return calls[0]++ == 0 ? total : index;
                            default:
                                throw new AssertionError(method);
                        }
                    });
        }
    }

    private static Frame frame(String id, int sort) {
        return new Frame(id, 2, sort, 32, 1);
    }

    private static BaniraNetworkContext client(Object connection) {
        return new BaniraNetworkContext() {
            public Object connectionKey() {
                return connection;
            }

            public boolean isClientSide() {
                return true;
            }

            public boolean isServerSide() {
                return false;
            }

            public void markHandled() {
            }

            public void enqueueWork(Runnable work) {
                throw new AssertionError();
            }

            public Object sender() {
                throw new AssertionError();
            }
        };
    }

    @After
    public void clear() {
        receiver.clear();
        assertEquals(0, receiver.pending());
    }

    @Test
    public void rejectsInvalidFramesBeforeReadingElements() {
        assertThrows(IllegalArgumentException.class, () -> new Frame(" ", 1, 0, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 0, 0, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 4097, 0, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 2, 2, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 1, 0, Integer.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 1, 0, 128, -1));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 1, 0, 4096, 1025));
        assertThrows(IllegalArgumentException.class, () -> new Frame("x", 1, 0, 8, 1024));
    }

    @Test
    public void emptySnapshotIsValidButMissingConnectionIsNot() {
        Frame empty = new Frame("x", 1, 0, 15, 0);
        assertNull(receiver.accept(client(null), empty));
        assertSame(empty, receiver.accept(client(connection), empty));
        assertEquals(0, receiver.pending());
    }

    @Test
    public void duplicateOrInconsistentPartsCancelOnlyTheirTransfer() {
        BaniraNetworkContext ctx = client(connection);
        assertNull(receiver.accept(ctx, frame("a", 0)));
        assertNull(receiver.accept(ctx, frame("b", 1)));
        assertNull(receiver.accept(ctx, frame("a", 0)));
        assertEquals(1, receiver.pending());
        assertNotNull(receiver.accept(ctx, frame("b", 0)));
        assertNull(receiver.accept(ctx, frame("a", 0)));
        assertNull(receiver.accept(ctx, new Frame("a", 3, 1, 24, 1)));
        assertEquals(0, receiver.pending());
    }

    @Test
    public void expiresIdleTransfersWithoutNeedingAnotherPacket() {
        receiver.accept(client(connection), frame("a", 0));
        SplitReceiver.expire(System.nanoTime() + TimeUnit.SECONDS.toNanos(11));
        assertEquals(0, receiver.pending());
        receiver.accept(client(connection), frame("a", 1));
        SplitReceiver.clearClient();
        assertEquals(0, receiver.pending());
    }

    @Test
    public void disconnectAndNewerRevisionsReleaseTheRightConnection() {
        Object b = new Object();
        receiver.acceptLatest(connection, frame("old", 0), 5, 10, 30);
        receiver.acceptLatest(b, frame("old", 0), 5, 10, 30);
        receiver.acceptLatest(connection, frame("new", 1), 6, 10, 30);
        receiver.acceptLatest(connection, frame("old", 1), 5, 10, 30);
        assertEquals(2, receiver.pending());
        receiver.remove(b);
        assertEquals(1, receiver.pending());
        assertNotNull(receiver.acceptLatest(connection, frame("new", 0), 6, 10, 30));
        assertEquals(0, receiver.pending());
    }

    @Test
    public void perConnectionAndGlobalBytesAreRefundedOnRejection() {
        int mib = 1024 * 1024;
        Object b = new Object(), c = new Object();
        receiver.acceptLatest(connection, frame("a", 0), 0, 8 * mib, 8 * mib);
        receiver.acceptLatest(b, frame("a", 0), 0, 8 * mib, 8 * mib);
        receiver.acceptLatest(c, frame("a", 0), 0, 1, 16);
        assertEquals(2, receiver.pending());
        assertNull(receiver.acceptLatest(connection, frame("a", 1), 0, 1, 8 * mib));
        assertEquals(1, receiver.pending());
        receiver.acceptLatest(c, frame("a", 0), 0, 8, 16);
        receiver.remove(b);
        assertNotNull(receiver.acceptLatest(c, frame("a", 1), 0, 8, 16));
        assertEquals(0, receiver.pending());
    }

    @Test
    public void limitsEntriesAndBytesPerConnection() {
        BaniraNetworkContext ctx = client(connection);
        for (int i = 0; i < 65; i++) assertNull(receiver.accept(ctx, new Frame("entries", 66, i, 2048, 1024)));
        assertEquals(0, receiver.pending());
        for (int i = 0; i < 7; i++) assertNull(receiver.accept(ctx, new Frame("bytes", 8, i, 2097152, 1)));
        assertEquals(0, receiver.pending());
    }

    @Test
    public void limitsConcurrentTransfersAndReleasesAllCapacity() {
        for (int i = 0; i < 9; i++) receiver.accept(client(connection), frame("id" + i, 0));
        assertEquals(8, receiver.pending());
        for (int i = 0; i < 32; i++) receiver.accept(client(new Object()), frame("id", 0));
        assertEquals(32, receiver.pending());
        receiver.clear();
        receiver.accept(client(connection), frame("again", 0));
        assertNotNull(receiver.accept(client(connection), frame("again", 1)));
        assertEquals(0, receiver.pending());
    }
}
