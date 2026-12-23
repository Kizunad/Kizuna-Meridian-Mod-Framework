package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.QiInventory;
import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.AdvanceTime;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissues;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.TimeAdvanceMode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.TimeAdvancePlan;
import dev.kizuna.meridian.server.BodyCommandHandler;
import dev.kizuna.meridian.server.InMemoryBodyStore;
import org.junit.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 训练负荷加权：力竭阈值以上的做功和年少期各乘倍率，成长同时放大耐力与爆发，旧定义行为不变。 */
public final class TissueTrainingLoadTest {
    private static final Anatomy.TissueId TISSUE = new Anatomy.TissueId("tendril");
    private static final double MAXIMUM_GROWTH = 0.5;
    private static final double BURST_MAXIMUM_GROWTH = 0.25;
    private static final double HALF_LIFE_SECONDS = 600;
    private static final double WORK_JOULES_PER_GROWTH = 1_000;
    private static final double EXHAUSTION_RATIO = 0.8;
    private static final double EXHAUSTION_MULTIPLIER = 4;
    private static final double YOUTH_LIMIT_SECONDS = 25;
    private static final double YOUTH_MULTIPLIER = 1.5;
    private static final double YOUNG_AGE_SECONDS = 18;
    private static final double ADULT_AGE_SECONDS = 30;
    private static final double FRESH_FATIGUE = 0;
    private static final double EXHAUSTED_FATIGUE = 18;
    private static final double LOAD_WATTS = 10;
    private static final double LIGHT_SECONDS = 1;
    private static final double CROSSING_SECONDS = 90;
    private static final double EPSILON = 1e-9;

    @Test
    public void exhaustedWorkCountsFourTimesAndYouthMultipliesOnTop() {
        // 满血、零疲劳时有效耐力 1000 J，疲劳容量 20：阈值 16 点相当于做满 800 J。
        // 疲劳 18 时功率和耐力都只剩一成，做功用 10 W 才不超载。
        double light = LOAD_WATTS * LIGHT_SECONDS;
        assertEquals(light, pendingAfter(youthTraining(), FRESH_FATIGUE, ADULT_AGE_SECONDS, LIGHT_SECONDS), EPSILON);
        assertEquals(light * YOUTH_MULTIPLIER,
                pendingAfter(youthTraining(), FRESH_FATIGUE, YOUNG_AGE_SECONDS, LIGHT_SECONDS), EPSILON);
        assertEquals(light * EXHAUSTION_MULTIPLIER,
                pendingAfter(youthTraining(), EXHAUSTED_FATIGUE, ADULT_AGE_SECONDS, LIGHT_SECONDS), EPSILON);
        assertEquals(light * EXHAUSTION_MULTIPLIER * YOUTH_MULTIPLIER,
                pendingAfter(youthTraining(), EXHAUSTED_FATIGUE, YOUNG_AGE_SECONDS, LIGHT_SECONDS), EPSILON);
        // 一次 900 J 跨过阈值：前 800 J 照常，后 100 J 按力竭记。
        double crossing = 800 + 100 * EXHAUSTION_MULTIPLIER;
        assertEquals(crossing,
                pendingAfter(youthTraining(), FRESH_FATIGUE, ADULT_AGE_SECONDS, CROSSING_SECONDS), EPSILON);
        assertEquals(crossing * YOUTH_MULTIPLIER,
                pendingAfter(youthTraining(), FRESH_FATIGUE, YOUNG_AGE_SECONDS, CROSSING_SECONDS), EPSILON);
    }

    @Test
    public void legacyDefinitionKeepsActualJoulesAndEnduranceOnlyGrowth() {
        // 只声明三项旧参数的组织：力竭和年少都不加权，成长不放大爆发。
        var legacy = new Anatomy.TissueTraining(MAXIMUM_GROWTH, HALF_LIFE_SECONDS, WORK_JOULES_PER_GROWTH);
        double light = LOAD_WATTS * LIGHT_SECONDS;
        assertEquals(light, pendingAfter(legacy, EXHAUSTED_FATIGUE, YOUNG_AGE_SECONDS, LIGHT_SECONDS), EPSILON);
        var capacity = TissueCapabilities.available(body(legacy, FRESH_FATIGUE, ADULT_AGE_SECONDS, 0.2), TISSUE);
        assertEquals(100, capacity.strengthNewtons(), EPSILON);
        assertEquals(200, capacity.burstWatts(), EPSILON);
        assertEquals(1200, capacity.enduranceJoules(), EPSILON);
        BodyMessages.TissueTraining encoded = BodyProtobuf.toTraining(legacy);
        assertEquals(BodyMessages.TissueTraining.newBuilder()
                .setMaximumGrowth(MAXIMUM_GROWTH)
                .setConsolidationHalfLifeSeconds(HALF_LIFE_SECONDS)
                .setWorkJoulesPerGrowth(WORK_JOULES_PER_GROWTH)
                .build(), encoded);
    }

