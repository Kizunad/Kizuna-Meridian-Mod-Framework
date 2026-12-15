package dev.kizuna.meridian.core;

import dev.kizuna.meridian.error.MeridianErrors;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;

import java.util.Comparator;
import java.util.List;

/** 从实际器官定义和权威曲线派生摄入与吞吐，不修改基础构型。 */
public final class OrganCapabilities {
    private static final List<OrganTraits> TRAITS = java.util.ServiceLoader.load(OrganTraits.class).stream()
            .map(java.util.ServiceLoader.Provider::get)
            .sorted(Comparator.comparing(OrganTraits::progressKey))
            .toList();

    private OrganCapabilities() {
        // 宿主和核心结算共用纯计算，不缓存另一份有效能力状态。
    }

    public static double intakeMultiplier(BodySnapshot body, Anatomy.OrganId organId) {
        // 宿主采样体积与核心摄入上限采用同一时刻的倍率。
        // 找不到器官时沿用旧行为只读曲线，不在查询入口新增拒绝。
        double traits = body.structure().organs().stream().filter(organ -> organ.id().equals(organId)).findFirst()
                .map(organ -> traits(body, organ).intake()).orElse(1.0);
        return finite(multiplier(body, organId, CapabilityModifier.Attribute.INTAKE) * traits);
    }

    /** 一组器官里当前摄入倍率最高的一个，供吐纳窗口显示；组为空时是单位倍率。 */
    public static double strongestIntakeMultiplier(BodySnapshot body, List<Anatomy.OrganId> organIds) {
        double strongest = organIds.isEmpty() ? 1 : 0;
        for (Anatomy.OrganId organId : organIds) {
            strongest = Math.max(strongest, intakeMultiplier(body, organId));
        }
        return strongest;
    }

    /** 器官此刻的做功预算：健康比例、功率上限与可做的总功；没有独立耐力或已失能时全为零。 */
    public record WorkBudget(double health, double powerWatts, double workJoules) {
        public boolean allows(double watts, double seconds) {
            // 活动提交与起手预检共用同一判定，功率和总功任一超出都不能做。
            return health > 0 && watts <= powerWatts && watts * seconds <= workJoules;
        }
    }

    public static WorkBudget workBudget(BodySnapshot body, Anatomy.OrganId organId) {
        // 健康取器官与所属部位较低者；剩余耐力按健康折算，功率上限随剩余耐力同比下降。
        Anatomy.OrganDefinition definition = definition(body, organId);
        var state = body.organStates().stream().filter(item -> item.id().equals(organId)).findFirst().orElseThrow();
        var part = body.structure().parts().stream()
                .filter(item -> item.id().equals(definition.partId())).findFirst().orElseThrow();
        var partState = body.partStates().stream().filter(item -> item.id().equals(part.id())).findFirst().orElseThrow();
        double health = Math.min(state.hp() / definition.maxHp(), partState.hp() / part.maxHp());
        var endurance = definition.endurance();
        if (endurance == null || health <= 0) {
            return new WorkBudget(0, 0, 0);
        }
        // 耐力倍率只放大剩余可做的总功，功率上限仍按剩余疲劳比例算。
        double remaining = (endurance.enduranceJoules() - state.fatigueJoules()) * health;
        double work = remaining * enduranceFactor(body, definition);
        return new WorkBudget(health, endurance.maximumWatts() * remaining / endurance.enduranceJoules(), work);
    }

    public static double intakePerSecond(BodySnapshot body, Anatomy.OrganId organId) {
        // 没有摄入能力的器官不能因修正获得新能力。
        Anatomy.OrganDefinition definition = definition(body, organId);
        if (definition.intake() == null) {
            return 0;
        }
        return finite(definition.intake().maxQiPerSecond() * intakeMultiplier(body, organId));
    }

    public static double throughputPerSecond(BodySnapshot body, Anatomy.OrganId organId) {
        // 公共查询与运输端口使用相同的派生吞吐。
        return throughput(body, definition(body, organId));
    }

    static double throughput(BodyView body, Anatomy.OrganDefinition definition) {
        // 运输候选按自己的游标求值，既有预约不因倍率到期被重新收费。
        double multiplier = multiplier(body, definition.id(), CapabilityModifier.Attribute.THROUGHPUT);
        return finite(definition.throughputPerSecond() * multiplier * traits(body, definition).throughput());
    }

