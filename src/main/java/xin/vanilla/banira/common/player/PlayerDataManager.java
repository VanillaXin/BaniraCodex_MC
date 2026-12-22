package xin.vanilla.banira.common.player;

import net.minecraft.nbt.CompoundNBT;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import xin.vanilla.banira.common.util.NBTUtils;

import javax.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.LinkOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 玩家数据管理
 */
public final class PlayerDataManager {
    private static final Logger LOGGER = LogManager.getLogger();

    // suffix -> instance
    private static final Map<String, PlayerDataManager> INSTANCES = new ConcurrentHashMap<>();

    private final Supplier<Path> playerDataDirSupplier;
    private final @Nullable Supplier<Path> legacyPlayerDataBaseSupplier;
    private final String modId;
    /**
     * 新区 NBT 相对 {@code playerDataDirSupplier} 的子目录，空串表示直接存于该根目录下
     */
    private final String suffix;
    /**
     * 旧版迁移时相对 {@code legacyPlayerDataBaseSupplier} 的子目录；为 null 时与 {@link #suffix} 相同
     */
    private final @Nullable String legacyMigrationSubdir;

    // 实例的缓存与锁
    private final Map<UUID, CachedPlayerData> playerCache = new ConcurrentHashMap<>();
    private final Map<Path, ReentrantLock> fileLocks = new ConcurrentHashMap<>();

    private PlayerDataManager(
            Supplier<Path> playerDataDirSupplier,
            @Nullable Supplier<Path> legacyPlayerDataBaseSupplier,
            String modId,
            String suffix,
            @Nullable String legacyMigrationSubdir
    ) {
        this.playerDataDirSupplier = playerDataDirSupplier;
        this.legacyPlayerDataBaseSupplier = legacyPlayerDataBaseSupplier;
        this.modId = modId;
        this.suffix = sanitizeSuffix(suffix);
        this.legacyMigrationSubdir = legacyMigrationSubdir == null ? null : sanitizeSuffix(legacyMigrationSubdir);
    }


    /**
     * 获取已存在实例
     */
    public static @Nullable PlayerDataManager getInstance(String suffix) {
        if (suffix == null) suffix = "";
        return INSTANCES.get(sanitizeSuffixStatic(suffix));
    }

    /**
     * 创建或获取实例
     *
     * @param playerDataDirSupplier 延迟提供玩家 NBT 根目录（通常为 {@code world/VanillaXin/playerdata}）
     * @param suffix                实例标识符
     */
    public static PlayerDataManager getOrCreateInstance(Supplier<Path> playerDataDirSupplier, String modId, String suffix) {
        return getOrCreateInstance(playerDataDirSupplier, null, modId, suffix);
    }

    /**
     * 创建或获取实例；若提供 {@code legacyPlayerDataBaseSupplier}，则在新区无文件且旧版路径存在文件时自动迁移。
     *
     * @param playerDataDirSupplier        新区玩家 NBT 根目录
     * @param legacyPlayerDataBaseSupplier 旧版 {@code world/playerdata} 目录，可为 null
     * @param suffix                       新区实例子目录名，空串表示 NBT 直接位于 {@code playerDataDirSupplier} 根下
     */
    public static PlayerDataManager getOrCreateInstance(
            Supplier<Path> playerDataDirSupplier,
            @Nullable Supplier<Path> legacyPlayerDataBaseSupplier,
            String modId,
            String suffix
    ) {
        return getOrCreateInstance(playerDataDirSupplier, legacyPlayerDataBaseSupplier, modId, suffix, null);
    }

    /**
     * @param legacyMigrationSubdir 旧版数据所在子目录（相对 {@code world/playerdata}）；为 null 时与 {@code suffix} 相同
     */
    public static PlayerDataManager getOrCreateInstance(
            Supplier<Path> playerDataDirSupplier,
            @Nullable Supplier<Path> legacyPlayerDataBaseSupplier,
            String modId,
            String suffix,
            @Nullable String legacyMigrationSubdir
    ) {
        String key = sanitizeSuffixStatic(suffix);
        return INSTANCES.computeIfAbsent(key, k -> {
            LOGGER.info("Creating PlayerDataManager instance for suffix '{}'", k.isEmpty() ? "(root)" : k);
            return new PlayerDataManager(playerDataDirSupplier, legacyPlayerDataBaseSupplier, modId, k, legacyMigrationSubdir);
        });
    }

    /**
     * 移除并关闭实例
     */
    public static void removeInstance(String suffix) {
        String key = sanitizeSuffixStatic(suffix);
        INSTANCES.remove(key);
        LOGGER.info("Removed PlayerDataManager instance for suffix '{}'", key);
    }


