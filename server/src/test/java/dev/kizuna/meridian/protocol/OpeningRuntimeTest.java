package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.*;
import dev.kizuna.meridian.environment.EnvironmentAbsorption;
import dev.kizuna.meridian.environment.EnvironmentConfigLoader;
import dev.kizuna.meridian.environment.EnvironmentQiRules;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.EnvironmentMessages.*;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.*;
import dev.kizuna.meridian.protocol.pb.OpeningMessages;
import dev.kizuna.meridian.server.*;
import org.junit.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

/** 整体回归：真实通路引导、连续条件、独立费用、恢复和原子回执。 */
public class OpeningRuntimeTest {
    private static final double PRECISION_DENSITY = 0.1;
    private static final double PRECISION_TARGET_VOLUME = 0.8749999999999999;
    private static final double PRECISION_GUIDANCE_VOLUME = 0.7;
    private static final long PRECISION_END_MILLIS = 2000;
    private static final double PRECISION_QI_TOLERANCE = 1e-12;

    @Test
    public void mixedGuidanceFiltersInvisibleCargoAndKeepsCostsAndCapacity() {
        // 目标引导体积为 0.7，火属性反算后的正尾差不能带出扣不动的木属性。
        BodySnapshot initial = mixedGuidanceBody();
        var boundedRule = rule().toBuilder()
                .setLumenVolumeGain(0)
                .setGuidanceBatchQi(1)
                .build();
        BodySnapshot started = OpeningRuntime.start(initial, OpeningProtobuf.fromRule(boundedRule),
                ActionProtobuf.fromDefinition(action()));
        BodySnapshot dispatched = BodyTimeAdvancement.apply(started, plan(0)).body();
        List<QiTransit> transits = dispatched.transits();
        assertEquals(1, transits.size());
        QiTransit transit = transits.get(0);
        QiInventory cargo = transit.cargo();
        assertEquals(List.of(new Qi(Qi.QiAttribute.FIRE,
                PRECISION_GUIDANCE_VOLUME * PRECISION_DENSITY, PRECISION_DENSITY)), cargo.entries());
        assertTrue(cargo.totalQi() <= boundedRule.getGuidanceBatchQi());
        assertEquals(boundedRule.getGuidanceQiPerSecond(), transit.throughputPerSecond(), 0);
        assertTrue(cargo.volume() <= PRECISION_GUIDANCE_VOLUME);

        // 到达和适应计时使用真实任务；保持原费用规则，完成后源木属性、容量和总量仍有效。
        var advanced = BodyTimeAdvancement.apply(dispatched, plan(PRECISION_END_MILLIS));
        BodySnapshot completed = advanced.body();
        List<MeridianState> meridians = completed.meridianStates();
        assertEquals(OpeningTask.Status.COMPLETED, completed.openingTask().status());
        assertEquals(1, meridians.get(1).lumenQi().entries().get(1).amount(), 0);
        assertTrue(meridians.get(0).lumenQi().volume() <= PRECISION_TARGET_VOLUME);
        assertEquals(initial.totalQi(), completed.totalQi() + advanced.releasedQi().totalQi(), PRECISION_QI_TOLERANCE);
        assertEquals(0, advanced.releasedQi().totalQi(), 0);
        assertTrue(completed.organStates().get(0).fatigueJoules() > 0);
        assertTrue(completed.tissueStates().get(0).fatigue() > 0);
        assertTrue(completed.transits().isEmpty());
    }

    @Test
    public void sessionChecksOriginalRevisionBeforeSettlingAndReauthorizesRetries() {
        // UI 使用旧区间末尾的快照；入口结时不能制造必然冲突，也不能接受本已过期的版本。
        var store = new InMemoryBodyStore(List.of(body()), List.of());
        var now = new AtomicLong(500);
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        var session = new OpeningSession<>("owner", new BodyId("creature-1"), handler(store, now), store,
                (caller, id) -> allowed.get());
        var intent = OpeningMessages.MeridianOpeningRequest.newBuilder().setProtocolVersion(1)
                .setRequestId("ui-open").setBodyId("creature-1").setExpectedRevision(0)
                .setStart(OpeningMessages.StartMeridianOpening.newBuilder().setRuleId("sample:open").setRuleVersion(1))
                .build();
        var response = session.handle(intent);
        assertTrue(response.toString(), response.hasCommandCommitted());
        BodySnapshot started = current(store);
        assertEquals(500, started.settledAt().elapsedMillis());
        assertEquals(0, started.openingTask().heldMillis());
        assertEquals(0, started.organStates().get(0).fatigueJoules(), 0);

        // 重试不再结时或扣费；同身份改意图和跨身体请求都要被拒绝。
        now.set(1500);
        assertEquals(response, session.handle(intent));
        assertEquals(started, current(store));
        assertEquals(FailureCode.REQUEST_ID_CONFLICT, session.handle(intent.toBuilder().clearStart()
                .setPause(OpeningMessages.PauseMeridianOpening.newBuilder().setMeridianId("channel")).build())
                .getFailure().getCode());
        assertEquals(FailureCode.ACCESS_DENIED, session.handle(intent.toBuilder().setBodyId("other").build())
                .getFailure().getCode());
        assertEquals(FailureCode.REVISION_CONFLICT,
                session.handle(intent.toBuilder().setRequestId("stale").build()).getFailure().getCode());
        assertEquals(started, current(store));
        allowed.set(false);
        assertEquals(FailureCode.ACCESS_DENIED, session.handle(intent).getFailure().getCode());
    }

