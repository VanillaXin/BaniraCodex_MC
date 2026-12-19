package xin.vanilla.banira.common.network;

import xin.vanilla.banira.api.BaniraIdentifier;
import xin.vanilla.banira.common.api.INetworkPacket;
import xin.vanilla.banira.platform.BaniraPlatforms;

import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * 网络处理器
 */
public class NetworkHandler {
    private final NetworkPacketRegistrar registrar;
    private int nextPacketId = 0;

    /**
     * 创建网络处理器实例
     *
     * @param channelName 通道名称
     * @param identifier  资源工厂
     * @return NetworkHandler 实例
     */
    public static NetworkHandler create(String channelName, BaniraIdentifier identifier) {
        return new NetworkHandler(BaniraPlatforms.get().networkService().registrar(channelName, identifier));
    }

    /**
     * 创建带明确协议版本的网络处理器。
     */
    public static NetworkHandler create(String channelName, BaniraIdentifier identifier,
                                        String protocolVersion, boolean optionalClient) {
        return new NetworkHandler(BaniraPlatforms.get().networkService()
                .registrar(channelName, identifier, protocolVersion, optionalClient));
    }

    NetworkHandler(NetworkPacketRegistrar registrar) {
        this.registrar = registrar;
    }

    /**
     * 注册网络包
     *
     * @param packetClass 包类
     * @param encoder     编码器
     * @param decoder     解码器
     * @param handler     处理器
     * @param <MSG>       包类型
     */
    public <MSG extends INetworkPacket> void register(Class<MSG> packetClass,
                                                      BiConsumer<MSG, BaniraPacketBuffer> encoder,
                                                      Function<BaniraPacketBuffer, MSG> decoder,
                                                      BiConsumer<MSG, BaniraNetworkContext> handler) {
        registrar.register(
                nextPacketId++,
                packetClass,
                encoder,
                decoder,
                handler
        );
    }

    /**
     * 注册网络包
     *
     * @param packetClass 包类
     * @param encoder     编码器
     * @param decoder     解码器
     * @param handler     处理器
     * @param <MSG>       包类型
     */
    public <MSG extends SplitPacket & INetworkPacket> void registerSplit(
            Class<MSG> packetClass,
            BiConsumer<MSG, BaniraPacketBuffer> encoder,
            Function<BaniraPacketBuffer, MSG> decoder,
            BiConsumer<MSG, BaniraNetworkContext> handler) {
        SplitReceiver<MSG> receiver = new SplitReceiver<>(packetClass, true);
        register(packetClass, encoder, decoder, (packet, context) -> {
            MSG complete = receiver.accept(context, packet);
            if (complete == null) context.markHandled();
            else handler.accept(complete, context);
        });
    }
}
