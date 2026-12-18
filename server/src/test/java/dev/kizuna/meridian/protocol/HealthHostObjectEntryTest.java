package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestFailure;
import dev.kizuna.meridian.server.BodyHealthHost;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 只实现字节入口的旧宿主：对象入口默认编字节转过去，绑定、未绑定、拒绝三种回包和直接走字节逐字段相同。 */
public class HealthHostObjectEntryTest {
    private static final HealthHostResponse BOUND_BODY = HealthHostResponse.newBuilder().setProtocolVersion(1)
            .setBody(BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI))).build();

    private static final BodyHealthHost LEGACY = payload -> {
        var request = HealthHostProtobuf.decodeRequest(payload);
        var response = HealthHostResponse.newBuilder().setProtocolVersion(1).setRequestId(request.getRequestId());
        return HealthHostProtobuf.encodeResponse(switch (request.getSubjectId()) {
            case "bound" -> BOUND_BODY.toBuilder().setRequestId(request.getRequestId()).build();
            case "paused" -> response.setFailure(RequestFailure.newBuilder().setCode(FailureCode.BODY_PAUSED)).build();
            default -> response.setUnbound(true).build();
        });
    };

    @Test
    public void defaultObjectEntryMatchesTheByteEntry() {
        for (String subject : List.of("bound", "paused", "nobody")) {
            HealthHostRequest request = HealthHostRequest.newBuilder().setProtocolVersion(1)
                    .setRequestId("req-" + subject).setSubjectId(subject).setInspect(true).build();
            HealthHostResponse bytes = HealthHostProtobuf.decodeResponse(
                    LEGACY.exchange(HealthHostProtobuf.encodeRequest(request)));
            assertEquals(subject, bytes, LEGACY.handle(request));
        }
    }

    @Test
    public void objectRequestsGetTheSameChecksAsBytes() {
        // 宿主覆写对象入口时用 checkRequest：不合规的请求对象和字节入口一样被拒。
        var bad = HealthHostRequest.newBuilder().setProtocolVersion(2).setRequestId("r").setSubjectId("s")
                .setInspect(true).build();
        assertThrows(IllegalArgumentException.class, () -> HealthHostProtobuf.checkRequest(bad));
        assertThrows(IllegalArgumentException.class, () -> LEGACY.handle(bad));
    }
}
