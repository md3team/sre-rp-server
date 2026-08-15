package cn.habi.rank.server;

import cn.habi.rank.common.RankMath;
import cn.habi.rank.common.RankTier;
import cn.habi.rank.common.RankUpdatePayload;
import cn.habi.rank.server.profile.RankProfile;
import cn.habi.rank.server.store.RankStore;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Comparator;
import java.util.List;

/**
 * 排位指令：/habirank me（自查）、/habirank top（榜单）、/habirank reload（重载配置，OP）。
 */
public final class RankCommands {

    private RankCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, RankStore store, RankConfig config) {
        dispatcher.register(Commands.literal("habirank")
                .then(Commands.literal("me").executes(ctx -> me(ctx, store, config)))
                .then(Commands.literal("top").executes(ctx -> top(ctx, store, config)))
                .then(Commands.literal("reload").requires(src -> src.hasPermission(2))
                        .executes(ctx -> reload(ctx))));
    }

    private static int me(CommandContext<CommandSourceStack> ctx, RankStore store, RankConfig config) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("仅玩家可用"));
            return 0;
        }
        RankProfile p = store.get(player.getUUID());
        if (p == null) {
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "§6[HabiRank] §7暂无档案：先通过资格门槛（场次 ≥" + config.gateTotalGames
                            + " 或游戏时长 ≥1 天；每个阵营 ≥" + config.factionGateGames + " 次）"), false);
            return 1;
        }
        String tier = RankMath.resolve(p.rankScore).display();
        String next = p.rankScore < 800 ? "→ C- 还差 " + (800 - p.rankScore)
                : p.rankScore < 1750 ? "→ 下一小段还差 " + (nextFloor(p.rankScore) - p.rankScore)
                : "已达 TOPER 分数线（还需全服前 50）";
        ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                "§6[HabiRank] §f%s §7：RANK §e%d§7（%s）§7 | 场次 §e%d§7 | %s",
                player.getGameProfile().getName(), p.rankScore, tier, p.totalGames, next)), false);
        return 1;
    }

    private static int nextFloor(int score) {
        if (score >= 1750) return 1750;
        int floor = RankMath.floor(score);
        if (score > floor) return floor;
        return Math.min(1750, floor + 100);
    }

    private static int top(CommandContext<CommandSourceStack> ctx, RankStore store, RankConfig config) {
        List<RankProfile> list = store.all().stream()
                .sorted(Comparator.comparingInt((RankProfile p) -> p.rankScore).reversed())
                .limit(config.leaderboardSize)
                .toList();
        if (list.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.literal("§6[HabiRank] §7榜单暂无数据"), false);
            return 1;
        }
        ctx.getSource().sendSuccess(() -> Component.literal("§6[HabiRank] §f—— 全服排行 ——"), false);
        final int[] rank = {1};
        for (RankProfile p : list) {
            String line = String.format("§e#%d §f%s §7- §e%d§7（%s）",
                    rank[0]++, p.name.isBlank() ? p.uuid : p.name, p.rankScore,
                    RankMath.resolve(p.rankScore).display());
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    private static int reload(CommandContext<CommandSourceStack> ctx) {
        RankConfig cfg = RankConfig.load(RankConfig.defaultConfigDir());
        HabiRankServer.CONFIG = cfg;
        ctx.getSource().sendSuccess(() -> Component.literal("§6[HabiRank] §a配置已重载"), false);
        return 1;
    }
}
