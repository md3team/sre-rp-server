package cn.habi.rank.server.profile;

import cn.habi.rank.common.Faction;
import cn.habi.rank.common.RankMath;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * 玩家排位档案（服务端权威数据，落第三方数据库前的内存模型）。
 */
public class RankProfile {

    public final UUID uuid;
    public String name = "";

    /** RANK 分：唯一决定段位升降，初始 1000（C+） */
    public int rankScore = RankMath.INITIAL_SCORE;
    /** 技术分（ELO）：初始 1000，胜 +50 / 负 -10 */
    public int elo = RankMath.INITIAL_ELO;

    /** 总场次（用于资格门槛：场次 >= 20） */
    public int totalGames = 0;

    /** 各阵营游玩次数（用于阵营门槛：每个计数阵营 >= 5；中偏狼不计入） */
    public final Map<Faction, Integer> factionCounts = new EnumMap<>(Faction.class);

    /**
     * 升段保护：升小段后置 true，首次降小段时消耗并保段。
     */
    public boolean protectionActive = false;

    /** 上次结算时间（epoch ms），休眠掉分与 TOPER 维护用 */
    public long lastSettledAt = 0L;

    public RankProfile(UUID uuid) {
        this.uuid = uuid;
    }

    /** 隐藏 MMR = RANK×60% + 技术×40%，仅用于匹配 */
    public int mmr() {
        return RankMath.mmr(rankScore, elo);
    }

    public int factionCount(Faction faction) {
        return factionCounts.getOrDefault(faction, 0);
    }

    public void bumpFaction(Faction faction) {
        factionCounts.merge(faction, 1, Integer::sum);
    }
}
