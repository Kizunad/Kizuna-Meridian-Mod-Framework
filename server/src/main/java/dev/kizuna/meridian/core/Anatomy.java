package dev.kizuna.meridian.core;

import dev.kizuna.meridian.error.MeridianErrors;
import dev.kizuna.meridian.error.MeridianErrors.Data;

import java.util.List;

/** 不可变的模块结构值；可用于出生模板，也可描述改造后的实际构型。 */
public final class Anatomy {
    private Anatomy() {
        // 仅收纳结构类型，外部无需创建容器对象。
    }

    public record PartId(String value) {
        public PartId {
            // 局部标识不携带物种限制，唯一性由所属身体校验。
            DataChecks.localId(value);
        }
    }

    public record TissueId(String value) {
        public TissueId {
            // 每块组织有独立标识，组织类型另由内容 ID 表达。
            DataChecks.localId(value);
        }
    }

    public record OrganId(String value) {
        public OrganId {
            // 这里只检查格式，器官是否存在由构型检查。
            DataChecks.localId(value);
        }
    }

    public record MeridianId(String value) {
        public MeridianId {
            // 经脉数量与命名由构型决定，不要求人体左右命名。
            DataChecks.localId(value);
        }
    }

    public record PortId(String value) {
        public PortId {
            // 同一身体内的端口统一寻址，构型还会检查跨模块重名。
            DataChecks.localId(value);
        }
    }

    public record ConnectionId(String value) {
        public ConnectionId {
            // 在途记录通过连接标识定位运输线路。
            DataChecks.localId(value);
        }
    }

    public record PartDefinition(PartId id, String displayName, double maxHp) {
        public PartDefinition {
            // 定义必须提供可引用身份和正数 HP 上限，当前 HP 留给实例状态。
            MeridianErrors.required(id, Data.PART_ID_REQUIRED);
            DataChecks.text(displayName, "部位名称");
            DataChecks.positive(maxHp, "部位生命值");
        }
    }

    /** kind 使用内容标识区分肌肉、皮肤、骨骼等，不封闭第三方组织类型。 */
    public record TissueDefinition(TissueId id, String displayName, DefinitionId kind, PartId partId,
                                   double maxHp, double fatigueCapacity, List<Port> ports, TissueCapacity capacity,
                                   double recoveryHalfLifeSeconds, List<DefinitionId> tags,
                                   TissueTraining training) {
        public TissueDefinition(TissueId id, String displayName, DefinitionId kind, PartId partId,
                                double maxHp, double fatigueCapacity, List<Port> ports, TissueCapacity capacity,
                                double recoveryHalfLifeSeconds) {
            // 未使用标签选择的内容仍可声明完整组织能力。
            this(id, displayName, kind, partId, maxHp, fatigueCapacity, ports, capacity,
                    recoveryHalfLifeSeconds, List.of(), null);
        }

        public TissueDefinition(TissueId id, String displayName, DefinitionId kind, PartId partId,
                                double maxHp, double fatigueCapacity, List<Port> ports, TissueCapacity capacity,
                                double recoveryHalfLifeSeconds, TissueTraining training) {
            // 训练参数不改变既有标签入口，内容可以只声明成长而不提供额外标签。
            this(id, displayName, kind, partId, maxHp, fatigueCapacity, ports, capacity,
                    recoveryHalfLifeSeconds, List.of(), training);
        }

        public TissueDefinition(TissueId id, String displayName, DefinitionId kind, PartId partId,
                                double maxHp, double fatigueCapacity, List<Port> ports, TissueCapacity capacity,
                                double recoveryHalfLifeSeconds, List<DefinitionId> tags) {
            // 保留带标签的旧构造入口；训练能力由新参数显式声明。
            this(id, displayName, kind, partId, maxHp, fatigueCapacity, ports, capacity,
                    recoveryHalfLifeSeconds, tags, null);
        }

        public TissueDefinition(TissueId id, String displayName, DefinitionId kind, PartId partId,
                                double maxHp, double fatigueCapacity, List<Port> ports, TissueCapacity capacity) {
            // 内容没有声明恢复能力时保持禁用，避免给所有物种暗中配置相同恢复数值。
            this(id, displayName, kind, partId, maxHp, fatigueCapacity, ports, capacity, 0);
        }

        public TissueDefinition {
            // 先检查类型与归属，再检查组织自身的承载上限。
            MeridianErrors.required(id, Data.TISSUE_ID_REQUIRED);
            DataChecks.text(displayName, "组织名称");
            MeridianErrors.required(kind, Data.TISSUE_KIND_REQUIRED);
            MeridianErrors.required(partId, Data.TISSUE_PART_REQUIRED);
            DataChecks.positive(maxHp, "组织生命值");
            DataChecks.positive(fatigueCapacity, "组织疲劳容量");
            MeridianErrors.required(capacity, Data.CAPACITY_REQUIRED);
            DataChecks.nonNegative(recoveryHalfLifeSeconds, "组织疲劳恢复半衰期");
            // 防止调用者随后修改端口列表，绕过构型校验。
            ports = List.copyOf(ports);
            tags = List.copyOf(tags);
            DataChecks.validateTags(tags);
        }
    }

