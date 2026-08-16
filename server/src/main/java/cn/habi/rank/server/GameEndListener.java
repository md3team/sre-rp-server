package cn.habi.rank.server;

import cn.habi.rank.common.Faction;
import cn.habi.rank.server.store.RankStore;
import io.wifi.starrailexpress.api.GameMode;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.cca.SREGameRoundEndComponent;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.event.OnGameEnd;
import io.wifi.starrailexpress.game.GameUtils;
import io.wifi.starrailexpress.game.roles.SpecialGameModeRoles;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 游戏结束监听器。
 * <p>
 * 时序关键点（源自 GameUtils.endGame/finalizeGame 源码）：
 * <ol>
 *   <li><code>OnGameEnd.EVENT</code> 在 <code>finalizeGame()</code> 内先触发 —— 此时
 *       <code>RoundEndData.hasWin</code> 还是初始 false，
 *       真正的胜负在其后紧接着的 <code>gameMode.recordWinStats()</code> 中才写入（setPlayerWin）</li>
 *   <li>角色数据（getRole）在游戏结束后会被清理，只能在事件内同步读取</li>
 * </ol>
 * <p>
 * 因此处理分两步：
 * <ul>
 *   <li><b>事件内</b>：同步快照 玩家→阵营 与 玩家名（此时角色还可用）。</li>
 *   <li><b>下一个服务端 tick 开头</b>（<code>START_SERVER_TICK</code>）：此时 SRE 已在
 *       事件所在 tick 内同步跑完 <code>recordWinStats()</code>，<code>hasWin</code> 已写入，
 *       再读取最终胜负并结算。</li>
 * </ul>
 * <p>
 * ⚠️ 不能用 <code>server.execute(延迟结算)</code>：Minecraft 的
 * <code>MinecraftServer.execute()</code> 在<b>服务器线程</b>上调用时会<b>立即同步执行</b>
 * （并不排队到 tick 末尾），导致结算发生在 <code>recordWinStats()</code> 之前，
 * 所有人 hasWin=false、被误判为全负而扣分。
 */
public final class GameEndListener {

    private static final Logger LOGGER = LoggerFactory.getLogger("habirank");

    private GameEndListener() {}

    /** 待结算的队列（事件内已同步快照阵营/名字，胜负待 recordWinStats 写入后再读取） */
    private static final ConcurrentLinkedQueue<PendingSettle> PENDING = new ConcurrentLinkedQueue<>();

    /** register 时注入的存储与配置 */
    private static RankStore store;
    private static RankConfig config;

    /**
     * 影响排位分的模式白名单（identifier 字符串）。
     * <p>
     * 命名空间源自 StarRailExpressID / SREGameModes：
     * <ul>
     *   <li>普通谋杀 MURDER          = {@code sre:murder}</li>
     *   <li>经典模式 TRADITION       = {@code sre:tradition}</li>
     *   <li>亡命徒 LOOSE_ENDS        = {@code wathe:loose_ends}</li>
     *   <li>邪恶战争 EVIL_WAR        = {@code xiao_hei_hand:evil_war}</li>
     *   <li>轮选 ROLE_ROTATION       = {@code haiman:role_rotation}</li>
     * </ul>
     * 其余模式（赌徒、恋人、难民、躲猫猫、TNT 等娱乐模式）一律不结算排位分。
     */
    private static final Set<String> RANKED_GAME_MODES = Set.of(
            "sre:murder",
            "sre:tradition",
            "wathe:loose_ends",
            "xiao_hei_hand:evil_war",
            "haiman:role_rotation"
    );

    /**
     * 事件内收集的数据快照。
     * <p>
     * {@code wins} 为事件内已经判好的胜负快照（亡命徒、以及经典/邪恶战争等
     * SRE 不写 hasWin 的模式在此直接算好；普通谋杀/轮选等 SRE 会写 hasWin 的
     * 模式则传 {@code null}，由 {@code flushPending} 在下一 tick 读 hasWin）。
     * <p>
     * ⚠️ 之所以必须在<b>事件内</b>判胜负：SRE 的 {@code finalizeGame} 在事件所在
     * tick 内紧接着执行 {@code clearRoleMap} 清空角色。若等到下一 tick 再补调
     * {@code GameUtils.recordWinStats}，此时 {@code getRole} 全部为 null，所有玩家
     * 都会被判定为失败 → 全员扣分。
     */
    private record PendingSettle(ServerLevel level, Map<UUID, Faction> factions,
                                 Map<UUID, String> names, Map<UUID, Boolean> wins) {}

    public static void register(RankStore store, RankConfig config) {
        GameEndListener.store = store;
        GameEndListener.config = config;
        OnGameEnd.EVENT.register((level, gameComponent) -> onGameEnd(level, gameComponent));
        // 下一个 tick 开头执行待处理的结算（保证 SRE recordWinStats 已写完胜负）
        ServerTickEvents.START_SERVER_TICK.register(GameEndListener::flushPending);
    }