    @Test
    public void sessionAcceptsOlderRevisionOnlyWhileOpeningTaskIsUnchanged() {
        // 余量每刻都在改版本，玩家点下去时手里的版本总是旧的；任务没变过就照常执行，变过以后旧依据作废。
        var store = new InMemoryBodyStore(List.of(body()), List.of());
        var now = new AtomicLong(500);
        var commands = handler(store, now);
        var session = new OpeningSession<>("owner", new BodyId("creature-1"), commands, store,
                (caller, id) -> true);
        long first = advance(commands, store, "flow-1");
        assertEquals(FailureCode.REVISION_CONFLICT,
                session.handle(opening("first", first - 1)).getFailure().getCode());

        now.set(600);
        long flowed = advance(commands, store, "flow-2");
        assertTrue(flowed > first);
        assertEquals(FailureCode.REVISION_CONFLICT,
                session.handle(opening("future", flowed + 1)).getFailure().getCode());
        var started = session.handle(opening("retry", first));
        assertTrue(started.toString(), started.hasCommandCommitted());

        // 看到开始以前画面的暂停不算数；看到开始以后的，哪怕又流了几刻也能停。
        var pause = opening("stale-pause", flowed).toBuilder()
                .setPause(OpeningMessages.PauseMeridianOpening.newBuilder().setMeridianId("channel"))
                .build();
        assertEquals(FailureCode.REVISION_CONFLICT, session.handle(pause).getFailure().getCode());
        long seen = current(store).revision();
        now.set(700);
        assertTrue(advance(commands, store, "flow-3") > seen);
        var paused = session.handle(pause.toBuilder()
                .setRequestId("pause")
                .setExpectedRevision(seen)
                .build());
        assertTrue(paused.toString(), paused.hasCommandCommitted());
        assertEquals(OpeningTask.Status.PAUSED, current(store).openingTask().status());
        assertEquals(FailureCode.REVISION_CONFLICT,
                session.handle(opening("old-start", seen)).getFailure().getCode());
    }

    @Test
    public void oneClickStartsAndPausesWhileRevisionMovesEveryTick() {
        // 玩家的真实情形：每刻都改版本，画面 5 刻才更新一次；点一下就得开始，再点一下就得停。
        var store = new InMemoryBodyStore(List.of(body()), List.of());
        var now = new AtomicLong();
        var commands = handler(store, now);
        var session = new OpeningSession<>("owner", new BodyId("creature-1"), commands, store,
                (caller, id) -> true);
        long shown = current(store).revision();
        shown = showNextView(commands, store, now, shown);

        // 会话的首次请求可能拒一次，客户端收到新画面后自动重发；重发时版本又变了几次，也必须成功。
        var first = session.handle(opening("click", lag(commands, store, now, shown)));
        if (first.hasFailure()) {
            assertEquals(FailureCode.REVISION_CONFLICT, first.getFailure().getCode());
            shown = showNextView(commands, store, now, shown);
            first = session.handle(opening("click-resent", lag(commands, store, now, shown)));
        }
        assertTrue(first.toString(), first.hasCommandCommitted());
        assertTrue(current(store).openingTask().active());

        shown = showNextView(commands, store, now, shown);
        var paused = session.handle(pausing("pause", lag(commands, store, now, shown)));
        assertTrue(paused.toString(), paused.hasCommandCommitted());
        shown = showNextView(commands, store, now, shown);
        var resumed = session.handle(opening("resume", lag(commands, store, now, shown)));
        assertTrue(resumed.toString(), resumed.hasCommandCommitted());
    }

    @Test
    public void sessionRejectsOldRequestsAfterTaskStartsEndsOrChangesTarget() {
        // 三种任务变化各验一遍：变化以前看到的画面，开始和暂停都不算数，身体也不能被改动。
        var store = new InMemoryBodyStore(List.of(body()), List.of());
        var now = new AtomicLong(500);
        var supply = rule().toBuilder().setId("sample:open-supply").setTargetMeridianId("supply").build();
        var commands = handler(store, now, List.of(rule(), supply));
        var session = new OpeningSession<>("owner", new BodyId("creature-1"), commands, store,
                (caller, id) -> true);

        long beforeStart = current(store).revision();
        assertTrue(session.handle(opening("start", beforeStart)).hasCommandCommitted());
        assertStale(session, store, "started", beforeStart);

        // 任务在两次请求之间自己做完，会话没有经手，旧画面仍要作废。
        long running = current(store).revision();
        now.set(10_000);
        advance(commands, store, "finish");
        assertEquals(OpeningTask.Status.COMPLETED, current(store).openingTask().status());
        assertStale(session, store, "ended", running);

        long beforeSwitch = current(store).revision();
        now.set(10_100);
        var switched = session.handle(opening("switch", beforeSwitch).toBuilder()
                .setStart(OpeningMessages.StartMeridianOpening.newBuilder()
                        .setRuleId(supply.getId())
                        .setRuleVersion(1))
                .build());
        assertTrue(switched.toString(), switched.hasCommandCommitted());
        assertEquals("supply", current(store).openingTask().rule().targetMeridianId().value());
        assertStale(session, store, "switched", beforeSwitch);
    }

    private static void assertStale(OpeningSession<String> session, InMemoryBodyStore store, String name,
                                    long revision) {
        // 旧画面上的开始与暂停都按版本拒绝，且不留下任何改动。
        BodySnapshot before = current(store);
        assertTrue(revision < before.revision());
        assertEquals(name, FailureCode.REVISION_CONFLICT,
                session.handle(opening(name + "-old-start", revision)).getFailure().getCode());
        assertEquals(name, FailureCode.REVISION_CONFLICT,
                session.handle(pausing(name + "-old-pause", revision)).getFailure().getCode());
        assertEquals(before, current(store));
    }

