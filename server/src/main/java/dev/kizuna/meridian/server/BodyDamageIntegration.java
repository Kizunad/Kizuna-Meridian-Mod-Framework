package dev.kizuna.meridian.server;

import dev.kizuna.meridian.protocol.DamageIntegrationProtobuf;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationCommit;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationContext;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationPlan;

/**
 * 可信宿主的伤害两阶段集成；输入输出均为 health_host.proto，不向客户端开放。
 * 字节入口每次完整校验；进程内的伤害接线走两个对象入口，没有覆写的实现由默认方法转到字节入口，不用改。
 */
public interface BodyDamageIntegration {
    byte[] prepare(byte[] context);
    void committed(byte[] commit);

    /**
     * 准备阶段的对象入口，语义同 {@link #prepare(byte[])}。
     * 调用方先过 {@link DamageIntegrationProtobuf#checkContext}，对返回的方案过 {@link DamageIntegrationProtobuf#checkPlan}；
     * 身体是宿主账本转出的不可变消息，整份结构校验留给宿主提交时做一遍，这里不重做。
     */
    default DamageIntegrationPlan prepare(DamageIntegrationContext context) {
        return DamageIntegrationProtobuf.decodePlan(prepare(DamageIntegrationProtobuf.encodeContext(context)));
    }

    /**
     * 提交通知的对象入口，语义同 {@link #committed(byte[])}；调用方先过 {@link DamageIntegrationProtobuf#checkCommit}。
     * 提交前后两份身体都是引用，不复制；消息不可变，接收方可以留着，要改只能另建一份。
     */
    default void committed(DamageIntegrationCommit commit) {
        committed(DamageIntegrationProtobuf.encodeCommit(commit));
    }
}
