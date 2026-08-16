package cn.habi.rank.server;

import cn.habi.rank.common.Faction;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 排位配置（config/habirank.json）。
 * 玩家进服即建档、对局结算直接计分（无资格前置要求）。
 * 含：阵营映射覆盖、MySQL 连接（M3 启用）。
 */
public class RankConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("habirank");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 总开关 */
    public boolean enabled = true;
    /** 排名榜显示条数 */
    public int leaderboardSize = 10;

    /** 房间段位比例修正开关（默认开） */
    public boolean roomRatioEnabled = true;
    /** 触发阈值：房间内高/低段位玩家占比超过该值即触发修正（默认 30%） */
    public double roomRatioThreshold = 0.30;
    /** 修正幅度：逆风局 胜×（1+幅度）/负×（1-幅度）；顺风局 胜×（1-幅度）/负×（1+幅度） */
    public double roomRatioAdjust = 0.30;

    /** 角色ID → 阵营 覆盖表（优先级高于自动推断），例："tmm:sheriff" → "SHERIFF" */
    public Map<String, String> roleFactionOverrides = new LinkedHashMap<>();

    /** 第三方数据库（M3 接入，当前占位） */
    public Mysql mysql = new Mysql();

    public static class Mysql {
        public boolean enabled = false;
        public String host = "127.0.0.1";
        public int port = 3306;
        public String database = "habirank";
        public String user = "habirank";
        public String password = "";
        public int poolSize = 8;
    }

    public static RankConfig load(Path configDir) {
        Path file = configDir.resolve("habirank.json");
        RankConfig cfg = new RankConfig();
        cfg.roleFactionOverrides.put("tmm:sheriff", Faction.SHERIFF.name());
        if (Files.exists(file)) {
            try {
                Type type = new TypeToken<RankConfig>() {}.getType();
                RankConfig loaded = GSON.fromJson(Files.readString(file), type);
                if (loaded != null) {
                    cfg = loaded;
                }
            } catch (Exception e) {
                LOGGER.error("[HabiRank] 配置解析失败，使用默认配置", e);
            }
        }
        try {
            Files.createDirectories(configDir);
            Files.writeString(file, GSON.toJson(cfg));
        } catch (IOException e) {
            LOGGER.warn("[HabiRank] 配置写回失败", e);
        }
        return cfg;
    }

    public static Path defaultConfigDir() {
        return FabricLoader.getInstance().getConfigDir();
    }
}
