package xin.vanilla.banira.common.player;

import net.minecraft.nbt.CompoundNBT;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import xin.vanilla.banira.common.util.NBTUtils;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.Assert.*;

public class PlayerDataManagerTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void truncatedTrailerCannotReplacePlayerOrBackup() throws IOException {
        UUID player = UUID.randomUUID();
        String suffix = player.toString();
        File dir = folder.newFolder(suffix);
        File file = new File(dir, player + ".nbt");
        File backup = new File(dir, file.getName() + ".bak");
        CompoundNBT original = new CompoundNBT();
        original.put("other", new CompoundNBT());
        assertTrue(NBTUtils.writeCompressed(original, backup));
        byte[] valid = Files.readAllBytes(backup.toPath());
        byte[] broken = Arrays.copyOf(valid, valid.length - 1);
        Files.write(file.toPath(), broken);

        PlayerDataManager manager = PlayerDataManager.getOrCreateInstance(() -> folder.getRoot().toPath(), "test", suffix);
        try {
            assertThrows(IOException.class, () -> NBTUtils.readCompressed(new ByteArrayInputStream(broken)));
            assertThrows(UncheckedIOException.class, () -> manager.getOrCreate(player));
            assertThrows(UncheckedIOException.class, () -> manager.put(player, new CompoundNBT()));
            manager.saveToDisk(player);
            assertArrayEquals(broken, Files.readAllBytes(file.toPath()));
            assertArrayEquals(valid, Files.readAllBytes(backup.toPath()));

            Files.write(file.toPath(), valid);
            manager.put(player, new CompoundNBT());
            assertTrue(manager.saveToDisk(player));
            assertTrue(NBTUtils.readCompressed(file).contains("other"));
        } finally {
            PlayerDataManager.removeInstance(suffix);
        }
    }
}
