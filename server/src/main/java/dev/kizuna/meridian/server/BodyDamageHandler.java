package dev.kizuna.meridian.server;

import dev.kizuna.meridian.protocol.HealthProtobuf;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageContext;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;

/**
 * 可信 Addon 的伤害接口：接收 health.proto 的 DamageContext，返回 DamageResolution；有字节和对象两个入口，核心走对象入口。
 * 宿主按身体模板选择实现；回调只计算方案，不写账本、不发副作用。普通网络不暴露此接口。
 */
@FunctionalInterface
public interface BodyDamageHandler {
    byte[] resolve(byte[] context);

    /**
     * 进程内对象入口：核心直接交上下文对象，不编字节、实现也不必再解码校验。
     * 传进来的上下文已由核心校验过（身体是核心刚从账本转出的不可变消息），实现只读不改；
     * 返回值仍是不可信候选，由核心按 {@link HealthProtobuf#validateResolution} 完整校验。
     * 默认实现照旧编字节调 {@link #resolve(byte[])}，只实现字节入口的旧附属不用改。
     */
    default DamageResolution resolve(DamageContext context) {
        return HealthProtobuf.decodeResolution(resolve(HealthProtobuf.encodeContext(context)));
    }
}
