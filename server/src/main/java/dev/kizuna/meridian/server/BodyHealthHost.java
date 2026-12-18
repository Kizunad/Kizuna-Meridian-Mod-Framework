package dev.kizuna.meridian.server;

import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 可信附属的宿主入口；交换 health_host.proto 字节，绑定和权限由宿主验证。
 * 读身体另有两个不过字节的方法：「不认领」返回空，「拒绝」抛 {@link Rejected}。
 */
@FunctionalInterface
public interface BodyHealthHost {
    byte[] exchange(byte[] request);

    /**
     * 已提交的身体：不推进时间、不建身；不认领返回空。身体没变时返回同一个对象，调用方可按对象缓存派生值。
     * 阶位、已学功法、身体构型这类不随时间变的读这个。
     * 默认实现给没有覆写的旧宿主用，内部走 {@link #inspect}（会推进时间），只保证结果对、不保证省。
     */
    default Optional<BodyMessages.BodySnapshot> committed(String subjectId) {
        return inspect(subjectId);
    }

    /**
     * 推进到当前世界时钟之后的身体；首次查询可能建身。不认领返回空。
     * 此刻的真元、HP、疲劳读这个。默认实现内部走旧 {@link #exchange}。
     */
    default Optional<BodyMessages.BodySnapshot> inspect(String subjectId) {
        String requestId = UUID.randomUUID().toString();
        HealthHostRequest request = HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(requestId)
                .setSubjectId(Objects.requireNonNull(subjectId)).setInspect(true).build();
        HealthHostResponse response = HealthHostProtobuf.decodeResponse(
                exchange(HealthHostProtobuf.encodeRequest(request)));
        if (!response.getRequestId().equals(requestId)) {
            throw new Rejected(FailureCode.INTERNAL_ERROR);
        }
        if (response.hasFailure()) {
            throw new Rejected(response.getFailure().getCode());
        }
        if (response.hasUnbound()) {
            return Optional.empty();
        }
        if (!response.hasBody()) {
            throw new Rejected(FailureCode.INTERNAL_ERROR);
        }
        return Optional.of(response.getBody());
    }

    /**
     * 进程内写入口（效果、做功、查询都走这一个），收发对象、不过字节；语义同 {@link #exchange}：
     * 未绑定回 unbound，宿主拒绝回 failure，成功回宿主刚提交的身体。
     * 覆写的宿主对请求做 {@link HealthHostProtobuf#checkRequest} 校验；回来的身体是宿主账本转出的不可变消息，调用方不再整份校验。
     * 默认实现照旧编字节走 {@link #exchange}，回包整份校验，只实现字节入口的旧宿主、测试宿主不用改。
     */
    default HealthHostResponse handle(HealthHostRequest request) {
        return HealthHostProtobuf.decodeResponse(exchange(HealthHostProtobuf.encodeRequest(request)));
    }

    /** 宿主认领了这个身份但拒绝本次读取（不在主线程、身体暂停、读档失败等），带公开失败码。 */
    final class Rejected extends RuntimeException {
        private final FailureCode code;

        public Rejected(FailureCode code) {
            // 只带公开失败码，不把宿主内部异常文本交给调用方。
            super(Objects.requireNonNull(code).name());
            this.code = code;
        }

        public FailureCode code() {
            return code;
        }
    }
}
