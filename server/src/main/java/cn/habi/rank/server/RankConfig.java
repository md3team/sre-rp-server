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
 * 含：资格门槛、阵营映射覆盖、MySQL 连接（M3 启用）。
 */
public class RankConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger("habirank");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 总开关 */
    public boolean enabled = true;
    /** 资格门槛：总场次 >= 该值（与游戏时长二选一） */
    public int gateTotalGames = 20;
    /** 资格门槛：游戏时长（tick）>= 该值，24000 tick = 1 个游戏日 */
    public long gatePlayTimeTicks = 24000L;
    /** 阵营门槛：每个计数阵营至少游玩次数 */
    public int factionGateGames = 5;
    /** 结算是否需要阵营门槛（关闭后仅总门槛生效） */
    public boolean factionGateEnabled = true;
    /** 排名榜显示条数 */
    public int leaderboardSize = 10;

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