    private static final class CachedPlayerData {
        volatile CompoundNBT root;
        @Nullable
        CompoundNBT persistedRoot;
        volatile boolean dirty = false;

        CachedPlayerData(CompoundNBT root, boolean persisted, boolean migratedFromLegacy) {
            this.root = root;
            this.persistedRoot = persisted ? root.copy() : null;
            this.dirty = migratedFromLegacy;
        }
    }

    /**
     * 清空此实例的内存缓存
     */
    public void clearCache() {
        playerCache.clear();
        fileLocks.clear();
        LOGGER.info("PlayerDataManager[{}] cache cleared.", suffix);
    }

    /**
     * 获取或创建当前 mod 的节点
     *
     * @return 缓存中节点的引用
     */
    public CompoundNBT getOrCreate(UUID playerUuid) {
        return getOrCreate(playerUuid, this.modId);
    }

    /**
     * 获取或创建某个 mod 的节点
     *
     * @return 缓存中节点的引用
     */
    public CompoundNBT getOrCreate(UUID playerUuid, String modId) {
        CachedPlayerData cached = loadRoot(playerUuid, false);
        synchronized (cached) {
            CompoundNBT node = nodeOf(cached.root, modId);
            if (node == null) node = new CompoundNBT();
            cached.root.put(modId, node);
            cached.dirty = true;
            return node;
        }
    }

    /**
     * 覆盖某个 mod 的节点
     * tag 为 null 时会移除该节点，但不从 cache 中移除整玩家数据
     */
    public void put(UUID playerUuid, CompoundNBT tag) {
        put(playerUuid, this.modId, tag);
    }

    /**
     * 覆盖某个 mod 的节点
     * tag 为 null 时会移除该节点，但不从 cache 中移除整玩家数据
     */
    public void put(UUID playerUuid, String modId, CompoundNBT tag) {
        CachedPlayerData cached = loadRoot(playerUuid, false);
        synchronized (cached) {
            CompoundNBT existing = nodeOf(cached.root, modId);
            if (tag == null) {
                if (existing != null) {
                    cached.root.remove(modId);
                    cached.dirty = true;
                }
            } else {
                cached.root.put(modId, tag);
                cached.dirty = true;
            }
        }
    }

    /**
     * 从磁盘读取某玩家的 root 并返回该 mod 的节点
     */
    public CompoundNBT loadFromDisk(UUID playerUuid) {
        return loadFromDisk(playerUuid, this.modId);
    }

    /**
     * 从磁盘读取某玩家的 root 并返回该 mod 的节点
     */
    public CompoundNBT loadFromDisk(UUID playerUuid, String modId) {
        CachedPlayerData cached = loadRoot(playerUuid, true);
        synchronized (cached) {
            CompoundNBT node = nodeOf(cached.root, modId);
            if (node == null) {
                node = new CompoundNBT();
                cached.root.put(modId, node);
                cached.dirty = true;
            }
            return node;
        }
    }

    private static @Nullable CompoundNBT nodeOf(CompoundNBT root, String modId) {
        if (!root.contains(modId)) return null;
        if (!(root.get(modId) instanceof CompoundNBT)) {
            throw new UncheckedIOException(new IOException("Invalid player data node: " + modId));
        }
        return (CompoundNBT) root.get(modId);
    }

    /**
     * 从 cache 中删除某个 mod 的节点
     */
    public void remove(UUID playerUuid) {
        remove(playerUuid, this.modId);
    }

    /**
     * 从 cache 中删除某个 mod 的节点
     */
    public void remove(UUID playerUuid, String modId) {
        CachedPlayerData cached = playerCache.get(playerUuid);
        if (cached == null) return;
        synchronized (cached) {
            if (nodeOf(cached.root, modId) != null) {
                cached.root.remove(modId);
                cached.dirty = true;
            }
        }
    }