    static double intakeLimit(BodySnapshot body, Anatomy.OrganDefinition definition, long endMillis) {
        // 长区间按曲线精确分段积分，不能用终点倍率放大整个过去区间。
        List<CapabilityModifier> modifiers = modifiers(body, definition.id());
        double seconds = CapabilityCurves.effectiveSeconds(modifiers, CapabilityModifier.Attribute.INTAKE,
                body.settledAt().elapsedMillis(), endMillis);
        return finite(definition.intake().maxQiPerSecond() * seconds * traits(body, definition).intake());
    }

    /** 器官疲劳恢复的有效半衰期：特质的恢复倍率越大，半衰期越短；0 仍表示不自然恢复。 */
    static double recoveryHalfLifeSeconds(BodyView body, Anatomy.OrganDefinition definition) {
        double base = definition.endurance() == null ? 0 : definition.endurance().recoveryHalfLifeSeconds();
        if (base == 0) {
            return 0;
        }
        return finite(base / traits(body, definition).recovery());
    }

    /** 器官已经占用的真元体积加上正在送往它的在途预约；缩容不能低于这个数。 */
    public static double committedVolume(BodySnapshot body, Anatomy.OrganId organId) {
        definition(body, organId);
        var accounts = new QiAccounts(body);
        double reserved = 0;
        for (QiTransit transit : body.transits()) {
            Anatomy.Connection route = accounts.connection(transit.connectionId());
            QiAccounts.Endpoint target = accounts.endpoint(route.to());
            if (target != null && target.id().equals(organId)) {
                reserved += transit.cargo().volume();
            }
        }
        return accounts.organ(organId).occupiedVolume() + reserved;
    }

    /** 这个器官的耐力倍率：每焦耳做功记 1/倍率 的疲劳；没有附属特质时为 1。 */
    public static double enduranceFactor(BodySnapshot body, Anatomy.OrganId organId) {
        return enduranceFactor(body, definition(body, organId));
    }

    static double enduranceFactor(BodyView body, Anatomy.OrganDefinition definition) {
        return finite(traits(body, definition).endurance());
    }

    /** 各附属特质对这个器官的倍率之积；没有附属进度时为单位倍率。 */
    static OrganTraits.Factors traits(BodyView body, Anatomy.OrganDefinition definition) {
        double intake = 1;
        double throughput = 1;
        double recovery = 1;
        double endurance = 1;
        for (var source : TRAITS) {
            var progress = body.addonProgress().get(source.progressKey());
            if (progress != null) {
                var factors = source.factors(progress, definition);
                intake *= factors.intake();
                throughput *= factors.throughput();
                recovery *= factors.recovery();
                endurance *= factors.endurance();
            }
        }
        return new OrganTraits.Factors(intake, throughput, recovery, endurance);
    }

    private static double multiplier(BodyView body, Anatomy.OrganId organId,
                                     CapabilityModifier.Attribute attribute) {
        // 按稳定身份排序后合并，保持存档顺序变化时的数值一致。
        return CapabilityCurves.current(modifiers(body, organId), attribute, body.settledAt().elapsedMillis());
    }

    private static List<CapabilityModifier> modifiers(BodyView body, Anatomy.OrganId organId) {
        // 组织修正不能影响同名器官，目标类型由协议与核心共同校验。
        return body.modifiers().stream()
                .filter(modifier -> organId.equals(modifier.target().organId()))
                .sorted(Comparator.comparing(modifier -> modifier.id().value()))
                .toList();
    }

    private static Anatomy.OrganDefinition definition(BodySnapshot body, Anatomy.OrganId organId) {
        // 不存在的器官明确拒绝，避免调用者把缺失模块误认为单位倍率。
        return body.structure().organs().stream()
                .filter(organ -> organ.id().equals(organId))
                .findFirst()
                .orElseThrow(() -> MeridianErrors.rejectIntake(FailureCode.MODULE_NOT_FOUND));
    }

    private static double finite(double value) {
        // 基础值与倍率分别合法仍可能乘法溢出，统一报告资源数值上限。
        if (!Double.isFinite(value)) {
            throw MeridianErrors.rejectIntake(FailureCode.NUMERIC_LIMIT);
        }
        return value;
    }
}