    private static long showNextView(BodyCommandHandler<String> commands, InMemoryBodyStore store, AtomicLong now,
                                     long shown) {
        // 走完一个推送间隔，返回客户端新画面上的版本。
        for (int tick = 0; tick < 5; tick++) {
            now.addAndGet(50);
            advance(commands, store, "tick-" + now.get());
        }
        long revision = current(store).revision();
        assertTrue(revision >= shown + 5);
        return revision;
    }

    private static long lag(BodyCommandHandler<String> commands, InMemoryBodyStore store, AtomicLong now,
                            long shown) {
        // 请求在路上又过两刻，到达时画面版本必然已经落后。
        for (int tick = 0; tick < 2; tick++) {
            now.addAndGet(50);
            advance(commands, store, "tick-" + now.get());
        }
        assertTrue(current(store).revision() > shown);
        return shown;
    }

    private static OpeningMessages.MeridianOpeningRequest pausing(String requestId, long revision) {
        // 暂停与开始共用同一套版本规则。
        return opening(requestId, revision).toBuilder()
                .setPause(OpeningMessages.PauseMeridianOpening.newBuilder().setMeridianId("channel"))
                .build();
    }

    private static OpeningMessages.MeridianOpeningRequest opening(String requestId, long revision) {
        // 和界面一样只带规则身份与画面上的身体版本。
        return OpeningMessages.MeridianOpeningRequest.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(requestId)
                .setBodyId("creature-1")
                .setExpectedRevision(revision)
                .setStart(OpeningMessages.StartMeridianOpening.newBuilder()
                        .setRuleId("sample:open")
                        .setRuleVersion(1))
                .build();
    }

    private static long advance(BodyCommandHandler<String> commands, InMemoryBodyStore store, String requestId) {
        // 只推时间、不碰开脉任务，制造一次玩家看不见的版本变化。
        commands.handle("owner", request(store, requestId, BodyCommand.newBuilder()
                .setAdvanceTime(AdvanceTime.getDefaultInstance())));
        return current(store).revision();
    }

    @Test
    public void missingOrInvalidPolicyCannotStartAndMissingSavedPolicyPausesSafely() {
        // 缺策略与非法计划都不能建立任务；非人体 provider 只存在于测试 classpath。
        var missing = rule().toBuilder().setPolicyId("removed:opening").build();
        var rejected = assertThrows(dev.kizuna.meridian.error.MeridianErrors.IntakeRejected.class,
                () -> OpeningRuntime.start(body(), OpeningProtobuf.fromRule(missing), ActionProtobuf.fromDefinition(action())));
        assertEquals(FailureCode.OPENING_POLICY_UNAVAILABLE, rejected.code());
        var invalidPlan = rule().toBuilder().setPolicyConfig(SampleOpeningPolicy.configuration(0, false, false)).build();
        assertThrows(IllegalArgumentException.class, () -> OpeningRuntime.start(body(), OpeningProtobuf.fromRule(invalidPlan),
                ActionProtobuf.fromDefinition(action())));

        // 模拟存档恢复时原策略缺失；保留资源、停止成长，撤销占用并释放临时超额。
        var longRule = rule().toBuilder().setPolicyConfig(SampleOpeningPolicy.configuration(10000, false, false)).build();
        BodySnapshot started = OpeningRuntime.start(body(), OpeningProtobuf.fromRule(longRule), ActionProtobuf.fromDefinition(action()));
        BodySnapshot pressurized = BodyTimeAdvancement.apply(started, plan(2100)).body();
        var saved = BodyProtobuf.toMessage(pressurized);
        BodySnapshot unavailable = BodyProtobuf.fromMessage(saved.toBuilder().setOpeningTask(saved.getOpeningTask().toBuilder()
                .setRule(saved.getOpeningTask().getRule().toBuilder().setPolicyId("removed:opening"))).build());
        var paused = BodyTimeAdvancement.apply(unavailable, plan(2200));
        assertEquals(OpeningTask.Status.PAUSED, paused.body().openingTask().status());
        assertTrue(paused.body().actions().isEmpty());
        assertEquals(200, paused.body().structure().meridians().get(0).lumenVolume(), 0);
        assertEquals(unavailable.totalQi(), paused.body().totalQi() + paused.releasedQi().totalQi(), 1e-9);
    }

    @Test
    public void strictHoldingDrainsAndRefillsAcrossSaveAndDifferentAdvanceIntervals() {
        // 连续费用按全身占用体积分摊；目标仍高于门槛时，费用和分段推进保持一致。
        var consumingRule = rule().toBuilder().setPolicyConfig(SampleOpeningPolicy.configuration(10000, true, false))
                .setHoldQiPerSecond(.1).build();
        BodySnapshot started = OpeningRuntime.start(body(), OpeningProtobuf.fromRule(consumingRule),
                ActionProtobuf.fromDefinition(action()));
        var whole = BodyTimeAdvancement.apply(started, plan(15000));
        assertEquals(OpeningTask.Status.COMPLETED, whole.body().openingTask().status());
        assertEquals(started.totalQi(), whole.body().totalQi() + whole.releasedQi().totalQi(), 1e-8);
        // 本例没有临时超额，环境释放只有十秒累计维持费 1 元。
        assertEquals(1, whole.releasedQi().totalQi(), 1e-8);

        BodySnapshot split = started;
        double releasedQi = 0;
        for (long millis = 137; millis < 15000; millis += 137) {
            var advanced = BodyTimeAdvancement.apply(split, plan(millis));
            split = BodyProtobuf.decodeSnapshot(BodyProtobuf.encodeSnapshot(advanced.body()));
            releasedQi += advanced.releasedQi().totalQi();
        }
        var last = BodyTimeAdvancement.apply(split, plan(15000));
        assertEquals(whole.body().openingTask(), last.body().openingTask());
        assertEquals(whole.releasedQi().totalQi(), releasedQi + last.releasedQi().totalQi(), 1e-8);
        assertEquals(whole.body().totalQi(), last.body().totalQi(), 1e-8);
        assertEquals(whole.body().organStates().get(0).fatigueJoules(),
                last.body().organStates().get(0).fatigueJoules(), 1e-8);
    }

