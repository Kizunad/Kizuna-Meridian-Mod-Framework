package dev.kizuna.meridian.core;

import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.error.MeridianErrors;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathingFactors;

import java.util.HashMap;
import java.util.Map;

/** 附属自行解释的持久进度；框架只负责有界保存与原子替换。 */
public final class AddonProgress {
    public static final String EXPORT_PREFIX = "meridian:export/";
    /** 框架定义、附属可写的呼吸系数；载荷在写入时按系数范围校验。 */
    public static final String BREATHING_FACTORS = "meridian:breathing_factors";
    /** 附属进度至多这么多项，导出凭据另计。 */
    public static final int MAX_ENTRIES = 64;
    /** 导出凭据至多这么多项；满了由导出入口丢最早结清的一笔。 */
    public static final int MAX_EXPORTS = 64;
    private static final String FRAMEWORK_NAMESPACE = "meridian:";

    private AddonProgress() {
        // 无独立账本，所有进度随身体一起保存。
    }

    public static void validate(Map<String, Any> progress) {
        // 限制附属扩展的总量，避免任意载荷无限膨胀身体存档。
        // 导出凭据与附属进度分开计数，凭据再多也不挤掉附属写进度、首次接触摄入的名额。
        long exports = progress.keySet().stream().filter(id -> id.startsWith(EXPORT_PREFIX)).count();
        if (progress.size() - exports > MAX_ENTRIES || exports > MAX_EXPORTS) {
            throw MeridianErrors.invalid(MeridianErrors.INVALID_ADDON_PROGRESS);
        }
        progress.forEach((id, payload) -> validateEntry(id, payload));
    }

    public static void validateEntry(String id, Any payload) {
        // 命名空间隔离进度归属，具体 schema 由拥有该 ID 的可信附属校验。
        new DefinitionId(id);
        if (payload.getTypeUrl().isBlank() || payload.getTypeUrl().length() > 256
                || payload.getValue().isEmpty() || payload.getSerializedSize() > 65_536) {
            throw MeridianErrors.invalid(MeridianErrors.INVALID_ADDON_PROGRESS);
        }
    }

    public static BodySnapshot replace(BodySnapshot body, String id, Any progress) {
        // 只改指定附属的一项进度与 revision，保持资源、时间和生命状态完全一致。
        validateWrite(id, progress);
        if (body.revision() == Long.MAX_VALUE) {
            throw MeridianErrors.invalid(MeridianErrors.Protocol.COMMIT_REVISION);
        }
        var updated = new HashMap<>(body.addonProgress());
        updated.put(id, progress);
        return new BodySnapshot(body.schemaVersion(), body.id(), body.template(), body.structure(), body.realm(),
                body.partStates(), body.tissueStates(), body.organStates(), body.meridianStates(), body.transits(),
                body.vitality(), body.settledAt(), body.revision() + 1, body.actions(), body.openingTask(),
                updated, body.modifiers());
    }

    public static void validateWrite(String id, Any payload) {
        // 身体导出凭据只可由实际扣退库存的宿主入口建立或更新。
        validateEntry(id, payload);
        if (id.startsWith(EXPORT_PREFIX)) {
            throw MeridianErrors.invalid(MeridianErrors.Host.INVALID_EXPORT);
        }
        // 呼吸系数是公开写口，坏载荷写进去以后每次读取都会抛异常，所以写入时就按范围校验。
        if (id.equals(BREATHING_FACTORS)) {
            validateBreathing(payload);
            return;
        }
        // 框架命名空间下的其余键（如每秒捕获额度）只由框架内部写，外部入口一律拒绝。
        if (id.startsWith(FRAMEWORK_NAMESPACE)) {
            throw MeridianErrors.invalid(MeridianErrors.INVALID_ADDON_PROGRESS);
        }
    }

    private static void validateBreathing(Any payload) {
        // 两项倍率须为框架可表示的正倍率，与读取时的校验相同。
        BreathingFactors factors;
        try {
            factors = payload.unpack(BreathingFactors.class);
        } catch (InvalidProtocolBufferException malformed) {
            throw MeridianErrors.invalid(MeridianErrors.INVALID_BREATHING);
        }
        if (!breathingMultiplier(factors.getIntakeMultiplier())
                || !breathingMultiplier(factors.getRespiratoryWorkMultiplier())) {
            throw MeridianErrors.invalid(MeridianErrors.INVALID_BREATHING);
        }
    }

    static boolean breathingMultiplier(double value) {
        // NaN 和无穷都落在合法闭区间以外。
        return value >= CapabilityModifier.MIN_MULTIPLIER && value <= CapabilityModifier.MAX_PEAK;
    }
}