    @Test
    public void growthRaisesBurstInProportionAndLeavesStrength() {
        // 成长 0.2 是耐力上限 0.5 的四成：耐力 +20%，爆发 +10%（上限 25% 的四成），力量不变。
        BodySnapshot grown = body(youthTraining(), FRESH_FATIGUE, ADULT_AGE_SECONDS, 0.2);
        var capacity = TissueCapabilities.available(grown, TISSUE);
        assertEquals(100, capacity.strengthNewtons(), EPSILON);
        assertEquals(220, capacity.burstWatts(), EPSILON);
        assertEquals(1200, capacity.enduranceJoules(), EPSILON);
        BodySnapshot full = body(youthTraining(), FRESH_FATIGUE, ADULT_AGE_SECONDS, MAXIMUM_GROWTH);
        assertEquals(250, TissueCapabilities.available(full, TISSUE).burstWatts(), EPSILON);
        assertEquals(grown, BodyProtobuf.decodeSnapshot(BodyProtobuf.encodeSnapshot(grown)));
    }

    @Test
    public void trainingExertionOnlyEntersThroughTrustedEntryAndReplays() {
        // 普通命令入口拒绝训练做功；可信训练入口提交后重试与重载都复用原回执。
        BodySnapshot initial = body(youthTraining(), FRESH_FATIGUE, YOUNG_AGE_SECONDS, 0);
        var store = new InMemoryBodyStore(List.of(initial), List.of(), QiInventory.empty());
        var handler = handler(store);
        byte[] wire = request("train", initial, exertion(LIGHT_SECONDS).toBuilder().setTraining(true).build());
        assertFailure(handler.handle("owner", wire), FailureCode.ACCESS_DENIED);
        byte[] response = handler.handleExertion("owner", wire);
        assertTrue(MeridianProtocol.decodeResponse(response).hasCommandCommitted());
        BodySnapshot trained = store.find(initial.id()).orElseThrow();
        assertEquals(LOAD_WATTS * LIGHT_SECONDS * YOUTH_MULTIPLIER,
                trained.tissueStates().get(0).pendingTrainingLoad(), EPSILON);
        assertArrayEquals(response, handler.handleExertion("owner", wire));
        var restored = BodyProtobuf.decodeSnapshot(BodyProtobuf.encodeSnapshot(trained));
        var reloaded = new InMemoryBodyStore(List.of(restored), store.receipts(), QiInventory.empty());
        assertArrayEquals(response, handler(reloaded).handleExertion("owner", wire));

        // 不带训练标记的做功在宿主做功入口和普通入口都只加疲劳；宿主做功入口不接别的命令。
        byte[] plain = request("plain", trained, exertion(LIGHT_SECONDS));
        assertTrue(MeridianProtocol.decodeResponse(handler.handleExertion("owner", plain)).hasCommandCommitted());
        var advance = BodyCommand.newBuilder()
                .setBodyId(initial.id().value())
                .setExpectedRevision(store.find(initial.id()).orElseThrow().revision())
                .setAdvanceTime(AdvanceTime.getDefaultInstance())
                .build();
        var advanceRequest = RequestEnvelope.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId("advance")
                .setBodyCommand(advance)
                .build();
        assertFailure(handler.handleExertion("owner", MeridianProtocol.encodeRequest(advanceRequest)),
                FailureCode.ACCESS_DENIED);
        BodySnapshot after = store.find(initial.id()).orElseThrow();
        assertEquals(trained.tissueStates().get(0).pendingTrainingLoad(),
                after.tissueStates().get(0).pendingTrainingLoad(), 0);
    }