    @Test
    public void thresholdDepletionResetsBeforeCompletionAndStopsChargingWhilePreparing() {
        // 目标脉按体积检查；一秒扣费后略低于 80% 门槛，连续计时必须清零。
        var consumingRule = rule().toBuilder()
                .setGuidanceQiPerSecond(0).setGuidanceBatchQi(0)
                .setPolicyConfig(SampleOpeningPolicy.configuration(1000, true, false)).setHoldQiPerSecond(.05).build();
        BodySnapshot started = OpeningRuntime.start(thresholdBody(1.649), OpeningProtobuf.fromRule(consumingRule),
                ActionProtobuf.fromDefinition(action()));
        var whole = BodyTimeAdvancement.apply(started, plan(5000));
        assertEquals(OpeningTask.Status.PREPARING, whole.body().openingTask().status());
        assertEquals(0, whole.body().openingTask().heldMillis());
        assertEquals(1.59995, whole.body().meridianStates().get(0).lumenQi().totalQi(), 1e-9);
        assertEquals(.04905, whole.releasedQi().totalQi(), 1e-5);
        assertEquals(started.totalQi(), whole.body().totalQi() + whole.releasedQi().totalQi(), 1e-9);
        var first = BodyTimeAdvancement.apply(started, plan(500));
        assertEquals(500, first.body().openingTask().heldMillis());
        var second = BodyTimeAdvancement.apply(BodyProtobuf.decodeSnapshot(BodyProtobuf.encodeSnapshot(first.body())), plan(5000));
        assertEquals(whole.body().openingTask(), second.body().openingTask());
        assertEquals(.04905, first.releasedQi().totalQi() + second.releasedQi().totalQi(), 1e-5);

        // 恰好达到门槛属于可维持状态；按 >= 规则完成一秒适应。
        var exact = consumingRule.toBuilder().setHoldQiPerSecond(0).build();
        var waiting = OpeningRuntime.start(thresholdBody(1.6), OpeningProtobuf.fromRule(exact), ActionProtobuf.fromDefinition(action()));
        var unchanged = BodyTimeAdvancement.apply(waiting, plan(5000));
        assertEquals(OpeningTask.Status.COMPLETED, unchanged.body().openingTask().status());
        assertEquals(1000, unchanged.body().openingTask().heldMillis());
        assertEquals(0, unchanged.releasedQi().totalQi(), 0);
    }

    @Test
    public void commandGuidanceRestoreCompletionAndReplayConserveQi() {
        // 非人环路的未开经脉能够经专用任务汇集资源，普通主动运输仍受开拓门槛限制。
        BodySnapshot initial = guidanceBody();
        var store = new InMemoryBodyStore(List.of(initial), List.of());
        var now = new AtomicLong();
        var handler = handler(store, now);
        byte[] start = request(store, "start", BodyCommand.newBuilder().setStartMeridianOpening(
                OpeningMessages.StartMeridianOpening.newBuilder().setRuleId("sample:open").setRuleVersion(1)));
        byte[] response = handler.handle("owner", start);
        assertTrue(MeridianProtocol.decodeResponse(response).toString(), MeridianProtocol.decodeResponse(response).hasCommandCommitted());
        assertArrayEquals(response, handler.handle("owner", start));
        now.set(800);
        committed(handler, store, "advance-a", BodyCommand.newBuilder().setAdvanceTime(AdvanceTime.getDefaultInstance()));
        BodySnapshot during = current(store);
        assertTrue(during.openingTask().active());
        assertEquals(initial.totalQi(), during.totalQi(), 1e-9);
        assertTrue(during.organStates().get(0).fatigueJoules() > 0);
        assertTrue(during.tissueStates().get(0).fatigue() > 0);
        assertThrows(dev.kizuna.meridian.error.MeridianErrors.IntakeRejected.class,
                () -> BodyActions.stop(during, during.openingTask().actionInstanceId()));

        // 固定任务可经过 Protobuf 保存恢复，完成和释放在同一事务中发布。
        var restored = new InMemoryBodyStore(List.of(BodyProtobuf.decodeSnapshot(BodyProtobuf.encodeSnapshot(during))),
                store.receipts(), store.environmentQi());
        var resumed = handler(restored, now);
        now.set(10000);
        byte[] advance = request(restored, "finish", BodyCommand.newBuilder().setAdvanceTime(AdvanceTime.getDefaultInstance()));
        byte[] done = resumed.handle("owner", advance);
        assertTrue(MeridianProtocol.decodeResponse(done).toString(), MeridianProtocol.decodeResponse(done).hasCommandCommitted());
        BodySnapshot completed = current(restored);
        assertEquals(OpeningTask.Status.COMPLETED, completed.openingTask().status());
        assertEquals(MeridianOpening.Stage.OPENED, completed.meridianStates().get(0).opening().stage());
        assertEquals(300, completed.structure().meridians().get(0).lumenVolume(), 0);
        assertEquals(initial.totalQi(), completed.totalQi() + restored.environmentQi().totalQi(), 1e-9);
        assertEquals(0, restored.environmentQi().totalQi(), 1e-9);
        assertTrue(completed.actions().isEmpty());
        assertArrayEquals(done, resumed.handle("owner", advance));
        assertArrayEquals(response, resumed.handle("owner", start));
        assertEquals(completed, current(restored));

        // 分段次数不改变负荷、完成时刻和释放量。
        BodySnapshot started = OpeningRuntime.start(initial, OpeningProtobuf.fromRule(rule()), ActionProtobuf.fromDefinition(action()));
        var whole = BodyTimeAdvancement.apply(started, plan(10000));
        assertEquals(completed.structure(), whole.body().structure());
        assertEquals(completed.meridianStates(), whole.body().meridianStates());
        assertEquals(completed.organStates().get(0).fatigueJoules(), whole.body().organStates().get(0).fatigueJoules(), 1e-9);
        assertEquals(0, whole.releasedQi().totalQi(), 1e-9);
        assertThrows(dev.kizuna.meridian.error.MeridianErrors.IntakeRejected.class,
                () -> OpeningRuntime.start(completed, OpeningProtobuf.fromRule(rule()), ActionProtobuf.fromDefinition(action())));
    }

