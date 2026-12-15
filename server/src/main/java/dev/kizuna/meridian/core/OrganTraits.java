package dev.kizuna.meridian.core;

import com.google.protobuf.Any;

/** 从附属在身体里提交的特质计算器官的固有倍率；和临时曲线相乘，不改基础构型。 */
public interface OrganTraits {
    String progressKey();

    Factors factors(Any progress, Anatomy.OrganDefinition organ);

    /**
     * 摄入、端口吞吐、疲劳恢复速度与耐力的倍率；1 表示不变。
     * 耐力倍率不改定义里的耐力上限：同样的做功只按倍率折算成更少的疲劳，所以能连续做的总功按倍率变多。
     */
    record Factors(double intake, double throughput, double recovery, double endurance) {
        public static final Factors NORMAL = new Factors(1, 1, 1, 1);

        public Factors(double intake, double throughput, double recovery) {
            // 旧附属只给三项时耐力不变。
            this(intake, throughput, recovery, 1);
        }

        public Factors {
            // 特质只能调整有效能力，不能产生负吞吐或无穷大的恢复。
            for (double value : new double[] {intake, throughput, recovery, endurance}) {
                if (!Double.isFinite(value) || value <= 0) {
                    throw dev.kizuna.meridian.error.MeridianErrors.rejectTransport(
                            dev.kizuna.meridian.error.MeridianErrors.TransportRejectionReason.NUMERIC_LIMIT);
                }
            }
        }
    }
}
