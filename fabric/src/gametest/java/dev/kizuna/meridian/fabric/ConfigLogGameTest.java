package dev.kizuna.meridian.fabric;

import dev.kizuna.meridian.config.TomlFile;
import dev.kizuna.meridian.environment.EnvironmentConfigLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;

/** 旧配置补键的提示要进 latest.log：运营方事后翻的是这个文件，不是控制台。 */
public final class ConfigLogGameTest {
    @GameTest
    public void backfilledKeysAreListedInLatestLog(GameTestHelper context) throws IOException {
        // 文件名每次不同，日志里认得出是这一次写的。
        Path directory = Files.createTempDirectory("meridian-config-log");
        Path old = directory.resolve("old-" + UUID.randomUUID() + ".toml");
        Files.writeString(old, "config_version = 2\n", StandardCharsets.UTF_8);

        TomlFile.load(old, EnvironmentConfigLoader.class, EnvironmentConfigLoader.DEFAULT_RESOURCE, text -> text);

        Path latest = FabricLoader.getInstance().getGameDir().resolve("logs/latest.log");
        String fileName = old.getFileName().toString();
        boolean listed = Files.readAllLines(latest, StandardCharsets.UTF_8).stream()
                .anyMatch(line -> line.contains(fileName) && line.contains("已按随包默认值补上并写回")
                        && line.contains("region"));
        context.assertTrue(listed, "补键提示没有写进 " + latest);
        context.succeed();
    }
}