    @Test
    public void supplyWindowRequiresActualIntakeAndResetsInterruptedHold() {
        // 器官已有缓存不算新摄入；只用成功环境摄入算子的证据启动连续计时。
        var supplyRule = rule().toBuilder().setPolicyConfig(SampleOpeningPolicy.configuration(2000, false, true)).build();
        BodySnapshot started = OpeningRuntime.start(body(), OpeningProtobuf.fromRule(supplyRule), ActionProtobuf.fromDefinition(action()));
        BodySnapshot waiting = BodyTimeAdvancement.apply(started, plan(4000)).body();
        assertEquals(0, waiting.openingTask().heldMillis());
        assertEquals(OpeningTask.Status.PREPARING, waiting.openingTask().status());
        BodySnapshot supplied = OrganIntake.apply(waiting, new Anatomy.OrganId("filter"), free(.2), plan(4100)).body();
        BodySnapshot held = BodyTimeAdvancement.apply(supplied, plan(4500)).body();
        assertEquals(400, held.openingTask().heldMillis());
        BodySnapshot expired = BodyTimeAdvancement.apply(held, plan(5100)).body();
        assertEquals(0, expired.openingTask().heldMillis());
        assertEquals(OpeningTask.Status.PREPARING, expired.openingTask().status());
        assertTrue(expired.organStates().get(0).buffer().totalQi() > 0);

        // 暂停解除动作并停止扣费；独立器官耐力随后按指数恢复。
        var paused = OpeningRuntime.pause(expired, new Anatomy.MeridianId("channel"));
        assertEquals(OpeningTask.Status.PAUSED, paused.body().openingTask().status());
        assertEquals(expired.totalQi(), paused.body().totalQi() + paused.releasedQi().totalQi(), 1e-9);
        var rested = BodyTimeAdvancement.apply(paused.body(), plan(15100)).body();
        assertEquals(paused.body().organStates().get(0).fatigueJoules() / 2, rested.organStates().get(0).fatigueJoules(), 1e-9);
    }

    @Test
    public void exhaustionFreezeAndDeathCannotGrantFreeProgress() {
        // 长时间推进准确停在预算边界，不能用超长区间透支耐力后宣告成功。
        var longRule = OpeningProtobuf.fromRule(rule().toBuilder()
                .setPolicyConfig(SampleOpeningPolicy.configuration(100000, false, false)).build());
        BodySnapshot started = OpeningRuntime.start(body(), longRule, ActionProtobuf.fromDefinition(action()));
        var exhausted = BodyTimeAdvancement.apply(started, plan(100000));
        assertEquals(OpeningTask.Status.EXHAUSTED, exhausted.body().openingTask().status());
        assertEquals(200, exhausted.body().structure().meridians().get(0).lumenVolume(), 0);
        assertEquals(started.totalQi(), exhausted.body().totalQi() + exhausted.releasedQi().totalQi(), 1e-9);
        var frozen = BodyTimeAdvancement.apply(started, new BodyTimeAdvancement.Plan(plan(100000).target(), 0,
                BodyTimeAdvancement.Mode.LIFESPAN_ONLY));
        assertEquals(OpeningTask.Status.PAUSED, frozen.body().openingTask().status());
        assertEquals(0, frozen.body().openingTask().heldMillis());
        assertEquals(0, frozen.body().organStates().get(0).fatigueJoules(), 0);

        // 死亡优先于同毫秒的适应完成，并释放所有在途、器官、内腔与外壁明细。
        var message = BodyProtobuf.toMessage(started);
        BodySnapshot mortal = BodyProtobuf.fromMessage(message.toBuilder()
                .setVitality(message.getVitality().toBuilder().setLifespanLimitSeconds(1)).build());
        var death = BodyTimeAdvancement.apply(mortal, new BodyTimeAdvancement.Plan(plan(100000).target(), 1, BodyTimeAdvancement.Mode.ACTIVE));
        assertTrue(death.died());
        assertEquals(0, death.body().totalQi(), 0);
        assertEquals(started.totalQi(), death.releasedQi().totalQi(), 1e-9);
        assertTrue(death.body().actions().isEmpty());
        assertNull(death.body().openingTask());
    }

