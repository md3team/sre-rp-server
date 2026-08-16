package cn.habi.rank.server.store;

import cn.habi.rank.server.profile.RankProfile;
import net.minecraft.server.MinecraftServer;

import java.util.Collection;
import java.util.UUID;

/**
 * 排位数据存储接口（服务端权威）。
 * 实现：JsonRankStore（默认）；M3 将提供 MysqlRankStore（第三方数据库）。
 */
public interface RankStore {

    void start(MinecraftServer server);

    void stop();

    RankProfile getOrCreate(UUID uuid, String name);

    RankProfile get(UUID uuid);

    /** 按玩家名查找档案（区分大小写精确匹配），找不到返回 null。 */
    RankProfile getByName(String name);

    Collection<RankProfile> all();

    void markDirty();
}
