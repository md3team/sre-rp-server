package cn.habi.rank.server;

import cn.habi.rank.common.RankUpdatePayload;
import cn.habi.rank.server.store.JsonRankStore;
import cn.habi.rank.server.store.RankStore;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Habi 排位系统 —— 服务端模组入口。
 * <p>
 * 职责（全部算分在服务端）：
 * <ul>
 *   <li>注册 S2C 载荷与 OnGameEnd 结算管线</li>
 *   <li>管理排位档案存储（默认 JSON，M3 切 MySQL）</li>
 *   <li>提供 /habirank 指令</li>
 * </ul>
 */
public class HabiRankServer implements ModInitializer {

    public static final Logger LOGGER = LoggerFactory.getLogger("habirank");
    public static RankConfig CONFIG;
    private static RankStore store;
    private static MinecraftServer server;

    @Override
    public void onInitialize() {
        CONFIG = RankConfig.load(RankConfig.defaultConfigDir());
        store = new JsonRankStore();

        // S2C 载荷注册
        PayloadTypeRegistry.playS2C().register(RankUpdatePayload.TYPE, RankUpdatePayload.STREAM_CODEC);

        // 生命周期：启动/停止时挂载存储
        ServerLifecycleEvents.SERVER_STARTING.register(s -> {
            server = s;
            store.start(s);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> store.stop());

        // 结算管线
        GameEndListener.register(store, CONFIG);

        // 玩家进服即建档（无排位前置要求）
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (store.get(player.getUUID()) == null) {
                store.getOrCreate(player.getUUID(), player.getGameProfile().getName());
                store.markDirty();
            }
        });

        // 指令
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                RankCommands.register(dispatcher, store, CONFIG));

        LOGGER.info("[HabiRank] 服务端初始化完成（enabled={}，存储=JSON，MySQL 将于 M3 接入）", CONFIG.enabled);
    }

    public static RankStore store() {
        return store;
    }

    public static MinecraftServer server() {
        return server;
    }
}