    /**
     * 组织训练参数。同一个已巩固成长值放大耐力，并按比例放大爆发功率；力量不变。
     * 做功记入待巩固负荷时，力竭阈值以上的部分和年少期各乘自己的倍率，两者相乘。
     */
    public record TissueTraining(double maximumGrowth, double consolidationHalfLifeSeconds,
                                 double workJoulesPerGrowth, double burstMaximumGrowth,
                                 double exhaustionFatigueRatio, double exhaustionLoadMultiplier,
                                 double youthAgeLimitSeconds, double youthLoadMultiplier) {
        public static final double NO_BURST_GROWTH = 0;
        public static final double NO_EXHAUSTION_RATIO = 1;
        public static final double NEUTRAL_LOAD_MULTIPLIER = 1;
        public static final double NO_YOUTH_SECONDS = 0;

        public TissueTraining(double maximumGrowth, double consolidationHalfLifeSeconds,
                              double workJoulesPerGrowth) {
            // 只声明耐力成长的旧内容：爆发不长，做功按实际焦耳记负荷。
            this(maximumGrowth, consolidationHalfLifeSeconds, workJoulesPerGrowth, NO_BURST_GROWTH,
                    NO_EXHAUSTION_RATIO, NEUTRAL_LOAD_MULTIPLIER, NO_YOUTH_SECONDS, NEUTRAL_LOAD_MULTIPLIER);
        }

        public TissueTraining {
            // 成长、巩固半衰期和做功换算都必须是正数，避免配置出永不生效的训练能力。
            DataChecks.positive(maximumGrowth, "组织耐力成长上限");
            DataChecks.positive(consolidationHalfLifeSeconds, "组织训练巩固半衰期");
            DataChecks.positive(workJoulesPerGrowth, "组织训练做功换算");
            DataChecks.nonNegative(burstMaximumGrowth, "组织爆发成长上限");
            DataChecks.atMost(exhaustionFatigueRatio, 1, "组织力竭阈值比例");
            DataChecks.positive(exhaustionLoadMultiplier, "组织力竭训练倍率");
            DataChecks.nonNegative(youthAgeLimitSeconds, "组织年少训练年龄上限");
            DataChecks.positive(youthLoadMultiplier, "组织年少训练倍率");
        }

        /** 已巩固耐力成长对应的爆发成长：两者同比例走向各自上限。 */
        public double burstGrowth(double growth) {
            return growth * burstMaximumGrowth / maximumGrowth;
        }

        /** 生物年龄对应的负荷倍率：低于年少上限取年少倍率，否则为 1。 */
        public double ageLoadMultiplier(double ageSeconds) {
            if (ageSeconds < youthAgeLimitSeconds) {
                return youthLoadMultiplier;
            }
            return NEUTRAL_LOAD_MULTIPLIER;
        }
    }