    @Test
    public void organDamageInterruptsPressureAndCommitsReleaseWithHealthEffect() {
        // 先沿真实通路引导真元，再验证器官受损会立即撤销任务且不扩容内腔。
        var longRule = rule().toBuilder().setPolicyConfig(SampleOpeningPolicy.configuration(10000, false, false)).build();
        BodySnapshot started = OpeningRuntime.start(guidanceBody(), OpeningProtobuf.fromRule(longRule), ActionProtobuf.fromDefinition(action()));
        BodySnapshot pressurized = BodyTimeAdvancement.apply(started, plan(2100)).body();
        assertTrue(pressurized.meridianStates().get(0).lumenQi().totalQi() > 1);
        var store = new InMemoryBodyStore(List.of(pressurized), List.of());
        var handler = new BodyCommandHandler<String>((caller, command) -> Optional.of(caller),
                (caller, command, current) -> true,
                (caller, current) -> TimeAdvancePlan.newBuilder().setTarget(BodyProtobuf.toTime(current.settledAt()))
                        .setMode(TimeAdvanceMode.ACTIVE).setBiologicalSecondsPerSimulationSecond(0).build(), store,
                (caller, receipt, before, after) -> { /* 只检查原子结果。 */ }, new OrganRecipeCatalog(List.of()),
                (caller, current, time) -> Optional.empty(), new ActionCatalog(List.of(action())),
                new MeridianOpeningCatalog(List.of(longRule)), caller -> false,
                payload -> HealthProtobuf.encodeResolution(DamageResolution
                        .newBuilder().setLethal(false).addLosses(HpLoss
                                .newBuilder().setTarget(BodyMessages.HealthTarget.newBuilder().setOrganId("filter")).setHp(30)).build()));
        var damage = BodyCommand.newBuilder().setDamageBody(DamageBody
                .newBuilder().setSourceId("sample:attack").setDamageType("sample:impact").setDamageHp(30)
                .setKind(DamageKind.BLUNT)
                .setHit(BodyMessages.HealthTarget.newBuilder().setOrganId("filter")));
        byte[] request = request(store, "interrupt", damage);
        byte[] response = handler.handleHealthEffect("owner", request);
        assertTrue(MeridianProtocol.decodeResponse(response).hasCommandCommitted());

        // 本次健康操作只增加一次版本，释放与身体同事务提交，重试不得重复清账。
        BodySnapshot interrupted = current(store);
        assertEquals(OpeningTask.Status.DAMAGED, interrupted.openingTask().status());
        assertTrue(interrupted.actions().isEmpty());
        assertEquals(pressurized.revision() + 1, interrupted.revision());
        assertEquals(200, interrupted.structure().meridians().get(0).lumenVolume(), 0);
        assertTrue(interrupted.meridianStates().get(0).lumenQi().volume()
                <= interrupted.structure().meridians().get(0).lumenVolume());
        assertEquals(0, store.environmentQi().totalQi(), 1e-9);
        assertEquals(pressurized.totalQi(), interrupted.totalQi() + store.environmentQi().totalQi(), 1e-9);
        assertArrayEquals(response, handler.handleHealthEffect("owner", request));
        assertEquals(interrupted, current(store));
    }

    @Test
    public void contactWithFullOrganCountsAsSupplyWithoutMovingQi() {
        // 器官装满时普通摄入照旧拒绝；接触原样呼回来源，只留证据，且和真实摄入共用每秒上限。
        var supplyRule = rule().toBuilder().setPolicyConfig(SampleOpeningPolicy.configuration(2000, false, true)).build();
        BodySnapshot idle = fullOrgan(body());
        var store = new InMemoryBodyStore(List.of(idle), List.of(), QiInventory.empty(), List.of(ambient()));
        assertEquals(FailureCode.CAPACITY_EXCEEDED, capture(store, "idle", true).getFailure().getCode());
        assertEquals(idle, current(store));

        BodySnapshot started = OpeningRuntime.start(idle, OpeningProtobuf.fromRule(supplyRule),
                ActionProtobuf.fromDefinition(action()));
        store = new InMemoryBodyStore(List.of(started), List.of(), QiInventory.empty(), List.of(ambient()));
        assertEquals(FailureCode.CAPACITY_EXCEEDED, capture(store, "taken", false).getFailure().getCode());
        assertEquals(started, current(store));
        var contacted = capture(store, "contact", true);
        assertTrue(contacted.toString(), contacted.hasCommandCommitted());
        BodySnapshot after = current(store);
        assertEquals(OpeningTask.Status.HOLDING, after.openingTask().status());
        assertEquals(10, after.openingTask().intakeSamples().getFirst().qi(), 1e-9);
        assertEquals(started.organStates(), after.organStates());
        assertEquals(started.totalQi(), after.totalQi(), 0);
        var source = store.environmentSource("sample:ambient").orElseThrow();
        assertEquals(1000, BodyProtobuf.fromInventory(source.getInventory()).totalQi(), 1e-9);
        assertEquals(FailureCode.CAPACITY_EXCEEDED, capture(store, "same-second", true).getFailure().getCode());

        // 存档往返保留证据和本秒用量。
        BodySnapshot loaded = BodyProtobuf.decodeSnapshot(BodyProtobuf.encodeSnapshot(after));
        assertEquals(after, loaded);
        var restored = new InMemoryBodyStore(List.of(loaded), store.receipts(), store.environmentQi(), List.of(source));
        assertEquals(FailureCode.CAPACITY_EXCEEDED, capture(restored, "reloaded", true).getFailure().getCode());
    }

    private static BodySnapshot fullOrgan(BodySnapshot original) {
        // 只把摄入器官的缓存装满。
        var message = BodyProtobuf.toMessage(original).toBuilder();
        double capacity = message.getStructure().getOrgans(0).getVolumeCapacity();
        message.setOrganStates(0, message.getOrganStates(0).toBuilder()
                .setBuffer(BodyProtobuf.toInventory(free(capacity * .01))));
        return BodyProtobuf.fromMessage(message.build());
    }