    /**
     * 保存指定玩家的变更，失败时保留待写数据。
     */
    public boolean saveToDisk(UUID playerUuid) {
        CachedPlayerData cached = playerCache.get(playerUuid);
        if (cached == null) {
            return true;
        }
        File file = getPlayerDataFile(playerUuid);
        Path filePath = file.toPath();
        ReentrantLock lock = fileLocks.computeIfAbsent(filePath, p -> new ReentrantLock());
        lock.lock();
        try {
            CompoundNBT snapshot;
            synchronized (cached) {
                if (!cached.dirty) return true;
                if (cached.persistedRoot != null && cached.root.equals(cached.persistedRoot)) {
                    cached.dirty = false;
                    return true;
                }
                // 只在短锁内复制；压缩和文件替换不阻塞内存数据读写。
                snapshot = cached.root.copy();
            }
            atomicWrite(snapshot, file, cached.persistedRoot);
            synchronized (cached) {
                cached.persistedRoot = snapshot;
                cached.dirty = !cached.root.equals(snapshot);
            }
            return true;
        } catch (IOException e) {
            LOGGER.error("PlayerDataManager[{}] failed to write {}", suffix, file, e);
            return false;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 尝试保存所有 dirty 缓存项
     */
    public void saveAll() {
        for (UUID uuid : playerCache.keySet()) {
            saveToDisk(uuid);
        }
    }

    private CachedPlayerData loadRoot(UUID uuid, boolean reload) {
        CachedPlayerData cached = playerCache.get(uuid);
        if (!reload && cached != null) return cached;

        File file = getPlayerDataFile(uuid);
        ReentrantLock lock = fileLocks.computeIfAbsent(file.toPath(), p -> new ReentrantLock());
        lock.lock();
        try {
            cached = playerCache.get(uuid);
            if (!reload && cached != null) return cached;

            if (!missing(file)) {
                cached = new CachedPlayerData(NBTUtils.readCompressed(file), true, false);
            } else {
                if (cached != null && cached.persistedRoot != null) {
                    throw new IOException("Player data disappeared: " + file);
                }
                File legacy = getLegacyPlayerDataFile(uuid);
                boolean migrate = legacy != null && !missing(legacy);
                cached = new CachedPlayerData(migrate ? NBTUtils.readCompressed(legacy) : new CompoundNBT(), false, migrate);
            }
            playerCache.put(uuid, cached);
            return cached;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to load player data " + file, e);
        } finally {
            lock.unlock();
        }
    }

    // 只有确认主文件不存在且没有中断写入的痕迹时，才允许新建或从旧位置迁移。
    private static boolean missing(File file) throws IOException {
        Path path = file.toPath();
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(path.resolveSibling(file.getName() + ".bak"), LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(path.resolveSibling(file.getName() + ".tmp"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Player data needs recovery: " + file);
        }
        return true;
    }

    private File getPlayerDataFile(UUID uuid) {
        Path base = playerDataDirSupplier.get();
        Path dirPath = suffix.isEmpty() ? base : base.resolve(suffix);
        File dir = dirPath.toFile();
        if (!dir.exists()) {
            if (!dir.mkdirs()) {
                LOGGER.debug("PlayerDataManager[{}] could not create dir: {}", suffix.isEmpty() ? "(root)" : suffix, dir.getAbsolutePath());
            }
        }
        return new File(dir, uuid + ".nbt");
    }

    private String effectiveLegacySubdir() {
        return legacyMigrationSubdir != null ? legacyMigrationSubdir : suffix;
    }

    private @Nullable File getLegacyPlayerDataFile(UUID uuid) {
        if (legacyPlayerDataBaseSupplier == null) {
            return null;
        }
        Path base = legacyPlayerDataBaseSupplier.get();
        if (base == null) {
            return null;
        }
        String leg = effectiveLegacySubdir();
        Path legacyDir = leg.isEmpty() ? base : base.resolve(leg);
        return legacyDir.resolve(uuid + ".nbt").toFile();
    }

    private void atomicWrite(CompoundNBT root, File file, @Nullable CompoundNBT previous) throws IOException {
        boolean absent = missing(file);
        if (absent != (previous == null) || (!absent && !NBTUtils.readCompressed(file).equals(previous))) {
            throw new IOException("Player data changed on disk: " + file);
        }
        Path target = file.toPath();
        Path backup = target.resolveSibling(file.getName() + ".bak");
        Path copy = null;
        try {
            if (!absent) {
                copy = Files.createTempFile(target.getParent(), file.getName(), ".bak.tmp");
                Files.copy(target, copy, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!NBTUtils.writeCompressed(root, file)) throw new IOException("Failed to save " + file);
            // 主文件已成功替换后才轮换备份。轮换失败时保留两份可恢复的副本。
            if (copy != null) {
                try {
                    Files.move(copy, backup, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    LOGGER.error("Could not rotate backup {}, previous data retained at {}", backup, copy, e);
                }
                copy = null;
            }
        } finally {
            if (copy != null) Files.deleteIfExists(copy);
        }
    }

    private static String sanitizeSuffixStatic(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("[/\\\\]+", "_");
    }

    private String sanitizeSuffix(String s) {
        return sanitizeSuffixStatic(s);
    }


    /**
     * 返回当前 registry 的快照（仅用于调试）
     */
    public static Map<String, PlayerDataManager> listInstances() {
        return new ConcurrentHashMap<>(INSTANCES);
    }

}