    /** 力量以 N、爆发功率以 W、耐力做功预算以 J 表达；不从经脉容量推导。 */
    public record TissueCapacity(double strengthNewtons, double burstWatts, double enduranceJoules) {
        public TissueCapacity {
            // 皮肤等被动组织允许零值，主动做功时再检查是否具有所需能力。
            DataChecks.nonNegative(strengthNewtons, "组织力量");
            DataChecks.nonNegative(burstWatts, "组织爆发功率");
            DataChecks.nonNegative(enduranceJoules, "组织耐力");
        }
    }

    /** 器官声明自身接口与可选摄入能力；转换产物由配方定义。 */
    public record OrganDefinition(OrganId id, String displayName, DefinitionId kind, PartId partId,
                                  double maxHp, List<Port> ports, double volumeCapacity, double throughputPerSecond,
                                  OrganIntakeCapability intake, OrganEndurance endurance, List<DefinitionId> tags) {
        public OrganDefinition(OrganId id, String displayName, DefinitionId kind, PartId partId,
                               double maxHp, List<Port> ports, double volumeCapacity, double throughputPerSecond,
                               OrganIntakeCapability intake, OrganEndurance endurance) {
            // 标签为空时仍保留已有器官构造入口及明确声明的耐力。
            this(id, displayName, kind, partId, maxHp, ports, volumeCapacity, throughputPerSecond,
                    intake, endurance, List.of());
        }

        public OrganDefinition(OrganId id, String displayName, DefinitionId kind, PartId partId,
                               double maxHp, List<Port> ports, double volumeCapacity, double throughputPerSecond,
                               OrganIntakeCapability intake) {
            // 没有声明独立耐力的器官保持原有加工能力。
            this(id, displayName, kind, partId, maxHp, ports, volumeCapacity, throughputPerSecond, intake, null);
        }
        public OrganDefinition(OrganId id, String displayName, DefinitionId kind, PartId partId,
                               double maxHp, List<Port> ports, double volumeCapacity, double throughputPerSecond) {
            // 未声明能力的器官只能使用已有缓存，不隐式获得从环境补元的能力。
            this(id, displayName, kind, partId, maxHp, ports, volumeCapacity, throughputPerSecond, null);
        }

        public OrganDefinition {
            // 这里只声明器官本体与接口，不把具体加工配方写死在结构里。
            MeridianErrors.required(id, Data.ORGAN_ID_REQUIRED);
            DataChecks.text(displayName, "器官名称");
            MeridianErrors.required(kind, Data.ORGAN_KIND_REQUIRED);
            MeridianErrors.required(partId, Data.ORGAN_PART_REQUIRED);
            DataChecks.positive(maxHp, "器官生命值");
            DataChecks.positive(volumeCapacity, "器官真元容量");
            DataChecks.positive(throughputPerSecond, "器官端口吞吐");
            ports = List.copyOf(ports);
            tags = List.copyOf(tags);
            DataChecks.validateTags(tags);
        }
    }

    public record OrganIntakeCapability(double maxQiPerSecond) {
        public OrganIntakeCapability {
            // 摄入与端口搬运是不同能力，附属包必须明确给出可运行的摄入速率。
            DataChecks.positive(maxQiPerSecond, "器官摄入速率");
        }
    }

    public record OrganEndurance(double enduranceJoules, double maximumWatts, double recoveryHalfLifeSeconds) {
        public OrganEndurance {
            // 器官耐力与真元缓存无关，功率和恢复由生物附属明确配置。
            DataChecks.positive(enduranceJoules, "器官耐力");
            DataChecks.positive(maximumWatts, "器官功率");
            DataChecks.nonNegative(recoveryHalfLifeSeconds, "器官恢复半衰期");
        }
    }

    public record Port(PortId id, PortDirection direction) {
        public Port {
            // 方向必须显式声明，连接检查才能判断允许的流向。
            MeridianErrors.required(id, Data.PORT_ID_REQUIRED);
            MeridianErrors.required(direction, Data.PORT_DIRECTION_REQUIRED);
        }
    }