    private static EnvironmentQiSource ambient() {
        // 每格 10 元，采样一格正好用完这个器官一秒的上限。
        var space = EnvironmentSpace.newBuilder().setProtocolVersion(1).setSourceId("sample:ambient")
                .setKind(EnvironmentSpaceKind.REGION_BACKGROUND).setVolumeBlocks(100).build();
        return EnvironmentAbsorption.initialize(space, free(1000), BodyProtobuf.toTime(plan(0).target()),
                BodyProtobuf.toTime(plan(10000).target()), new EnvironmentQiRules(EnvironmentConfigLoader.defaults()));
    }

    private static ResponseEnvelope capture(InMemoryBodyStore store, String id, boolean contactOnly) {
        // 走可信命中入口，配方产率两成。
        var recipe = BodyMessages.OrganRecipe.newBuilder().setId("sample:contact").setVersion(1)
                .setOrganKind("sample:filter").setInput(BodyProtobuf.toInventory(free(1)))
                .setOutput(BodyProtobuf.toInventory(free(.2))).setDurationMillis(1)
                .setMinimumRealm(BodyMessages.Realm.WANDERING_QI).build();
        var handler = new BodyCommandHandler<String>((caller, command) -> Optional.of(caller),
                (caller, command, body) -> true,
                (caller, body) -> TimeAdvancePlan.newBuilder().setTarget(BodyProtobuf.toTime(plan(0).target()))
                        .setBiologicalSecondsPerSimulationSecond(0).setMode(TimeAdvanceMode.ACTIVE).build(), store,
                (caller, receipt, before, after) -> { /* 原子结果由测试读取。 */ },
                new OrganRecipeCatalog(List.of(recipe)), (caller, body, plan) -> Optional.of("sample:ambient"));
        var capture = CaptureQi.newBuilder().setOrganId("filter").setRecipeId(recipe.getId()).setRecipeVersion(1)
                .setSampleVolumeBlocks(1).setContactOnly(contactOnly);
        return MeridianProtocol.decodeResponse(handler.handleCapturedQi("owner",
                request(store, id, BodyCommand.newBuilder().setCaptureQi(capture))));
    }

    private static BodySnapshot mixedGuidanceBody() {
        // 80% 的目标门槛恰为 0.7 体积；未开源脉持有两条可独立扣除的正常余额。
        var original = BodyProtobuf.toMessage(body());
        var targetDefinition = original.getStructure().getMeridians(0).toBuilder()
                .setLumenVolume(PRECISION_TARGET_VOLUME)
                .build();
        var structure = original.getStructure().toBuilder()
                .setMeridians(0, targetDefinition)
                .build();
        var target = original.getMeridianStates(0).toBuilder()
                .setLumenQi(BodyMessages.QiInventory.getDefaultInstance())
                .build();
        QiInventory mixed = new QiInventory(List.of(new Qi(Qi.QiAttribute.FIRE, 1, PRECISION_DENSITY),
                new Qi(Qi.QiAttribute.WOOD, 1, PRECISION_DENSITY)));
        var source = original.getMeridianStates(1).toBuilder()
                .setLumenQi(BodyProtobuf.toInventory(mixed))
                .build();
        var message = original.toBuilder()
                .setStructure(structure)
                .setMeridianStates(0, target)
                .setMeridianStates(1, source)
                .build();
        return BodyProtobuf.fromMessage(message);
    }