    @Test
    public void trainingExertionLeavesUntrainedTissuesFatigueOnly() {
        // 训练标记只给声明了训练参数的组织记负荷，没声明的组织照常加疲劳、不报错。
        BodySnapshot untrained = BodyProtobuf.fromMessage(BodyProtobuf.toMessage(
                body(youthTraining(), FRESH_FATIGUE, ADULT_AGE_SECONDS, 0)).toBuilder()
                .setStructure(BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI)).getStructure())
                .build());
        var load = new TissueCapabilities.Exertion(TISSUE, 0, LOAD_WATTS, LIGHT_SECONDS);
        BodySnapshot exerted = TissueCapabilities.exertAllTraining(untrained, List.of(load));
        assertEquals(0, exerted.tissueStates().get(0).pendingTrainingLoad(), 0);
        assertTrue(exerted.tissueStates().get(0).fatigue() > FRESH_FATIGUE);
    }

    static Anatomy.TissueTraining youthTraining() {
        return new Anatomy.TissueTraining(MAXIMUM_GROWTH, HALF_LIFE_SECONDS, WORK_JOULES_PER_GROWTH,
                BURST_MAXIMUM_GROWTH, EXHAUSTION_RATIO, EXHAUSTION_MULTIPLIER, YOUTH_LIMIT_SECONDS,
                YOUTH_MULTIPLIER);
    }

    private static double pendingAfter(Anatomy.TissueTraining training, double fatigue, double ageSeconds,
                                       double seconds) {
        BodySnapshot initial = body(training, fatigue, ageSeconds, 0);
        var load = new TissueCapabilities.Exertion(TISSUE, 0, LOAD_WATTS, seconds);
        BodySnapshot exerted = TissueCapabilities.exertAllTraining(initial, List.of(load));
        return exerted.tissueStates().get(0).pendingTrainingLoad();
    }

    static BodySnapshot body(Anatomy.TissueTraining training, double fatigue, double ageSeconds, double growth) {
        // 非人体样例：组织与部位满血，疲劳、年龄、成长由测试指定，时钟停在零点。
        BodyMessages.BodySnapshot message = BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI));
        BodyMessages.TissueDefinition definition = message.getStructure().getTissues(0).toBuilder()
                .setTraining(BodyProtobuf.toTraining(training))
                .build();
        BodyMessages.BodyStructure structure = message.getStructure().toBuilder()
                .setTissues(0, definition)
                .build();
        BodyMessages.TissueState state = message.getTissueStates(0).toBuilder()
                .setHp(definition.getMaxHp())
                .setFatigue(fatigue)
                .setTrainingGrowth(growth)
                .setPendingTrainingLoad(0)
                .build();
        BodyMessages.PartState part = message.getPartStates(0).toBuilder()
                .setHp(message.getStructure().getParts(0).getMaxHp())
                .build();
        BodyMessages.TimeCursor time = message.getSettledAt().toBuilder()
                .setElapsedMillis(0)
                .build();
        BodyMessages.VitalityState vitality = message.getVitality().toBuilder()
                .setAgeSeconds(ageSeconds)
                .setSpentLifespanSeconds(0)
                .build();
        BodyMessages.BodySnapshot body = message.toBuilder()
                .setStructure(structure)
                .setTissueStates(0, state)
                .setPartStates(0, part)
                .setSettledAt(time)
                .setVitality(vitality)
                .clearTransits()
                .setRevision(0)
                .build();
        return BodyProtobuf.fromMessage(body);
    }

    private static ExertTissues exertion(double seconds) {
        ExertTissue load = ExertTissue.newBuilder()
                .setTissueId(TISSUE.value())
                .setForceNewtons(0)
                .setPowerWatts(LOAD_WATTS)
                .setDurationSeconds(seconds)
                .build();
        return ExertTissues.newBuilder().addLoads(load).build();
    }

    private static BodyCommandHandler<String> handler(InMemoryBodyStore store) {
        // 做功要求身体已结清到宿主时刻，时间源只回报身体自己的时钟。
        return new BodyCommandHandler<>((caller, command) -> {
            if (caller.equals("owner")) {
                return Optional.of(caller);
            }
            return Optional.empty();
        },
                (caller, command, body) -> caller.equals("owner"),
                (caller, body) -> settledPlan(body),
                store, (caller, receipt, before, after) -> { /* 回执由 Store 原子保存。 */ });
    }

    private static TimeAdvancePlan settledPlan(BodySnapshot body) {
        return TimeAdvancePlan.newBuilder()
                .setTarget(BodyProtobuf.toTime(body.settledAt()))
                .setBiologicalSecondsPerSimulationSecond(1)
                .setMode(TimeAdvanceMode.ACTIVE)
                .build();
    }

    private static byte[] request(String id, BodySnapshot body, ExertTissues exertion) {
        var command = BodyCommand.newBuilder()
                .setBodyId(body.id().value())
                .setExpectedRevision(body.revision())
                .setExertTissues(exertion)
                .build();
        var request = RequestEnvelope.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(id)
                .setBodyCommand(command)
                .build();
        return MeridianProtocol.encodeRequest(request);
    }

    private static void assertFailure(byte[] response, FailureCode code) {
        assertEquals(code, MeridianProtocol.decodeResponse(response).getFailure().getCode());
    }
}
