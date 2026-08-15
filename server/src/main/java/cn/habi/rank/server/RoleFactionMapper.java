package cn.habi.rank.server;

import cn.habi.rank.common.Faction;
import io.wifi.starrailexpress.api.SRERole;

import java.util.Map;

/**
 * SRE 角色 → 排位阵营映射。
 * 优先级：config 覆盖表（roleFactionOverrides，按角色完整 ID）> 自动推断。
 * <p>
 * 自动推断规则（依据 SRERole 标志位）：
 * <ul>
 *   <li>isInnocent → 平民（警长在 SRE 中无独立标志位，必须走覆盖表，默认已内置 tmm:sheriff）</li>
 *   <li>isNeutralForKiller → 偏狼</li>
 *   <li>isNeutrals → 中立</li>
 *   <li>canUseKiller → 杂（狼）</li>
 *   <li>其余 → 中立偏狼（按中立结算但不计数，保守处理）</li>
 * </ul>
 */
public class RoleFactionMapper {

    private final Map<String, String> overrides;

    public RoleFactionMapper(RankConfig config) {
        this.overrides = config.roleFactionOverrides;
    }

    public Faction map(SRERole role) {
        if (role == null) {
            return null;
        }
        String id = role.identifier().toString();
        Faction overridden = Faction.parse(overrides.get(id), null);
        if (overridden != null) {
            return overridden;
        }
        return infer(role);
    }

    private Faction infer(SRERole role) {
        if (role.isInnocent()) {
            return Faction.VILLAGER;
        }
        if (role.isNeutralForKiller()) {
            return Faction.WOLF_LEANING;
        }
        if (role.isNeutrals()) {
            return Faction.NEUTRAL;
        }
        if (role.canUseKiller()) {
            return Faction.WOLF;
        }
        return Faction.NEUTRAL_WOLF_LEANING;
    }
}