    private static BodySnapshot body() {
        // 两条经脉组成有向循环；输入器官和控制组织使用非人体身份。
        var base = BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI)).toBuilder();
        var structure = base.getStructure().toBuilder().clearConnections().clearMeridians();
        for (String id : List.of("channel", "supply")) {
            structure.addMeridians(BodyMessages.MeridianDefinition.newBuilder().setId(id).setDisplayName(id)
                    .addPartIds("body").setLumenVolume(id.equals("channel") ? 200 : 1000).setWallVolume(0)
                    .setThroughputPerSecond(4)
                    .setResilience(1).setFatigueCapacity(10)
                    .addPorts(BodyMessages.Port.newBuilder().setId(id + ".port").setDirection(BodyMessages.PortDirection.BIDIRECTIONAL)));
        }
        structure.addConnections(BodyMessages.Connection.newBuilder().setId("supply.channel").setFrom("supply.port")
                .setTo("channel.port").setResistance(0).setDistance(.01));
        structure.addConnections(BodyMessages.Connection.newBuilder().setId("channel.supply").setFrom("channel.port")
                .setTo("supply.port").setResistance(0).setDistance(.01));
        structure.setOrgans(0, structure.getOrgans(0).toBuilder()
                .setEndurance(BodyMessages.OrganEndurance.newBuilder().setEnduranceJoules(100).setMaximumWatts(20).setRecoveryHalfLifeSeconds(10))
                .setIntake(BodyMessages.OrganIntakeCapability.newBuilder().setMaxQiPerSecond(10)));
        base.setStructure(structure).clearTransits().clearMeridianStates().setRevision(0)
                .setSettledAt(base.getSettledAt().toBuilder().setElapsedMillis(0))
                .setVitality(base.getVitality().toBuilder().setAgeSeconds(0).setSpentLifespanSeconds(0));
        for (String id : List.of("channel", "supply")) {
            base.addMeridianStates(BodyMessages.MeridianState.newBuilder().setId(id).setFatigue(0)
                    .setLumenQi(BodyProtobuf.toInventory(free(id.equals("channel") ? 2 : 8)))
                    .setWallQi(BodyMessages.QiInventory.getDefaultInstance()).setCondition(BodyMessages.MeridianCondition.INTACT)
                    .setOpening(BodyMessages.MeridianOpening.newBuilder().setStage(BodyMessages.MeridianOpeningStage.UNOPENED).setProgress(0)));
        }
        base.setPartStates(0, base.getPartStates(0).toBuilder().setHp(100));
        base.setTissueStates(0, base.getTissueStates(0).toBuilder().setHp(50).setFatigue(0));
        base.setOrganStates(0, base.getOrganStates(0).toBuilder().setHp(30));
        return BodyProtobuf.fromMessage(base.build());
    }

    private static BodySnapshot thresholdBody(double targetQi) {
        // 仅为边界回归调整目标脉存量；密度 0.01 下 1.6 元正好对应 80% 体积。
        var message = BodyProtobuf.toMessage(body());
        return BodyProtobuf.fromMessage(message.toBuilder().setMeridianStates(0,
                message.getMeridianStates(0).toBuilder().setLumenQi(BodyProtobuf.toInventory(free(targetQi))))
                .setMeridianStates(1, message.getMeridianStates(1).toBuilder()
                        .setLumenQi(BodyMessages.QiInventory.getDefaultInstance())).build());
    }

    private static BodySnapshot guidanceBody() {
        // 开拓前目标脉占用低于内容策略的引导线，由供给脉提供真实在途真元。
        var message = BodyProtobuf.toMessage(body());
        return BodyProtobuf.fromMessage(message.toBuilder().setMeridianStates(0,
                message.getMeridianStates(0).toBuilder().setLumenQi(BodyProtobuf.toInventory(free(1)))).build());
    }

    private static BodyMessages.MeridianOpeningRule rule() {
        // 小型规则覆盖稳定体积内的引导和永久扩容，产品数值由附属配置。
        return BodyMessages.MeridianOpeningRule.newBuilder().setId("sample:open").setVersion(1).setDisplayName("环路开拓")
            .setTargetMeridianId("channel")
                .setPolicyId("sample:opening").setPolicyConfig(SampleOpeningPolicy.configuration(1000, false, false))
                .setActionId("sample:focus").setActionVersion(1)
                .setContinuousHold(true).setLumenVolumeGain(100)
                .setGuidanceQiPerSecond(2).setGuidanceBatchQi(1)
                .addEfforts(BodyMessages.OpeningEffort.newBuilder().setOrganId("filter").setWatts(2))
                .addEfforts(BodyMessages.OpeningEffort.newBuilder().setTissueId("tendril").setWatts(1)).build();
    }

    private static BodyMessages.ActionDefinition action() {
        // 摄入和独立成本都必须包含在可信动作的占用声明里。
        return BodyMessages.ActionDefinition.newBuilder().setId("sample:focus").setVersion(1).setDisplayName("引导")
                .addOrganIds("filter").addTissueIds("tendril").build();
    }

    private static QiInventory free(double amount) {
        // 测试资源使用唯一属性，数量仍由真实账户搬运。
        return new QiInventory(List.of(new Qi(Qi.QiAttribute.NONE, amount, .01)));
    }

    private static BodyTimeAdvancement.Plan plan(long millis) {
        // 使用同一模拟时钟，关闭老化仅便于隔离运行成本。
        return new BodyTimeAdvancement.Plan(new TimeCursor(new DefinitionId("sample:world"), "epoch-1", millis), 0,
                BodyTimeAdvancement.Mode.ACTIVE);
    }

    private static BodyCommandHandler<String> handler(InMemoryBodyStore store, AtomicLong now) {
        // 多数用例只需要一条开脉规则。
        return handler(store, now, List.of(rule()));
    }

    private static BodyCommandHandler<String> handler(InMemoryBodyStore store, AtomicLong now,
                                                      List<BodyMessages.MeridianOpeningRule> rules) {
        // 真实命令入口、不可变内容目录和事务复算共用这一组测试宿主依赖。
        return new BodyCommandHandler<>((caller, command) -> Optional.of(caller), (caller, command, body) -> true,
                (caller, body) -> TimeAdvancePlan.newBuilder().setTarget(BodyProtobuf.toTime(plan(now.get()).target()))
                        .setBiologicalSecondsPerSimulationSecond(0).setMode(TimeAdvanceMode.ACTIVE).build(), store,
                (caller, receipt, before, after) -> { /* 原子结果由测试读取。 */ }, new OrganRecipeCatalog(List.of()),
                (caller, body, plan) -> Optional.empty(), new ActionCatalog(List.of(action())), new MeridianOpeningCatalog(rules));
    }

    private static BodySnapshot current(InMemoryBodyStore store) {
        // 查询当前唯一权威版本。
        return store.find(new BodyId("creature-1")).orElseThrow();
    }

    private static byte[] request(InMemoryBodyStore store, String id, BodyCommand.Builder command) {
        // 新请求引用当前 revision；重试复用原字节以保护幂等契约。
        return MeridianProtocol.encodeRequest(RequestEnvelope.newBuilder().setProtocolVersion(1).setRequestId(id)
                .setBodyCommand(command.setBodyId("creature-1").setExpectedRevision(current(store).revision())).build());
    }

    private static void committed(BodyCommandHandler<String> handler, InMemoryBodyStore store, String id, BodyCommand.Builder command) {
        // 业务拒绝必须让测试失败，不能把没有异常视作成功执行。
        var response = MeridianProtocol.decodeResponse(handler.handle("owner", request(store, id, command)));
        assertTrue(response.toString(), response.hasCommandCommitted());
    }
}
