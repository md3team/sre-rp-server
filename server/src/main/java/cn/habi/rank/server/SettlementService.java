package cn.habi.rank.server;

import cn.habi.rank.common.Faction;
import cn.habi.rank.common.RankTier;
import cn.habi.rank.common.RankMath;
import cn.habi.rank.common.RankUpdatePayload;
import cn.habi.rank.common.ScoreTable;
import cn.habi.rank.server.profile.RankProfile;
import cn.habi.rank.server.store.RankStore;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 结算核心（服务端唯一算分，客户端零算分）。
 * <p>
 * 流程：收集（快照阵营 + 延迟读取最终胜负）→ 房间段位比例修正 → 查表 → 保护规则 → 落库
 * → S2C 推送 + 聊天栏汇总。
 */
public final class SettlementService {

    private static final Logger LOGGER = LoggerFactory.getLogger("habirank");

    private SettlementService() {}

    /** 单名玩家结算后的一条结果（用于聊天栏赛后汇总）。 */
    private record SettleLine(String name, String factionDisplay, boolean win,
                              int delta, int after, String tierDisplay, boolean protectionUsed) {}

    /**
     * 对一局游戏执行结算。
     *
     * @param level    游戏世界（服务端）
     * @param factions 事件时同步快照的 玩家 → 阵营（角色数据在游戏结束后会被清理，必须提前抓取）
     * @param names    玩家 → 显示名快照
     * @param wins     延迟读取的 玩家 → 最终胜负（来自 SREGameRoundEndComponent.hasWin）
     * @param store    排位存储
     */
    public static void settle(ServerLevel level, Map<UUID, Faction> factions, Map<UUID, String> names,
                              Map<UUID, Boolean> wins, RankStore store, RankConfig config) {
        if (!config.enabled) {
            return;
        }
        MinecraftServer server = level.getServer();
        List<SettleLine> lines = new ArrayList<>();
        int settled = 0;

        // ---- 房间段位快照：仅统计实际参与结算（有阵营）的玩家，用于段位比例修正 ----
        // 观战/无角色玩家不参与房间人数统计；档案缺失按初始分 C 兜底（理论上进服即建档不会发生）
        Map<UUID, RankTier> roomTiers = new HashMap<>();
        for (UUID uuid : wins.keySet()) {
            if (!factions.containsKey(uuid)) {
                continue;
            }
            RankProfile p = store.get(uuid);
            roomTiers.put(uuid, p != null ? RankTier.byScore(p.rankScore) : RankTier.C);
        }

        for (Map.Entry<UUID, Boolean> entry : wins.entrySet()) {
            UUID uuid = entry.getKey();
            Faction faction = factions.get(uuid);
            if (faction == null) {
                continue; // 无阵营信息（观战/未分配角色等），不参与结算
            }
            boolean win = Boolean.TRUE.equals(entry.getValue());
            String name = names.getOrDefault(uuid, uuid.toString());
            try {
                lines.add(settleOne(server, uuid, name, faction, win, store, config, roomTiers));
                settled++;
            } catch (Exception e) {
                LOGGER.error("[HabiRank] 玩家 {} 结算异常", name, e);
            }
        }
        if (settled > 0) {
            store.markDirty();
            broadcastSummary(server, factions.keySet(), lines);
        }
    }

    private static SettleLine settleOne(MinecraftServer server, UUID uuid, String name, Faction faction,
                                        boolean win, RankStore store, RankConfig config,
                                        Map<UUID, RankTier> roomTiers) {
        RankProfile profile = store.getOrCreate(uuid, name);

        // ---- 无条件累计场次与阵营次数 ----
        profile.totalGames++;
        if (faction.countsTowardGate) {
            profile.bumpFaction(faction);
        }
        profile.lastSettledAt = System.currentTimeMillis();

        // ---- 查表算分（按结算前段位） ----
        RankTier tier = RankTier.byScore(profile.rankScore);
        int delta = ScoreTable.delta(tier, faction.column, win);

        // ---- 房间段位比例修正（逆风减免 / 顺风加罚） ----
        boolean roomAdjusted = false;
        if (config.roomRatioEnabled) {
            int adjusted = applyRoomAdjust(delta, tier, roomTiers, win, config);
            if (adjusted != delta) {
                LOGGER.info("[HabiRank] {} 房间段位修正 {}→{}（高{}低{} / 共{}）",
                        name, delta, adjusted,
                        countHigher(tier, roomTiers), countLower(tier, roomTiers), roomTiers.size());
                delta = adjusted;
                roomAdjusted = true;
            }
        }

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

        String tierDisplay = RankMath.resolve(after).display();
        int actualDelta = after - before; // 保护生效时实际变动可能小于查表 delta

        // ---- S2C 推送（在线玩家） ----
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        if (player != null) {
            ServerPlayNetworking.send(player,
                    new RankUpdatePayload(win, faction.display, after, delta,
                            tierDisplay, protectionUsed));
            if (protectionUsed) {
                player.sendSystemMessage(Component.literal("§6[HabiRank] §e升段保护生效：本局不掉段。"));
            }
            if (roomAdjusted) {
                // 用方向判定提示文案（delta 正负无法区分顺/逆风：顺风获胜加分变小后仍为正）
                boolean uphill = roomTiers.size() >= 2
                        && countHigher(tier, roomTiers) / (double) roomTiers.size() > config.roomRatioThreshold;
                String tip = uphill
                        ? (win ? "逆风局额外加分" : "逆风局少扣分")
                        : (win ? "顺风局加分减少" : "顺风局额外扣分");
                player.sendSystemMessage(Component.literal("§6[HabiRank] §e房间段位比例修正生效：" + tip + "。"));
            }
        }
        return new SettleLine(name, faction.display, win, actualDelta, after, tierDisplay, protectionUsed);
    }

