package dev.kizuna.meridian.protocol;

import com.google.protobuf.Any;
import com.google.protobuf.DoubleValue;
import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.BodyTimeAdvancement;
import dev.kizuna.meridian.core.OrganCapabilities;
import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.core.TimeCursor;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.core.TissueTraits;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import org.junit.Test;

import static org.junit.Assert.*;

/** 附属特质：组织力量倍率与器官摄入、吞吐、疲劳恢复倍率读身体进度，没有进度时与旧行为一致。 */
public final class BodyTraitsTest {
    private static final Anatomy.TissueId TISSUE = new Anatomy.TissueId("tendril");
    private static final Anatomy.OrganId ORGAN = new Anatomy.OrganId("filter");
    private static final double FACTOR = 2;
    private static final double TOLERANCE = 1e-9;
    private static final double HALF_LIFE_SECONDS = 20;
    private static final double FATIGUE = 80;

    @Test
    public void tissueStrengthFollowsTraitWithoutTouchingOtherAxes() {
        // 力量翻倍，爆发和耐力不变；没有进度时三项都等于原值。
        BodySnapshot plain = body();
        BodySnapshot trained = withFactor(plain, FACTOR);
        var before = TissueCapabilities.available(plain, TISSUE);
        var after = TissueCapabilities.available(trained, TISSUE);
        assertEquals(before.strengthNewtons() * FACTOR, after.strengthNewtons(), TOLERANCE);
        assertEquals(before.burstWatts(), after.burstWatts(), TOLERANCE);
        assertEquals(before.enduranceJoules(), after.enduranceJoules(), TOLERANCE);
    }

    @Test
    public void legacyTwoArgumentFactorsKeepStrength() {
        // 旧附属只给耐力和爆发，力量倍率默认为一。
        var factors = new TissueTraits.Factors(1.2, 1.5);
        assertEquals(1, factors.strength(), 0);
        assertThrows(RuntimeException.class, () -> new TissueTraits.Factors(1, 1, 0));
    }

    @Test
    public void organIntakeAndThroughputFollowTrait() {
        // 摄入与吞吐都乘特质倍率；去掉进度回到原值。
        BodySnapshot plain = body();
        BodySnapshot trained = withFactor(plain, FACTOR);
        assertEquals(OrganCapabilities.intakePerSecond(plain, ORGAN) * FACTOR,
                OrganCapabilities.intakePerSecond(trained, ORGAN), TOLERANCE);
        assertEquals(OrganCapabilities.throughputPerSecond(plain, ORGAN) * FACTOR,
                OrganCapabilities.throughputPerSecond(trained, ORGAN), TOLERANCE);
        assertEquals(FACTOR, OrganCapabilities.intakeMultiplier(trained, ORGAN), TOLERANCE);
    }

    @Test
    public void organRecoveryTraitShortensHalfLife() {
        // 恢复倍率 2：一个基础半衰期内疲劳降到四分之一；没有特质时降到一半。
        long millis = Math.round(HALF_LIFE_SECONDS * 1000);
        BodySnapshot plain = tired();
        BodySnapshot trained = withFactor(plain, FACTOR);
        double plainLeft = BodyTimeAdvancement.apply(plain, plan(plain, millis)).body()
                .organStates().getFirst().fatigueJoules();
        double trainedLeft = BodyTimeAdvancement.apply(trained, plan(trained, millis)).body()
                .organStates().getFirst().fatigueJoules();
        assertEquals(FATIGUE / 2, plainLeft, 1e-6);
        assertEquals(FATIGUE / 4, trainedLeft, 1e-6);
    }

    @Test
    public void organEnduranceTraitStretchesWorkWithoutRaisingTheFatigueCap() {
        // 耐力倍率 2：剩余可做的总功翻倍，功率上限不变；定义里的耐力上限不动，所以快照不变式照旧成立。
        BodySnapshot plain = tired();
        BodySnapshot trained = withFactor(plain, FACTOR);
        var plainBudget = OrganCapabilities.workBudget(plain, ORGAN);
        var trainedBudget = OrganCapabilities.workBudget(trained, ORGAN);
        assertEquals(plainBudget.workJoules() * FACTOR, trainedBudget.workJoules(), TOLERANCE);
        assertEquals(plainBudget.powerWatts(), trainedBudget.powerWatts(), TOLERANCE);
        assertEquals(FACTOR, OrganCapabilities.enduranceFactor(trained, ORGAN), TOLERANCE);
        assertEquals(1, OrganCapabilities.enduranceFactor(plain, ORGAN), TOLERANCE);
        assertEquals(1, new dev.kizuna.meridian.core.OrganTraits.Factors(2, 3, 4).endurance(), 0);
    }

    private static BodySnapshot body() {
        // 样例构型加摄入能力，清掉在途货物，时钟归零。
        var original = BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI));
        var intake = BodyMessages.OrganIntakeCapability.newBuilder().setMaxQiPerSecond(1).build();
        var organ = original.getStructure().getOrgans(0).toBuilder().setIntake(intake).build();
        var structure = original.getStructure().toBuilder().setOrgans(0, organ).build();
        var time = original.getSettledAt().toBuilder().setElapsedMillis(0).build();
        return BodyProtobuf.fromMessage(original.toBuilder()
                .setStructure(structure)
                .setSettledAt(time)
                .setRevision(0)
                .clearTransits()
                .build());
    }

    private static BodySnapshot tired() {
        // 器官有独立耐力且已疲劳，部位和器官都完好，推进时会自然恢复。
        var original = BodyProtobuf.toMessage(body());
        var endurance = BodyMessages.OrganEndurance.newBuilder()
                .setEnduranceJoules(100).setMaximumWatts(10).setRecoveryHalfLifeSeconds(HALF_LIFE_SECONDS);
        var organ = original.getStructure().getOrgans(0).toBuilder().setEndurance(endurance).build();
        var state = original.getOrganStates(0).toBuilder().setFatigueJoules(FATIGUE).setHp(organ.getMaxHp()).build();
        var part = original.getPartStates(0).toBuilder().setHp(original.getStructure().getParts(0).getMaxHp()).build();
        return BodyProtobuf.fromMessage(original.toBuilder()
                .setStructure(original.getStructure().toBuilder().setOrgans(0, organ))
                .setOrganStates(0, state)
                .setPartStates(0, part)
                .build());
    }

    private static BodySnapshot withFactor(BodySnapshot body, double factor) {
        // 测试特质的进度只是一个倍率。
        var message = BodyProtobuf.toMessage(body).toBuilder()
                .putAddonProgress(SampleTraits.KEY, Any.pack(DoubleValue.of(factor)))
                .build();
        return BodyProtobuf.fromMessage(message);
    }

    private static BodyTimeAdvancement.Plan plan(BodySnapshot body, long millis) {
        // 同域同世代，只推进模拟时间。
        var target = new TimeCursor(body.settledAt().domain(), body.settledAt().epoch(), millis);
        return new BodyTimeAdvancement.Plan(target, 1, BodyTimeAdvancement.Mode.ACTIVE);
    }
}
