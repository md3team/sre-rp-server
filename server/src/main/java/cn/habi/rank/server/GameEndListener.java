package cn.habi.rank.server;

import cn.habi.rank.common.Faction;
import cn.habi.rank.common.RankUpdatePayload;
import cn.habi.rank.server.store.RankStore;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.cca.SREGameRoundEndComponent;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.event.OnGameEnd;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 游戏结束监听器。
 * <p>
 * 时序关键点（源自 GameUtils.endGame 源码）：
 * <ol>
 *   <li>OnGameEnd.EVENT 先触发 —— 此时 RoundEndData.hasWin 还是初始 false，
 *       真正的胜负在其后的 gameMode.recordWinStats() 中才写入（setPlayerWin）</li>
 *   <li>角色数据（getRole）在游戏结束后会被清理，只能在事件内同步读取</li>
 * </ol>
 * 因此：事件内同步快照 玩家→阵营 与 玩家名；用 server.execute 把结算排到
 * 本 tick 主任务之后执行（recordWinStats 同步完成后），再读取最终 hasWin。
 */
public final class GameEndListener {

    private static final Logger LOGGER = LoggerFactory.getLogger("habirank");

    private GameEndListener() {}

    public static void register(RankStore store, RankConfig config) {
        OnGameEnd.EVENT.register((level, gameComponent) -> onGameEnd(level, gameComponent, store, config));
    }

    private static void onGameEnd(ServerLevel level, SREGameWorldComponent game,
                                  RankStore store, RankConfig config) {
        try {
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

            // ---- 延迟到 recordWinStats 完成后（同 tick 任务队列末尾）再结算 ----
            level.getServer().execute(() -> {
                try {
                    SREGameRoundEndComponent roundEnd = SREGameRoundEndComponent.KEY.get(level);
                    Map<UUID, Boolean> wins = new HashMap<>();
                    for (SREGameRoundEndComponent.RoundEndData rd : roundEnd.players) {
                        wins.put(rd.player().getId(), rd.hasWin());
                    }
                    SettlementService.settle(level, factions, names, wins, store, config);
                } catch (Exception e) {
                    LOGGER.error("[HabiRank] 延迟结算失败", e);
                }
            });
        } catch (Exception e) {
            LOGGER.error("[HabiRank] 游戏结束事件处理失败", e);
        }
    }
}
