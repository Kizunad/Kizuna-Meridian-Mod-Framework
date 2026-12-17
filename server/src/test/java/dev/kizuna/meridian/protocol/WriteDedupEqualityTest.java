package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.DamageAttachment;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.TissueFatigueIncrease;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HealBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.Healing;
import dev.kizuna.meridian.protocol.pb.MeridianMessages;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.TimeAdvanceMode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.TimeAdvancePlan;
import dev.kizuna.meridian.server.BodyCommandHandler;
import dev.kizuna.meridian.server.InMemoryBodyStore;
import org.junit.Test;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 写路径去重 D（12-18）：核心处理器暂存自己算出的结果时省掉的重算和重复校验，不能改变任何提交结果。
 * 同一串伤害、附带疲劳的伤害、治疗和活动，分别在「省掉」和「照旧全做」两种模式下跑，
 * 每一步比响应字节、身体（记录逐字段 equals）、全部回执（protobuf 逐字段 equals）和环境账。
 */
public class WriteDedupEqualityTest {
    private static final String VERIFY = "meridian.dedup.verify";
    private static final String SOURCE = "sample:technique";

    @Test
    public void skippedReplayCommitsExactlyWhatTheFullReplayCommits() {
        String saved = System.getProperty(VERIFY);
        try {
            // 夹具的修订号在上限，和伤势测试一样从 0 起、游标归零。
            var fixture = BodyProtobuf.toMessage(ProtocolFixtures.snapshot(Realm.WANDERING_QI));
            var initial = BodyProtobuf.fromMessage(fixture.toBuilder().setRevision(0)
                    .setSettledAt(fixture.getSettledAt().toBuilder().setElapsedMillis(0)).build());
            var lean = new InMemoryBodyStore(List.of(initial), List.of());
            var full = new InMemoryBodyStore(List.of(initial), List.of());
            var leanHandler = handler(lean);
            var fullHandler = handler(full);
            List<Function<BodySnapshot, BodyCommand.Builder>> steps = List.of(
                    body -> damage(15, null),
                    body -> damage(4, fatigue(2)),
                    body -> heal(6),
                    body -> activity(fatigue(3)),
                    body -> damage(40, fatigue(1)),
                    body -> activity(fatigue(1)));
            int index = 0;
            for (var step : steps) {
                String id = "dedup-" + index++;
                var current = lean.find(initial.id()).orElseThrow();
                assertEquals(current, full.find(initial.id()).orElseThrow());
                byte[] request = MeridianProtocol.encodeRequest(MeridianMessages.RequestEnvelope.newBuilder()
                        .setProtocolVersion(MeridianProtocol.VERSION).setRequestId(id)
                        .setBodyCommand(step.apply(current).setBodyId(current.id().value())
                                .setExpectedRevision(current.revision()))
                        .build());
                System.setProperty(VERIFY, "false");
                byte[] leanResponse = send(leanHandler, request);
                System.setProperty(VERIFY, "true");
                byte[] fullResponse = send(fullHandler, request);
                var decoded = MeridianProtocol.decodeResponse(leanResponse);
                assertTrue(id + "：" + decoded, decoded.hasCommandCommitted());
                assertArrayEquals(id, fullResponse, leanResponse);
                assertEquals(id, full.find(initial.id()).orElseThrow(), lean.find(initial.id()).orElseThrow());
                assertEquals(id, full.receipts(), lean.receipts());
                assertEquals(id, full.environmentQi(), lean.environmentQi());
            }
            assertEquals(steps.size(), lean.find(initial.id()).orElseThrow().revision() - initial.revision());
        } finally {
            if (saved == null) {
                System.clearProperty(VERIFY);
            } else {
                System.setProperty(VERIFY, saved);
            }
        }
    }

    private static byte[] send(BodyCommandHandler<String> handler, byte[] request) {
        var command = MeridianProtocol.decodeRequest(request).getBodyCommand();
        return command.hasExecuteActivity() ? handler.handleActivity(SOURCE, request)
                : handler.handleHealthEffect("host", request);
    }

    private static BodyCommandHandler<String> handler(InMemoryBodyStore store) {
        // 默认伤害策略，与正式宿主一样经核心事务、上下文编码和暂存。
        return new BodyCommandHandler<>((caller, command) -> Optional.of(caller),
                (caller, command, body) -> true, (caller, body) -> plan(body), store,
                (caller, receipt, before, after) -> { /* 结果直接读 Store。 */ });
    }

    private static TimeAdvancePlan plan(BodySnapshot body) {
        return TimeAdvancePlan.newBuilder().setTarget(BodyProtobuf.toTime(body.settledAt()))
                .setMode(TimeAdvanceMode.ACTIVE).setBiologicalSecondsPerSimulationSecond(1).build();
    }

    private static BodyCommand.Builder damage(double hp, TissueFatigueIncrease fatigue) {
        var command = BodyCommand.newBuilder().setDamageBody(DamageBody.newBuilder().setSourceId("sample:attack")
                .setDamageType("sample:impact").setKind(DamageKind.BLUNT)
                .setHit(HealthTarget.newBuilder().setPartId("body")).setDamageHp(hp));
        if (fatigue != null) {
            command.setDamageAttachment(DamageAttachment.newBuilder().addTissueFatigue(fatigue));
        }
        return command;
    }

    private static BodyCommand.Builder heal(double hp) {
        return BodyCommand.newBuilder().setHealBody(HealBody.newBuilder().setSourceId("sample:salve")
                .addDoses(Healing.newBuilder().setTarget(HealthTarget.newBuilder().setPartId("body")).setHp(hp)));
    }

    private static BodyCommand.Builder activity(TissueFatigueIncrease fatigue) {
        return BodyCommand.newBuilder().setExecuteActivity(BodyActivity.newBuilder().addTissueFatigue(fatigue));
    }

    private static TissueFatigueIncrease fatigue(double points) {
        return TissueFatigueIncrease.newBuilder().setTissueId("tendril").setPoints(points).build();
    }
}