    private static void onGameEnd(ServerLevel level, SREGameWorldComponent game) {
        try {
            // ---- 模式白名单过滤：非白名单模式不结算排位分 ----
            GameMode gameMode = game.getGameMode();
            if (gameMode == null || !RANKED_GAME_MODES.contains(gameMode.identifier.toString())) {
                return;
            }
            // ---- 事件线程内同步快照（角色随后可能被清理） ----
            RoleFactionMapper mapper = new RoleFactionMapper(config);
            Map<UUID, Faction> factions = new HashMap<>();
            Map<UUID, String> names = new HashMap<>();
            for (ServerPlayer player : level.players()) {
                SRERole role = game.getRole(player);
                if (role == null) {
                    continue; // 与 SRE recordWinStats 同口径：无角色不参与
                }
                Faction faction = mapper.map(role);
                if (faction != null) {
                    factions.put(player.getUUID(), faction);
                    names.put(player.getUUID(), player.getGameProfile().getName());
                }
            }
            if (factions.isEmpty()) {
                return;
            }
            // ---- 事件内判定胜负快照（此时角色仍有效、winStatus 已由 setRoundEndData 写入）----
            SREGameRoundEndComponent roundEnd = SREGameRoundEndComponent.KEY.get(level);
            GameUtils.WinStatus winStatus = roundEnd.getWinStatus();
            UUID looseEndWinner = game.getLooseEndWinner();
            Map<UUID, Boolean> wins = null;
            // 亡命徒(LOOSE_ENDS)：SRE 不写 hasWin，按“最后幸存者获胜、其余失败”判定
            if (winStatus == GameUtils.WinStatus.LOOSE_END && looseEndWinner != null) {
                wins = new HashMap<>();
                for (UUID uuid : factions.keySet()) {
                    wins.put(uuid, uuid.equals(looseEndWinner));
                }
            }
            // 经典/邪恶战争等 shouldRecordPlayerStats()=false 的白名单模式：
            // SRE 不会写 hasWin，需我们按 winStatus + 角色在事件内直接判定胜负
            else if (gameMode.shouldRecordPlayerStats() == false) {
                wins = judgeWinsByRole(level, game, roundEnd, gameMode);
            }
            // 普通谋杀/轮选等 SRE 会写入 hasWin 的模式：wins 置 null，由 flushPending 读取 hasWin
            PENDING.add(new PendingSettle(level, factions, names, wins));
        } catch (Exception e) {
            LOGGER.error("[HabiRank] 游戏结束事件处理失败", e);
        }
    }

    /**
     * 在事件内（角色仍有效时）为「SRE 不写 hasWin」的排位模式（经典/邪恶战争）判定胜负。
     * <p>
     * 胜者判定对齐 {@link GameUtils#recordWinStats} 的 {@code onlyOneWinner=false} 分支：
     * <ul>
     *   <li>KILLERS → 随杀手胜利（{@code role.winWithKiller()}）</li>
     *   <li>TIME / PASSENGERS → 好人阵营胜利（{@code role.winWithInnocent()}）</li>
     *   <li>LOOSE_END → 亡命徒角色胜利（对齐邪恶战争的 lastLooseEnds：TMMRoles.LOOSE_END / SUPER_LOOSE_END）</li>
     *   <li>CUSTOM / CUSTOM_COMPONENT → 命中 roundEnd.CustomWinnerID 的角色</li>
     *   <li>其余 → 全败</li>
     * </ul>
     */
    private static Map<UUID, Boolean> judgeWinsByRole(ServerLevel level, SREGameWorldComponent game,
            SREGameRoundEndComponent roundEnd, GameMode gameMode) {
        Map<UUID, Boolean> wins = new HashMap<>();
        GameUtils.WinStatus ws = roundEnd.getWinStatus();
        for (ServerPlayer player : level.players()) {
            SRERole role = game.getRole(player);
            if (role == null) {
                continue;
            }
            boolean isWinner = false;
            switch (ws) {
                case KILLERS -> isWinner = role.winWithKiller();
                case TIME, PASSENGERS -> isWinner = role.winWithInnocent();
                case LOOSE_END -> isWinner = isLooseEndRole(game, player, role);
                case CUSTOM, CUSTOM_COMPONENT -> {
                    String path = role.identifier().getPath();
                    isWinner = roundEnd.CustomWinnerID != null && roundEnd.CustomWinnerID.equals(path);
                }
                case LOVERS -> isWinner = roundEnd.CustomWinnerPlayers.contains(player.getUUID());
                default -> {
                    // NONE 等：本局无明确胜者，全判负
                }
            }
            wins.put(player.getUUID(), isWinner);
        }
        return wins;
    }

    /** 是否为亡命徒角色（对齐邪恶战争胜局判定：普通亡命徒 或 超级亡命徒）。 */
    private static boolean isLooseEndRole(SREGameWorldComponent game, ServerPlayer player, SRERole role) {
        return game.isRole(player, TMMRoles.LOOSE_END)
                || game.isRole(player, SpecialGameModeRoles.SUPER_LOOSE_END);
    }

    /** 下一个 tick 读取最终胜负并结算（recordWinStats 已在上一 tick 内同步完成）。 */
    private static void flushPending(MinecraftServer server) {
        while (true) {
            PendingSettle pending = PENDING.poll();
            if (pending == null) {
                return;
            }
            try {
                ServerLevel level = pending.level();
                Map<UUID, Boolean> wins = pending.wins();
                if (wins == null) {
                    // 普通谋杀/轮选等 SRE 会写 hasWin 的模式：读 SRE 已写入的胜负
                    SREGameRoundEndComponent roundEnd = SREGameRoundEndComponent.KEY.get(level);
                    wins = new HashMap<>();
                    for (SREGameRoundEndComponent.RoundEndData rd : roundEnd.players) {
                        wins.put(rd.player().getId(), rd.hasWin());
                    }
                }
                SettlementService.settle(level, pending.factions(), pending.names(), wins, store, config);
            } catch (Exception e) {
                LOGGER.error("[HabiRank] 延迟结算失败", e);
            }
        }
    }
}
