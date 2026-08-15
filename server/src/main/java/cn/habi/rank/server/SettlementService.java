package cn.habi.rank.server;

import cn.habi.rank.common.Faction;
import cn.habi.rank.common.RankTier;
import cn.habi.rank.common.RankMath;
import cn.habi.rank.common.RankUpdatePayload;
import cn.habi.rank.common.ScoreTable;
import cn.habi.rank.common.TierResult;
import cn.habi.rank.server.profile.RankProfile;
import cn.habi.rank.server.store.RankStore;
import io.wifi.starrailexpress.cca.SREGameRoundEndComponent;
import io.wifi.starrailexpress.stats.PlayerStatsManager;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;

/**
 * 结算核心（服务端唯一算分，客户端零算分）。
 * <p>
 * 流程：收集（快照阵营 + 延迟读取最终胜负）→ 资格门槛 → 查表 → 保护规则 → 落库 → S2C 推送。
 */
public final class SettlementService {

    private static final Logger LOGGER = LoggerFactory.getLogger("habirank");

    private SettlementService() {}

    /**
     * 对一局游戏执行结算。
     *
     * @param level    游戏世界（服务端）
     * @param factions 事件时同步快照的 玩家 → 阵营（角色数据在游戏结束后会被清理，必须提前抓取）
     * @param wins     延迟读取的 玩家 → 最终胜负（来自 SREGameRoundEndComponent.hasWin）
     * @param store    排位存储
     */
    public static void settle(ServerLevel level, Map<UUID, Faction> factions, Map<UUID, String> names,
                              Map<UUID, Boolean> wins, RankStore store, RankConfig config) {
        if (!config.enabled) {
            return;
        }
        MinecraftServer server = level.getServer();
        int settled = 0;
        for (Map.Entry<UUID, Boolean> entry : wins.entrySet()) {
            UUID uuid = entry.getKey();
            Faction faction = factions.get(uuid);
            if (faction == null) {
                continue; // 无阵营信息（观战/未分配角色等），不参与结算
            }
            boolean win = Boolean.TRUE.equals(entry.getValue());
            String name = names.getOrDefault(uuid, uuid.toString());
            try {
                settleOne(server, uuid, name, faction, win, store, config);
                settled++;
            } catch (Exception e) {
                LOGGER.error("[HabiRank] 玩家 {} 结算异常", name, e);
            }
        }
        if (settled > 0) {
            store.markDirty();
        }
    }

    private static void settleOne(MinecraftServer server, UUID uuid, String name, Faction faction,
                                  boolean win, RankStore store, RankConfig config) {
        RankProfile profile = store.getOrCreate(uuid, name);

        // ---- 门槛之前的无条件计数（无论是否过门槛，都累计场次与阵营次数） ----
        profile.totalGames++;
        int factionCountIncludingThisGame = profile.factionCount(faction) + 1;
        if (faction.countsTowardGate) {
            profile.bumpFaction(faction);
        }
        profile.lastSettledAt = System.currentTimeMillis();

        // ---- 资格门槛：总场次 >= 20 或 游戏时长 >= 1 天 ----
        boolean totalGate = profile.totalGames >= config.gateTotalGames
                || playTimeTicks(uuid) >= config.gatePlayTimeTicks;
        // ---- 阵营门槛：该阵营（计数类）游玩 >= 5 次（含本局） ----
        boolean factionGate = !config.factionGateEnabled || !faction.countsTowardGate
                || factionCountIncludingThisGame >= config.factionGateGames;
        if (!totalGate || !factionGate) {
            return; // 未定级：只计数不改分
        }

        // ---- 查表算分（按结算前段位） ----
        RankTier tier = RankTier.byScore(profile.rankScore);
        int delta = ScoreTable.delta(tier, faction.column, win);

        int before = profile.rankScore;
        int after = Math.max(0, before + delta);
        boolean protectionUsed = false;

        // ---- 升小段保护：升段后首次降小段，保段不扣（一次性） ----
        if (delta < 0) {
            int floorBefore = RankMath.floor(before);
            if (after < floorBefore && floorBefore >= 800 && profile.protectionActive) {
                after = floorBefore; // 钳在原小段下界
                protectionUsed = true;
                profile.protectionActive = false;
            }
        }
        // 升小段（floor 上移）→ 重置保护可用
        if (RankMath.floor(after) > RankMath.floor(before)) {
            profile.protectionActive = true;
        }

        profile.rankScore = after;

        // ---- 技术分（ELO）：胜 +50 / 负 -10 ----
        profile.elo = win ? profile.elo + 50 : Math.max(0, profile.elo - 10);

        // ---- S2C 推送（在线玩家） ----
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        if (player != null) {
            TierResult tierResult = RankMath.resolve(after);
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
                    new RankUpdatePayload(win, faction.display, after, delta,
                            tierResult.display(), protectionUsed));
            if (protectionUsed) {
                player.sendSystemMessage(Component.literal("§6[HabiRank] §e升段保护生效：本局不掉段。"));
            }
        }
    }

    /** 从 SRE 玩家统计取累计游戏时长（tick）；不可用时返回 0 */
    private static long playTimeTicks(UUID uuid) {
        try {
            return PlayerStatsManager.get(uuid).getTotalPlayTime();
        } catch (Throwable t) {
            return 0;
        }
    }
}
