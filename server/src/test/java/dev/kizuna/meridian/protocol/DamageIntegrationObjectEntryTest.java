package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationCommit;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationContext;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationPlan;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DeathProtection;
import dev.kizuna.meridian.protocol.pb.HealthMessages.Healing;
import dev.kizuna.meridian.server.BodyDamageIntegration;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 伤害集成的对象入口：旧实现不改照样能用；省掉的只是身体重校，剂量、保命和身体身份两个入口都拦。 */
public class DamageIntegrationObjectEntryTest {
    private static final double DOSE = 4;
    private static final HealthTarget HIT = HealthTarget.newBuilder().setPartId("body").build();
    private static final BodySnapshot BODY = BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI));

    @Test
    public void legacyIntegrationsWorkThroughTheObjectEntry() {
        // 只写了字节方法的实现：对象入口转过去，方案和收到的通知与直接走字节相同。
        var received = new ArrayList<DamageIntegrationCommit>();
        var legacy = new BodyDamageIntegration() {
            public byte[] prepare(byte[] payload) {
                var context = DamageIntegrationProtobuf.decodeContext(payload);
                return DamageIntegrationProtobuf.encodePlan(plan(context.getDamage().getDamageHp() / 2).build());
            }

            public void committed(byte[] payload) {
                received.add(DamageIntegrationProtobuf.decodeCommit(payload));
            }
        };
        var context = context(false).build();
        var bytes = DamageIntegrationProtobuf.decodePlan(
                legacy.prepare(DamageIntegrationProtobuf.encodeContext(context)));
        assertEquals(bytes, legacy.prepare(context));
        var commit = commit(context, bytes).build();
        legacy.committed(DamageIntegrationProtobuf.encodeCommit(commit));
        legacy.committed(commit);
        assertEquals(List.of(commit, commit), received);
    }

    @Test
    public void raisedDoseIsRejected() {
        rejected(commit(context(false).build(), plan(DOSE + 1).build()));
    }

    @Test
    public void forbiddenDeathProtectionIsRejected() {
        var protectedPlan = plan(DOSE).setDeathProtection(protection()).build();
        accepted(commit(context(false).build(), protectedPlan));
        rejected(commit(context(true).build(), protectedPlan));
    }

    @Test
    public void anotherBodyIsRejected() {
        rejected(commit(context(false).build(), plan(DOSE).build())
                .setBody(BODY.toBuilder().setId("someone_else")));
    }

    @Test
    public void unclaimedPlansAndUnexplainedSurvivalAreRejected() {
        rejected(commit(context(false).build(), plan(DOSE).setHandled(false).build()));
        rejected(commit(context(false).build(), plan(DOSE).build()).setDeathPrevented(true));
    }

    @Test
    public void badContextsAreRejectedByBothEntries() {
        for (var bad : List.of(context(false).setSubjectId(" "),
                context(false).setDamage(damage().clearHit()),
                context(false).setDamage(damage().setDamageHp(Double.NaN)),
                context(false).setDamage(damage().setDamageHp(0)),
                context(false).clearBody())) {
            assertThrows(IllegalArgumentException.class, () -> DamageIntegrationProtobuf.encodeContext(bad.build()));
            assertThrows(IllegalArgumentException.class, () -> DamageIntegrationProtobuf.checkContext(bad.build()));
        }
        DamageIntegrationProtobuf.checkContext(context(false).build());
    }

    private static void accepted(DamageIntegrationCommit.Builder commit) {
        DamageIntegrationProtobuf.encodeCommit(commit.build());
        DamageIntegrationProtobuf.checkCommit(commit.build());
    }

    private static void rejected(DamageIntegrationCommit.Builder commit) {
        // 两个入口拦的是同一批。
        assertThrows(IllegalArgumentException.class, () -> DamageIntegrationProtobuf.encodeCommit(commit.build()));
        assertThrows(IllegalArgumentException.class, () -> DamageIntegrationProtobuf.checkCommit(commit.build()));
    }

    private static DamageIntegrationCommit.Builder commit(DamageIntegrationContext context, DamageIntegrationPlan plan) {
        return DamageIntegrationCommit.newBuilder().setContext(context).setPlan(plan).setBody(BODY);
    }

    private static DamageIntegrationContext.Builder context(boolean bypassesDeathProtection) {
        return DamageIntegrationContext.newBuilder().setSubjectId("subject").setBody(BODY).setDamage(damage())
                .setBypassesDeathProtection(bypassesDeathProtection);
    }

    private static DamageBody.Builder damage() {
        return DamageBody.newBuilder().setSourceId("test:damage").setDamageType("minecraft:fall")
                .setKind(DamageKind.BLUNT).setDamageHp(DOSE).setHit(HIT);
    }

    private static DamageIntegrationPlan.Builder plan(double remaining) {
        return DamageIntegrationPlan.newBuilder().setHandled(true).setRemainingDamageHp(remaining);
    }

    private static DeathProtection protection() {
        return DeathProtection.newBuilder().setSourceId("test:totem")
                .addMinimumHp(Healing.newBuilder().setTarget(HIT).setHp(1)).build();
    }
}