    /**
     * 向本局参与者广播赛后结算汇总（聊天栏多行消息）。
     * <p>
     * 颜色约定：加分 {@code §a}（绿），扣分 {@code §c}（红），段位/阵营 {@code §7}（灰）。
     */
    private static void broadcastSummary(MinecraftServer server, Set<UUID> participants, List<SettleLine> lines) {
        if (lines.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder("§6§l========== 排位赛后结算 ==========§r");
        for (SettleLine line : lines) {
            String deltaColor = line.delta() >= 0 ? "§a" : "§c";
            String sign = line.delta() >= 0 ? "+" : "";
            String resultTag = line.win() ? " §a胜" : " §c负";
            String protTag = line.protectionUsed() ? " §e(保段)" : "";
            sb.append('\n')
                    .append("§f").append(line.name())
                    .append(" §7[").append(line.factionDisplay()).append("]")
                    .append(' ').append(deltaColor).append(sign).append(line.delta())
                    .append(" §7→ §f").append(line.after())
                    .append(" §7(").append(line.tierDisplay()).append(")")
                    .append(resultTag).append(protTag);
        }
        Component msg = Component.literal(sb.toString());
        for (UUID uuid : participants) {
            ServerPlayer p = server.getPlayerList().getPlayer(uuid);
            if (p != null) {
                p.sendSystemMessage(msg);
            }
        }
    }

    /**
     * 房间段位比例修正：
     * <ul>
     *   <li>房间内高段位玩家占比 &gt; 阈值（逆风局）：胜 ×（1+幅度）额外加分，负 ×（1-幅度）少扣分</li>
     *   <li>房间内低段位玩家占比 &gt; 阈值（顺风局）：胜 ×（1-幅度）加分减少，负 ×（1+幅度）多扣分</li>
     * </ul>
     * 段位按大段（RankTier）比较；同段位不计入高/低。单人房不修正。
     */
    private static int applyRoomAdjust(int delta, RankTier myTier, Map<UUID, RankTier> roomTiers,
                                       boolean win, RankConfig config) {
        int total = roomTiers.size();
        if (total < 2) {
            return delta;
        }
        int higher = countHigher(myTier, roomTiers);
        int lower = countLower(myTier, roomTiers);

        double factor;
        if (higher / (double) total > config.roomRatioThreshold) {
            // 逆风局：人多打不过的高段位房间
            factor = win ? 1 + config.roomRatioAdjust : 1 - config.roomRatioAdjust;
        } else if (lower / (double) total > config.roomRatioThreshold) {
            // 顺风局：碾压低段位房间
            factor = win ? 1 - config.roomRatioAdjust : 1 + config.roomRatioAdjust;
        } else {
            return delta;
        }
        return delta == 0 ? 0 : (int) Math.round(delta * factor);
    }

    /** 房间内段位高于我的玩家数（按大段） */
    private static int countHigher(RankTier myTier, Map<UUID, RankTier> roomTiers) {
        int n = 0;
        for (RankTier t : roomTiers.values()) {
            if (t.minScore > myTier.minScore) {
                n++;
            }
        }
        return n;
    }

    /** 房间内段位低于我的玩家数（按大段） */
    private static int countLower(RankTier myTier, Map<UUID, RankTier> roomTiers) {
        int n = 0;
        for (RankTier t : roomTiers.values()) {
            if (t.minScore < myTier.minScore) {
                n++;
            }
        }
        return n;
    }
}
