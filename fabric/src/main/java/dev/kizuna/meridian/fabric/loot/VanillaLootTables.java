package dev.kizuna.meridian.fabric.loot;

import java.util.HashSet;
import java.util.Set;
import net.fabricmc.fabric.api.loot.v3.LootTableSource;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.repository.PackSource;

/**
 * 各附属往原版战利品表里加东西前，用这里判断一张表算不算原版：原版自带的和原版实验包改过的算，数据包替换过的不算。
 * Fabric API 0.161.0+26.2（fabric-loot-api-v3 3.0.17）的 LootTableSource 不区分实验包与数据包，
 * 实验包（如 trade_rebalance）覆盖的表报 DATA_PACK；这里用 LootTablePackMixin 扫描目录时记下的包来源补判。
 * 上游能区分后改成只看 isBuiltin()，并删掉那个 mixin。
 */
public final class VanillaLootTables {
    /** 本次加载里胜出资源来自原版实验包的战利品表。扫描目录和 MODIFY 回调在同一加载线程上先后执行，按线程各存一份。 */
    private static final ThreadLocal<Set<Identifier>> FEATURE_PACK_TABLES = ThreadLocal.withInitial(HashSet::new);

    private VanillaLootTables() {
        // 只有静态方法。
    }

    /** 在 LootTableEvents.MODIFY 回调里调用：这张表是原版的（含原版实验包改过的），数据包替换过的返回 false。 */
    public static boolean isVanilla(Identifier tableId, LootTableSource source) {
        // 内建的直接算；报 DATA_PACK 的再看扫描时胜出资源是不是来自原版实验包。
        if (source.isBuiltin()) {
            return true;
        }
        return source == LootTableSource.DATA_PACK && FEATURE_PACK_TABLES.get().contains(tableId);
    }

    /** 记下一张战利品表胜出资源的包来源，只由 LootTablePackMixin 在扫描目录时调用。 */
    public static void recordPack(Identifier tableId, PackSource pack) {
        // 每次扫描都按本次胜出的资源重写，上一个世界启用过的实验包不会带到下一次加载。
        if (pack == PackSource.FEATURE) {
            FEATURE_PACK_TABLES.get().add(tableId);
        } else {
            FEATURE_PACK_TABLES.get().remove(tableId);
        }
    }
}
