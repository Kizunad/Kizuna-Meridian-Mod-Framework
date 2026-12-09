package dev.kizuna.meridian.config;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.tomlj.TomlTable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class TomlBackfillTest {
    private static final String DEFAULTS = "/config-backfill/defaults.toml";
    private static final Set<String> TOP = Set.of("interval", "reroll_count", "custom_note", "limits", "entities", "aim");

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void anOldConfigMissingNewKeysLoadsAndIsCompletedOnDisk() throws Exception {
        // 旧版文件缺新键：照常加载，文件补齐写回，玩家的值、自加的键和注释都原样。
        Path file = oldFile("old.toml");
        TomlTable loaded = TomlFile.load(file, TomlBackfillTest.class, DEFAULTS, TomlBackfillTest::strict);
        String written = Files.readString(file);
        TomlTable reread = strict(written);

        for (TomlTable table : List.of(loaded, reread)) {
            assertEquals(40L, (long) table.getLong("interval"));
            assertEquals("运营方自己加的键", table.getString("custom_note"));
            assertEquals(16L, (long) table.getLong("limits.max_stack"));
            assertEquals(3L, (long) table.getLong("reroll_count"));
            assertEquals(2.5, table.getDouble("limits.cooldown_seconds"), 0);
            assertEquals(24L, (long) table.getLong("limits.ranged.range"));
            assertEquals(0.5, table.getDouble("aim.spread"), 0);
            assertEquals(2, table.getArray("aim.targets").size());
            assertFalse(table.getBoolean("entities.default_enabled"));
        }
        assertTrue(written.startsWith("# 玩家改过的旧文件。"));
        assertTrue(written.contains("# 新版加的顶层键。\nreroll_count = 3"));
        assertTrue(written.contains(TomlBackfill.MARKER));
        assertTrue(written.indexOf("reroll_count") < written.indexOf("[limits]"));
        assertTrue(written.indexOf("cooldown_seconds") < written.indexOf("[entities]"));

        String again = Files.readString(file);
        TomlFile.load(file, TomlBackfillTest.class, DEFAULTS, TomlBackfillTest::strict);
        assertEquals("补齐过的文件再加载不再改动", again, Files.readString(file));
    }

    @Test
    public void listedIdsTheOperatorRemovedStayRemoved() throws Exception {
        // 名单表里删掉的资源 ID 不补回去，否则 default_enabled = false 的意思就变了。
        Path file = oldFile("old.toml");
        TomlTable loaded = TomlFile.load(file, TomlBackfillTest.class, DEFAULTS, TomlBackfillTest::strict);
        assertFalse(loaded.contains(List.of("entities", "minecraft:villager")));
        assertFalse(Files.readString(file).contains("minecraft:villager"));
    }

    @Test
    public void anIllegalValueStillRefusesAndLeavesTheFileAlone() throws Exception {
        // 补齐不越过调用方的校验：解析器拒绝时文件一个字节都不变。
        Path file = oldFile("old.toml");
        String original = Files.readString(file).replace("max_stack = 16", "max_stack = -1");
        Files.writeString(file, original);
        assertThrows(IllegalArgumentException.class,
                () -> TomlFile.load(file, TomlBackfillTest.class, DEFAULTS, TomlBackfillTest::strict));
        assertEquals(original, Files.readString(file));
        assertFalse(Files.exists(file.resolveSibling("old.toml.upgrade.tmp")));
    }

    @Test
    public void readOrExportFillsInMemoryOnly() throws Exception {
        // 老入口没有校验回调：返回补齐的文本让旧文件能启动，但不写盘。
        Path file = oldFile("old.toml");
        String original = Files.readString(file);
        String text = TomlFile.readOrExport(file, TomlBackfillTest.class, DEFAULTS);
        assertEquals(3L, (long) strict(text).getLong("reroll_count"));
        assertEquals(original, Files.readString(file));
    }

    @Test
    public void windowsLineEndingsAndSignatureSurvive() throws Exception {
        // Windows 上记事本存过的文件：换行和开头签名都保留，补的行用同样的换行。
        Path file = temporaryFolder.getRoot().toPath().resolve("crlf.toml");
        String original = "﻿" + resource("/config-backfill/old.toml").replace("\n", "\r\n");
        Files.writeString(file, original, StandardCharsets.UTF_8);
        TomlFile.load(file, TomlBackfillTest.class, DEFAULTS, TomlBackfillTest::strict);
        String written = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(written.startsWith("﻿# 玩家改过的旧文件。\r\n"));
        assertFalse(written.replace("\r\n", "").contains("\n"));
        assertEquals(3L, (long) strict(written).getLong("reroll_count"));
    }

    @Test
    public void aCompleteFileIsNotRewritten() throws Exception {
        // 不缺键就不写：文件内容和修改时间都不动。
        Path file = temporaryFolder.getRoot().toPath().resolve("complete.toml");
        String complete = resource(DEFAULTS);
        Files.writeString(file, complete);
        var before = Files.getLastModifiedTime(file);
        assertFalse(TomlBackfill.fill(complete, complete).changed());
        TomlFile.load(file, TomlBackfillTest.class, DEFAULTS, TomlBackfillTest::strict);
        assertEquals(complete, Files.readString(file));
        assertEquals(before, Files.getLastModifiedTime(file));
    }

    @Test
    public void unparsableTextIsReturnedUntouched() {
        // 坏文件不补，原样交给调用方报语法错。
        TomlBackfill.Result result = TomlBackfill.fill("[broken", resource(DEFAULTS));
        assertFalse(result.changed());
        assertEquals("[broken", result.text());
    }

    private Path oldFile(String name) throws Exception {
        Path file = temporaryFolder.getRoot().toPath().resolve(name);
        Files.writeString(file, resource("/config-backfill/old.toml"));
        return file;
    }

    private static String resource(String name) {
        return TomlFile.resource(TomlBackfillTest.class, name);
    }

    private static TomlTable strict(String text) {
        // 仿下游的严格解析：未知顶层键拒绝，max_stack 必须为正。
        TomlTable table = TomlFile.parse(text, "test.toml");
        TomlFile.checkKeys(table, TOP, "test.toml", "");
        TomlFile.positiveInteger(TomlFile.table(table, "limits", "test.toml", "limits"), "max_stack", "test.toml",
                "limits.max_stack");
        return table;
    }
}
