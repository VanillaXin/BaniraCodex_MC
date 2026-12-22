package xin.vanilla.banira.common.util;

import net.minecraft.nbt.*;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.GZIPInputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class NBTUtils {
    private NBTUtils() {
    }

    private static final Logger LOGGER = LogManager.getLogger();

    private static final Pattern PATH_PATTERN = Pattern.compile("([a-zA-Z0-9_]+)(\\[(\\d+)])?");


    // region compressed

    public static CompoundTag readCompressed(InputStream stream) throws IOException {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream)))) {
            CompoundTag root = NbtIo.read(input);
            // 读完根节点后还要检查 gzip 尾部，避免截断或校验失败的文件被接受。
            if (input.read() != -1) throw new IOException("Trailing data after NBT root");
            return root;
        } catch (RuntimeException e) {
            throw new IOException("Invalid compressed NBT", e);
        }
    }

    public static CompoundTag readCompressed(File file) throws IOException {
        try (InputStream stream = Files.newInputStream(file.toPath())) {
            return readCompressed(stream);
        }
    }

    public static boolean writeCompressed(CompoundTag tag, File file) {
        Path target = file.toPath().toAbsolutePath();
        try {
            Path temp = Files.createTempFile(target.getParent(), ".nbt-", ".tmp");
            try {
                try (OutputStream stream = Files.newOutputStream(temp)) {
                    if (!writeCompressed(tag, stream)) return false;
                }
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return true;
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            LOGGER.error("Failed to write compressed file: {}", target, e);
            return false;
        }
    }

    public static boolean writeCompressed(CompoundTag tag, OutputStream stream) {
        try {
            NbtIo.writeCompressed(tag, stream);
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Failed to write compressed stream", e);
            return false;
        }
    }

    // endregion compressed

    // region path

    public static Tag getTagByPath(Tag root, String path) {
        String[] parts = path.split("\\.");
        Tag current = root;

        for (String part : parts) {
            if (current == null) return null;
            Matcher matcher = PATH_PATTERN.matcher(part);
            if (!matcher.matches()) return null;

            String key = matcher.group(1);
            String indexStr = matcher.group(3);

            if (current instanceof CompoundTag) {
                CompoundTag compound = (CompoundTag) current;
                if (!compound.contains(key)) return null;
                current = compound.get(key);
            } else {
                return null;
            }

            if (indexStr != null && current instanceof CollectionTag) {
                int index = Integer.parseInt(indexStr);
                CollectionTag<?> list = (CollectionTag<?>) current;
                if (index < 0 || index >= list.size()) {
                    return null;
                }
                current = list.get(index);
            }
        }

        return current;
    }

    public static String getString(Tag root, String path, String defaultVal) {
        Tag tag = getTagByPath(root, path);
        return (tag instanceof StringTag) ? tag.getAsString() : defaultVal;
    }

    public static boolean getBoolean(Tag root, String path, boolean defaultVal) {
        Tag tag = getTagByPath(root, path);
        if (tag instanceof ByteTag) {
            return ((ByteTag) tag).getAsByte() != 0;
        } else if (tag instanceof IntTag) {
            return ((IntTag) tag).getAsInt() != 0;
        }
        return defaultVal;
    }

    public static int getByte(Tag root, String path, int defaultVal) {
        Tag tag = getTagByPath(root, path);
        return (tag instanceof NumericTag) ? ((NumericTag) tag).getAsByte() : defaultVal;
    }

    public static int getShort(Tag root, String path, int defaultVal) {
        Tag tag = getTagByPath(root, path);
        return (tag instanceof NumericTag) ? ((NumericTag) tag).getAsShort() : defaultVal;
    }

    public static int getInt(Tag root, String path, int defaultVal) {
        Tag tag = getTagByPath(root, path);
        return (tag instanceof NumericTag) ? ((NumericTag) tag).getAsInt() : defaultVal;
    }

    public static float getFloat(Tag root, String path, float defaultVal) {
        Tag tag = getTagByPath(root, path);
        return (tag instanceof NumericTag) ? ((NumericTag) tag).getAsFloat() : defaultVal;
    }

    public static long getLong(Tag root, String path, long defaultVal) {
        Tag tag = getTagByPath(root, path);
        return (tag instanceof NumericTag) ? ((NumericTag) tag).getAsLong() : defaultVal;
    }

    public static double getDouble(Tag root, String path, double defaultVal) {
        Tag tag = getTagByPath(root, path);
        return (tag instanceof NumericTag) ? ((NumericTag) tag).getAsDouble() : defaultVal;
    }

    public static boolean has(Tag root, String path) {
        return getTagByPath(root, path) != null;
    }

    // endregion path

}
