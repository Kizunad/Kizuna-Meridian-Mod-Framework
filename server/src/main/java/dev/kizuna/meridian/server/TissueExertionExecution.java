package dev.kizuna.meridian.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.protocol.CapabilityProtobuf;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissues;

/** 多组织做功的执行规则；命令执行与事务暂存复算共用，训练标记决定是否同时记待巩固负荷。 */
final class TissueExertionExecution {
    private TissueExertionExecution() {
        // 只做规则，不持有身体。
    }

    static BodySnapshot apply(BodySnapshot body, ExertTissues exertion) {
        var loads = exertion.getLoadsList().stream()
                .map(CapabilityProtobuf::fromExertion)
                .toList();
        if (exertion.getTraining()) {
            return TissueCapabilities.exertAllTraining(body, loads);
        }
        return TissueCapabilities.exertAll(body, loads);
    }
}
