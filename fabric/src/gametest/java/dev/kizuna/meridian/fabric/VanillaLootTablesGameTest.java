package dev.kizuna.meridian.fabric;

import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.loot.v3.LootTableSource;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;

/** 原版实验包改过的战利品表仍算原版，被别的包替换过的不算。 */
public final class VanillaLootTablesGameTest {
    /** GameTest 世界开着 trade_rebalance，它覆盖这张表；轻功、残卷都往里加卷。 */
    private static final Identifier MINESHAFT = chest("abandoned_mineshaft");
    /** 测试附属用 REPLACE 换掉了这张表。 */
    private static final Identifier REPLACED = LootProbeAddon.REPLACED_TABLE;

    /** 实验包覆盖的表判成原版，且确实走的是补判那条路（Fabric 报 DATA_PACK）。 */
    @GameTest
    public void featurePackTablesCountAsVanilla(GameTestHelper context) {
        context.assertTrue(Boolean.TRUE.equals(LootProbeAddon.VERDICTS.get(MINESHAFT)),
                MINESHAFT + " 没判成原版，来源 " + LootProbeAddon.SOURCES.get(MINESHAFT));
        // 至少一张原版表报成 DATA_PACK 又判成原版，说明 mixin 记的包来源起了作用，不是碰巧全是内建。
        boolean patched = LootProbeAddon.SOURCES.entrySet().stream()
                .anyMatch(entry -> entry.getValue() == LootTableSource.DATA_PACK
                        && Boolean.TRUE.equals(LootProbeAddon.VERDICTS.get(entry.getKey())));
        context.assertTrue(patched, "没有一张报 DATA_PACK 的表被补判成原版，实验包可能没开或 mixin 没生效");
        context.succeed();
    }

    /** 内建的表都算原版，被替换的不算。 */
    @GameTest
    public void builtinTablesAreVanillaAndReplacedOnesAreNot(GameTestHelper context) {
        for (Map.Entry<Identifier, LootTableSource> entry : LootProbeAddon.SOURCES.entrySet()) {
            if (entry.getValue().isBuiltin()) {
                context.assertTrue(Boolean.TRUE.equals(LootProbeAddon.VERDICTS.get(entry.getKey())),
                        entry.getKey() + " 是内建的却没判成原版");
            }
        }
        context.assertTrue(Boolean.FALSE.equals(LootProbeAddon.VERDICTS.get(REPLACED)),
                REPLACED + " 被替换过却判成原版，来源 " + LootProbeAddon.SOURCES.get(REPLACED));
        context.succeed();
    }

    /** 原版箱子表的 ID。 */
    private static Identifier chest(String path) {
        // 原版箱子表都在 minecraft:chests/ 下。
        return Identifier.fromNamespaceAndPath("minecraft", "chests/" + path);
    }
}
