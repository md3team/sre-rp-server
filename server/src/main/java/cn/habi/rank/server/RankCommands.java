package cn.habi.rank.server;

import cn.habi.rank.common.RankMath;
import cn.habi.rank.common.RankTier;
import cn.habi.rank.common.RankUpdatePayload;
import cn.habi.rank.server.profile.RankProfile;
import cn.habi.rank.server.store.RankStore;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 排位指令：/habirank me（自查）、/habirank top（榜单）、/habirank set（改分，OP）、
 * /habirank add（加减分，OP）、/habirank reload（重载配置，OP）。
 */
public final class RankCommands {

    private RankCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, RankStore store, RankConfig config) {
        dispatcher.register(Commands.literal("habirank")
                .then(Commands.literal("me").executes(ctx -> me(ctx, store, config)))
                .then(Commands.literal("top").executes(ctx -> top(ctx, store, config)))
                .then(Commands.literal("set").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .then(Commands.argument("score", IntegerArgumentType.integer(0, 99999))
                                        .executes(ctx -> set(ctx, store, config)))))
                .then(Commands.literal("add").requires(src -> src.hasPermission(2))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .then(Commands.argument("delta", IntegerArgumentType.integer(-99999, 99999))
                                        .executes(ctx -> add(ctx, store, config)))))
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
            // 兜底：旧版本服务端尚未建档时，查询即建档（初始 1000 分）
            p = store.getOrCreate(player.getUUID(), player.getGameProfile().getName());
            store.markDirty();
        }
        final RankProfile profile = p;
        String tier = RankMath.resolve(profile.rankScore).display();
        String next = profile.rankScore < 800 ? "→ C- 还差 " + (800 - profile.rankScore)
                : profile.rankScore < 1750 ? "→ 下一小段还差 " + (nextFloor(profile.rankScore) - profile.rankScore)
                : "已达 TOPER 分数线（还需全服前 50）";
        ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                "§6[HabiRank] §f%s §7：RANK §e%d§7（%s）§7 | 场次 §e%d§7 | %s",
                player.getGameProfile().getName(), profile.rankScore, tier, profile.totalGames, next)), false);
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

    /** /habirank set <玩家> <分数>：把 RANK 分直接设为指定值（OP）。 */
    private static int set(CommandContext<CommandSourceStack> ctx, RankStore store, RankConfig config) {
        String name = StringArgumentType.getString(ctx, "player");
        int score = IntegerArgumentType.getInteger(ctx, "score");
        RankProfile p = resolvePlayer(ctx, store, name);
        if (p == null) {
            ctx.getSource().sendFailure(Component.literal("§6[HabiRank] §c未找到玩家档案：§f" + name
                    + " §7（该玩家尚未进服）"));
            return 0;
        }
        int old = p.rankScore;
        p.rankScore = score;
        store.markDirty();
        ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                "§6[HabiRank] §a已将 §f%s §7的 RANK 分 §e%d§7→§e%d§7（%s）",
                p.name, old, p.rankScore, RankMath.resolve(p.rankScore).display())), true);
        return 1;
    }

    /** /habirank add <玩家> <增量>：在现有分上加/减指定量（OP）。 */
    private static int add(CommandContext<CommandSourceStack> ctx, RankStore store, RankConfig config) {
        String name = StringArgumentType.getString(ctx, "player");
        int delta = IntegerArgumentType.getInteger(ctx, "delta");
        RankProfile p = resolvePlayer(ctx, store, name);
        if (p == null) {
            ctx.getSource().sendFailure(Component.literal("§6[HabiRank] §c未找到玩家档案：§f" + name
                    + " §7（该玩家尚未进服）"));
            return 0;
        }
        int old = p.rankScore;
        p.rankScore = Math.max(0, p.rankScore + delta);
        store.markDirty();
        ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                "§6[HabiRank] §a已为 §f%s §7调整 §e%+d§7：RANK §e%d§7→§e%d§7（%s）",
                p.name, delta, old, p.rankScore, RankMath.resolve(p.rankScore).display())), true);
        return 1;
    }

    /** 解析玩家档案：优先按名字（不区分大小写）在档案库中匹配。 */
    private static RankProfile resolvePlayer(CommandContext<CommandSourceStack> ctx, RankStore store, String name) {
        // 先精确匹配
        RankProfile byName = store.getByName(name);
        if (byName != null) {
            return byName;
        }
        // 在线玩家 UUID 兜底（若档案名刚创建尚未写入临时名）
        ServerPlayer sp = ctx.getSource().getServer().getPlayerList().getPlayerByName(name);
        if (sp != null) {
            RankProfile p = store.get(sp.getUUID());
            return p != null ? p : null;
        }
        return null;
    }
}
