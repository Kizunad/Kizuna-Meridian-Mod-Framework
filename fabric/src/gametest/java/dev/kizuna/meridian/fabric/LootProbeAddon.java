package dev.kizuna.meridian.fabric;

import dev.kizuna.meridian.fabric.loot.VanillaLootTables;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
import net.fabricmc.fabric.api.loot.v3.LootTableSource;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.loot.LootTable;

/** 测试附属：在 MODIFY 回调里记下每张战利品表的来源和 VanillaLootTables 的判定，供 GameTest 核对。 */
public final class LootProbeAddon implements ModInitializer {
    /** 每张表 Fabric 报的来源。加载线程写、服务器线程读。 */
    static final Map<Identifier, LootTableSource> SOURCES = new ConcurrentHashMap<>();
    /** 每张表在回调当时得到的判定。 */
    static final Map<Identifier, Boolean> VERDICTS = new ConcurrentHashMap<>();

    /** 用 REPLACE 换掉一张原版表当反例；Fabric 对它报 REPLACED。 */
    static final Identifier REPLACED_TABLE = Identifier.fromNamespaceAndPath("minecraft", "chests/igloo_chest");

    /** 换掉反例那张表，其余只记不改。 */
    @Override
    public void onInitialize() {
        // 模组 resources/data 里放的同名表 Fabric 报 MOD，算内建；只有 REPLACE 换掉的才报 REPLACED。
        LootTableEvents.REPLACE.register((key, original, source, registries) ->
                REPLACED_TABLE.equals(key.identifier()) ? LootTable.EMPTY : null);
        // 判定必须在回调里当场取：包来源按加载线程存，过了这次加载就读不到。
        LootTableEvents.MODIFY.register((key, table, source, registries) -> {
            SOURCES.put(key.identifier(), source);
            VERDICTS.put(key.identifier(), VanillaLootTables.isVanilla(key.identifier(), source));
        });
    }
}
