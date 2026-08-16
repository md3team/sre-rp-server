package cn.habi.rank.server.store;

import cn.habi.rank.server.profile.RankProfile;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JSON 文件存储（默认实现，落 <世界目录>/habirank/profiles.json）。
 * M3 里程碑将新增 MysqlRankStore（第三方数据库，HikariCP），接口不变可平滑切换。
 */
public class JsonRankStore implements RankStore {

    private static final Logger LOGGER = LoggerFactory.getLogger("habirank");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long AUTOSAVE_INTERVAL_MS = 5 * 60 * 1000L;

    private final Map<UUID, RankProfile> profiles = new ConcurrentHashMap<>();
    private final Object ioLock = new Object();

    private Path file;
    private volatile boolean dirty = false;
    private Thread autosaveThread;

    @Override
    public void start(MinecraftServer server) {
        file = server.getWorldPath(LevelResource.ROOT).resolve("habirank").resolve("profiles.json");
        load();
        autosaveThread = new Thread(this::autosaveLoop, "habirank-autosave");
        autosaveThread.setDaemon(true);
        autosaveThread.start();
        LOGGER.info("[HabiRank] JSON 存储就绪：{}", file);
    }

    @Override
    public void stop() {
        if (autosaveThread != null) {
            autosaveThread.interrupt();
        }
        save();
    }

    @Override
    public RankProfile getOrCreate(UUID uuid, String name) {
        RankProfile p = profiles.computeIfAbsent(uuid, RankProfile::new);
        if (name != null && !name.isBlank()) {
            p.name = name;
        }
        return p;
    }

    @Override
    public RankProfile get(UUID uuid) {
        return profiles.get(uuid);
    }

    @Override
    public RankProfile getByName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        for (RankProfile p : profiles.values()) {
            if (name.equalsIgnoreCase(p.name)) {
                return p;
            }
        }
        return null;
    }

    @Override
    public Collection<RankProfile> all() {
        return profiles.values();
    }

    @Override
    public void markDirty() {
        dirty = true;
    }

    private void autosaveLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(AUTOSAVE_INTERVAL_MS);
                if (dirty) {
                    save();
                }
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void load() {
        try {
            if (file != null && Files.exists(file)) {
                Type type = new TypeToken<Map<String, SerializedProfile>>() {}.getType();
                Map<String, SerializedProfile> raw = GSON.fromJson(Files.readString(file), type);
                if (raw != null) {
                    raw.forEach((k, sp) -> {
                        try {
                            RankProfile p = sp.toProfile();
                            profiles.put(p.uuid, p);
                        } catch (Exception e) {
                            LOGGER.warn("[HabiRank] 档案解析失败，跳过 {}", k, e);
                        }
                    });
                }
                LOGGER.info("[HabiRank] 已加载 {} 份排位档案", profiles.size());
            }
        } catch (Exception e) {
            LOGGER.error("[HabiRank] 排位档案加载失败", e);
        }
    }

    public void save() {
        synchronized (ioLock) {
            try {
                if (file == null) return;
                Files.createDirectories(file.getParent());
                java.util.LinkedHashMap<String, SerializedProfile> out = new java.util.LinkedHashMap<>();
                profiles.values().stream()
                        .sorted((a, b) -> Integer.compare(b.rankScore, a.rankScore))
                        .forEach(p -> out.put(p.uuid.toString(), SerializedProfile.of(p)));
                Files.writeString(file, GSON.toJson(out));
                dirty = false;
            } catch (IOException e) {
                LOGGER.error("[HabiRank] 排位档案保存失败", e);
            }
        }
    }

    /** Gson 序列化视图 */
    public static class SerializedProfile {
        public String uuid;
        public String name;
        public int rankScore;
        public int elo;
        public int totalGames;
        public Map<String, Integer> factionCounts;
        public boolean protectionActive;
        public long lastSettledAt;

        static SerializedProfile of(RankProfile p) {
            SerializedProfile sp = new SerializedProfile();
            sp.uuid = p.uuid.toString();
            sp.name = p.name;
            sp.rankScore = p.rankScore;
            sp.elo = p.elo;
            sp.totalGames = p.totalGames;
            sp.factionCounts = new java.util.LinkedHashMap<>();
            p.factionCounts.forEach((f, c) -> sp.factionCounts.put(f.name(), c));
            sp.protectionActive = p.protectionActive;
            sp.lastSettledAt = p.lastSettledAt;
            return sp;
        }

        RankProfile toProfile() {
            RankProfile p = new RankProfile(UUID.fromString(uuid));
            if (name != null) p.name = name;
            p.rankScore = rankScore;
            p.elo = elo;
            p.totalGames = totalGames;
            if (factionCounts != null) {
                factionCounts.forEach((k, v) -> {
                    try {
                        p.factionCounts.put(cn.habi.rank.common.Faction.valueOf(k), v);
                    } catch (IllegalArgumentException ignored) {
                    }
                });
            }
            p.protectionActive = protectionActive;
            p.lastSettledAt = lastSettledAt;
            return p;
        }
    }
}
