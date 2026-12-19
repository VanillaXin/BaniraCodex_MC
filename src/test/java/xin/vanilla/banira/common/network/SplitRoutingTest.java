package xin.vanilla.banira.common.network;

import org.junit.Test;
import xin.vanilla.banira.common.api.INetworkPacket;

import java.util.*;
import java.util.function.*;

import static org.junit.Assert.*;

public class SplitRoutingTest {
    private static class Part extends SplitPacket implements INetworkPacket, SplitPacket.MergeableSplitPacket<Part> {
        Part() {
        }

        public int getChunkSize() {
            return 1;
        }

        public Part mergePackets(List<Part> parts) {
            return parts.get(0);
        }
    }

    private static final class Other extends Part {
    }

    private static final class Transport implements NetworkPacketRegistrar {
        final Map<Class<?>, BiConsumer<Part, BaniraNetworkContext>> handlers = new HashMap<>();
        int calls;

        <T extends Part> void bind(NetworkHandler channel, Class<T> type) {
            channel.registerSplit(type, (p, b) -> {
            }, b -> null, (p, c) -> calls++);
        }

        public <T extends INetworkPacket> void register(int index, Class<T> type, BiConsumer<T, BaniraPacketBuffer> encode,
                                                        Function<BaniraPacketBuffer, T> decode, BiConsumer<T, BaniraNetworkContext> handle) {
            handlers.put(type, (p, c) -> handle.accept(type.cast(p), c));
        }

        void send(Part part, String id, int sort, Object connection, boolean client) {
            part.setId(id);
            part.setTotal(2);
            part.setSort(sort);
            handlers.get(part.getClass()).accept(part, new BaniraNetworkContext() {
                public Object connectionKey() {
                    return connection;
                }

                public boolean isClientSide() {
                    return client;
                }

                public boolean isServerSide() {
                    return !client;
                }

                public void enqueueWork(Runnable work) {
                    work.run();
                }

                public void markHandled() {
                }

                public Object sender() {
                    return null;
                }
            });
        }
    }

    private static Transport channel() {
        Transport transport = new Transport();
        NetworkHandler channel = new NetworkHandler(transport);
        transport.bind(channel, Part.class);
        transport.bind(channel, Other.class);
        return transport;
    }

    @Test
    public void separatesConnectionIdentity() {
        Transport t = channel();
        Object a = new String("same"), b = new String("same");
        t.send(new Part(), "connection", 0, a, true);
        t.send(new Part(), "connection", 1, b, true);
        assertEquals(0, t.calls);
        t.send(new Part(), "connection", 1, a, true);
        t.send(new Part(), "connection", 0, b, true);
        assertEquals(2, t.calls);
    }

    @Test
    public void rejectsWrongDirection() {
        Transport t = channel();
        Object a = new Object();
        t.send(new Part(), "direction", 0, a, false);
        t.send(new Part(), "direction", 1, a, true);
        assertEquals(0, t.calls);
        t.send(new Part(), "direction", 0, a, true);
        assertEquals(1, t.calls);
    }

    @Test
    public void separatesMessageTypes() {
        Transport t = channel();
        Object a = new Object();
        t.send(new Part(), "type", 0, a, true);
        t.send(new Other(), "type", 1, a, true);
        assertEquals(0, t.calls);
        t.send(new Part(), "type", 1, a, true);
        t.send(new Other(), "type", 0, a, true);
        assertEquals(2, t.calls);
    }

    @Test
    public void separatesChannels() {
        Transport a = channel(), b = channel();
        Object conn = new Object();
        a.send(new Part(), "channel", 0, conn, true);
        b.send(new Part(), "channel", 1, conn, true);
        assertEquals(0, b.calls);
        a.send(new Part(), "channel", 1, conn, true);
        b.send(new Part(), "channel", 0, conn, true);
        assertEquals(1, a.calls);
        assertEquals(1, b.calls);
    }
}
