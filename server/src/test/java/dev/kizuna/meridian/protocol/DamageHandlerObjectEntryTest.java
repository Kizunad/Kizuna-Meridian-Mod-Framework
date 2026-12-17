package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageContext;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;
import dev.kizuna.meridian.server.BodyDamageHandler;
import dev.kizuna.meridian.server.DefaultBodyDamageHandler;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;

/** 伤害策略的字节入口和对象入口：同一上下文给出逐字段相同的 DamageResolution。 */
public class DamageHandlerObjectEntryTest {

    @Test
    public void defaultHandlerGivesTheSameResolutionThroughBothEntries() {
        var handler = new DefaultBodyDamageHandler();
        for (double hp : new double[]{0.5, 4, 1_000}) {
            DamageContext context = context(hp);
            assertEquals(bytes(handler, context), handler.resolve(context));
        }
    }

    @Test
    public void byteOnlyHandlerIsReachedThroughTheDefaultObjectEntry() {
        // 旧附属只实现字节入口：对象入口默认编字节转过去，结果和直接走字节一样。
        var calls = new AtomicInteger();
        BodyDamageHandler legacy = payload -> {
            calls.incrementAndGet();
            var context = HealthProtobuf.decodeContext(payload);
            return HealthProtobuf.encodeResolution(DamageResolution.newBuilder().setLethal(false /* lethal */)
                    .addLosses(HpLoss.newBuilder().setTarget(context.getDamage().getHit())
                            .setHp(context.getDamage().getDamageHp() / 2)).build());
        };
        DamageContext context = context(6);
        assertEquals(bytes(legacy, context), legacy.resolve(context));
        assertEquals(2, calls.get());
    }

    static DamageResolution bytes(BodyDamageHandler handler, DamageContext context) {
        return HealthProtobuf.decodeResolution(handler.resolve(HealthProtobuf.encodeContext(context)));
    }

    private static DamageContext context(double hp) {
        // 固定命中部位，默认策略不随机选点，两条入口才可逐字段比较。
        return DamageContext.newBuilder()
                .setBody(BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI)))
                .setDamage(DamageBody.newBuilder().setSourceId("sample:attack").setDamageType("sample:impact")
                        .setKind(DamageKind.BLUNT).setHit(HealthTarget.newBuilder().setPartId("body"))
                        .setDamageHp(hp))
                .build();
    }
}