    /** 内腔与外壁分别保存液态参照体积；拓宽只改变指定空间。 */
    public record MeridianDefinition(MeridianId id, String displayName, List<PartId> partIds,
                                     double lumenVolume, double wallVolume,
                                     double throughputPerSecond, double resilience,
                                     double fatigueCapacity, List<Port> ports, List<DefinitionId> tags) {
        public MeridianDefinition(MeridianId id, String displayName, List<PartId> partIds,
                                  double lumenVolume, double wallVolume, double throughputPerSecond,
                                  double resilience, double fatigueCapacity, List<Port> ports) {
            // 未标记的经脉继续依靠局部 ID 和实际连接参与通用规则。
            this(id, displayName, partIds, lumenVolume, wallVolume, throughputPerSecond,
                    resilience, fatigueCapacity, ports, List.of());
        }

        public MeridianDefinition {
            // 经脉覆盖部位不得重复或为空，部位实际存在性由构型校验。
            MeridianErrors.required(id, Data.MERIDIAN_ID_REQUIRED);
            DataChecks.text(displayName, "经脉名称");
            partIds = List.copyOf(partIds);
            DataChecks.index(partIds, part -> part, "经脉覆盖部位");
            if (partIds.isEmpty()) {
                throw MeridianErrors.invalid(Data.MERIDIAN_WITHOUT_PART);
            }
            // 只有体积是结构事实，能容纳的元数取决于库存实际密度。
            DataChecks.positive(lumenVolume, "经脉内腔体积");
            DataChecks.nonNegative(wallVolume, "经脉外壁体积");
            // 这里只接受有效结构参数，输送、超载和成长公式由运行层负责。
            DataChecks.positive(throughputPerSecond, "经脉吞吐量");
            DataChecks.positive(resilience, "经脉承受度");
            DataChecks.positive(fatigueCapacity, "经脉疲劳容量");
            ports = List.copyOf(ports);
            tags = List.copyOf(tags);
            DataChecks.validateTags(tags);
        }
    }

    /** 有向连接；双向通路显式声明两条连接，阻力为非负相对系数，距离以米计。 */
    public record Connection(ConnectionId id, PortId from, PortId to, double resistance, double distance,
                             PassiveQiFlow passiveQiFlow) {
        public Connection(ConnectionId id, PortId from, PortId to, double resistance, double distance) {
            // 仅主动运输的连接沿用简明构造方式，不自动获得被动出元权限。
            this(id, from, to, resistance, distance, null);
        }

        public Connection {
            // 同一端口自连没有运输意义，多端口形成的循环仍然允许。
            MeridianErrors.required(id, Data.CONNECTION_ID_REQUIRED);
            MeridianErrors.required(from, Data.CONNECTION_FROM_REQUIRED);
            MeridianErrors.required(to, Data.CONNECTION_TO_REQUIRED);
            if (from.equals(to)) {
                throw MeridianErrors.invalid(Data.SELF_CONNECTION);
            }
            DataChecks.nonNegative(resistance, "连接阻力");
            DataChecks.positive(distance, "连接距离");
        }
    }

    public record PassiveQiFlow(double throughputPerSecond, double maximumBatchQi, double minimumBatchQi) {
        public PassiveQiFlow {
            // 内容明确指定速率与批次边界，最小批次让有限储量的自然扩散可以静止。
            DataChecks.positive(throughputPerSecond, "自然扩散吞吐");
            DataChecks.positive(maximumBatchQi, "自然扩散最大批次");
            DataChecks.positive(minimumBatchQi, "自然扩散最小批次");
            if (minimumBatchQi > maximumBatchQi) {
                throw MeridianErrors.invalid(Data.PASSIVE_BATCH_RANGE);
            }
        }
    }

    public enum PortDirection {
        INPUT,
        OUTPUT,
        BIDIRECTIONAL
    }
}
