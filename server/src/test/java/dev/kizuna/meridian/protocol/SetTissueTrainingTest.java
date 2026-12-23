package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.QiInventory;
import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.SetTissueTraining;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.TissueTrainingAssignment;
import dev.kizuna.meridian.server.BodyCommandHandler;
import dev.kizuna.meridian.server.InMemoryBodyStore;
import org.junit.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 替换训练参数经由真实授权、事务和回执：补上缺失的定义、整块替换、成长截到新上限、其余事实不动。 */
public final class SetTissueTrainingTest {
    private static final String TISSUE = "tendril";
    private static final double LOWER_MAXIMUM = 0.3;
    private static final double GROWN = 0.45;
    private static final double PENDING = 123.5;
    private static final double EPSILON = 1e-12;

    @Test
    public void addsTrainingToUntrainedBodyAndReplaysAfterReload() {
        // 没有训练定义的老身体补上定义；只有构型维护专用入口能提交，重试与重载复用原回执。
        BodySnapshot initial = BodyProtobuf.fromMessage(BodyProtobuf.toMessage(
                ProtocolFixtures.snapshot(Realm.TRUE_QI)).toBuilder().setRevision(0).build());
        var store = new InMemoryBodyStore(List.of(initial), List.of(), QiInventory.empty());
        var handler = handler(store);
        Anatomy.TissueTraining training = TissueTrainingLoadTest.youthTraining();
        byte[] wire = request("set", initial, assignment(TISSUE, training));
        assertFailure(handler.handle("owner", wire), FailureCode.ACCESS_DENIED);
        assertFailure(handler.handleModuleTags("owner", wire), FailureCode.ACCESS_DENIED);
        assertFailure(handler.handleTissueTraining("other", wire), FailureCode.ACCESS_DENIED);
        byte[] response = handler.handleTissueTraining("owner", wire);
        assertTrue(MeridianProtocol.decodeResponse(response).hasCommandCommitted());
        BodySnapshot updated = store.find(initial.id()).orElseThrow();
        assertEquals(training, updated.structure().tissues().get(0).training());
        assertOnlyTrainingChanged(initial, updated);
        assertArrayEquals(response, handler.handleTissueTraining("owner", wire));
        var restored = BodyProtobuf.decodeSnapshot(BodyProtobuf.encodeSnapshot(updated));
        var reloaded = new InMemoryBodyStore(List.of(restored), store.receipts(), QiInventory.empty());
        assertArrayEquals(response, handler(reloaded).handleTissueTraining("owner", wire));
        assertEquals(updated, reloaded.find(initial.id()).orElseThrow());
    }

    @Test
    public void lowerMaximumCapsGrowthAndKeepsPendingLoad() {
        // 新耐力上限低于已巩固成长：成长截到上限，待巩固负荷保留。
        BodySnapshot grown = withPending(TissueTrainingLoadTest.body(TissueTrainingLoadTest.youthTraining(),
                0, 0, GROWN));
        var store = new InMemoryBodyStore(List.of(grown), List.of(), QiInventory.empty());
        var lower = new Anatomy.TissueTraining(LOWER_MAXIMUM, 600, 1_000);
        byte[] wire = request("cap", grown, assignment(TISSUE, lower));
        byte[] response = handler(store).handleTissueTraining("owner", wire);
        assertTrue(MeridianProtocol.decodeResponse(response).hasCommandCommitted());
        BodySnapshot capped = store.find(grown.id()).orElseThrow();
        assertEquals(LOWER_MAXIMUM, capped.tissueStates().get(0).trainingGrowth(), EPSILON);
        assertEquals(PENDING, capped.tissueStates().get(0).pendingTrainingLoad(), EPSILON);
        assertEquals(lower, capped.structure().tissues().get(0).training());
    }

    @Test
    public void rejectionsAreAtomicAndMalformedRequestsNeverReachTheBody() {
        // 没有这个组织、版本过期：整笔拒绝；空列表、重复组织、缺训练块、越界参数：编码时就拒绝。
        BodySnapshot initial = TissueTrainingLoadTest.body(TissueTrainingLoadTest.youthTraining(), 0, 0, 0);
        var store = new InMemoryBodyStore(List.of(initial), List.of(), QiInventory.empty());
        var handler = handler(store);
        var training = BodyProtobuf.toTraining(TissueTrainingLoadTest.youthTraining());
        var mixed = SetTissueTraining.newBuilder()
                .addTissues(assignmentMessage(TISSUE, training))
                .addTissues(assignmentMessage("missing", training))
                .build();
        assertFailure(handler.handleTissueTraining("owner", request("missing", initial, mixed)),
                FailureCode.MODULE_NOT_FOUND);
        assertEquals(initial, store.find(initial.id()).orElseThrow());
        assertEquals(0, store.receipts().size());
        handler.handleTissueTraining("owner", request("set", initial, mixed.toBuilder().removeTissues(1).build()));
        assertFailure(handler.handleTissueTraining("owner", request("stale", initial,
                mixed.toBuilder().removeTissues(1).build())), FailureCode.REVISION_CONFLICT);
        var twice = SetTissueTraining.newBuilder()
                .addTissues(assignmentMessage(TISSUE, training))
                .addTissues(assignmentMessage(TISSUE, training))
                .build();
        var missingTraining = SetTissueTraining.newBuilder()
                .addTissues(TissueTrainingAssignment.newBuilder().setTissueId(TISSUE))
                .build();
        var overRatio = SetTissueTraining.newBuilder()
                .addTissues(assignmentMessage(TISSUE, training.toBuilder().setExhaustionFatigueRatio(1.5).build()))
                .build();
        for (SetTissueTraining malformed : List.of(SetTissueTraining.getDefaultInstance(), twice, missingTraining,
                overRatio)) {
            assertThrows(RuntimeException.class, () -> request("malformed", initial, malformed));
        }
    }

    private static void assertOnlyTrainingChanged(BodySnapshot initial, BodySnapshot updated) {
        // 除了那一块组织的训练定义和版本，其余构型、资源、伤势和时间逐字段一致。
        var original = BodyProtobuf.toMessage(initial);
        var message = BodyProtobuf.toMessage(updated);
        var structure = message.getStructure().toBuilder()
                .setTissues(0, original.getStructure().getTissues(0))
                .build();
        var unchanged = message.toBuilder()
                .setStructure(structure)
                .setRevision(0)
                .build();
        assertEquals(original, unchanged);
        assertEquals(1, updated.revision());
    }

    private static BodySnapshot withPending(BodySnapshot body) {
        BodyMessages.BodySnapshot message = BodyProtobuf.toMessage(body);
        BodyMessages.TissueState state = message.getTissueStates(0).toBuilder()
                .setPendingTrainingLoad(PENDING)
                .build();
        return BodyProtobuf.fromMessage(message.toBuilder().setTissueStates(0, state).build());
    }

    private static SetTissueTraining assignment(String tissue, Anatomy.TissueTraining training) {
        return SetTissueTraining.newBuilder()
                .addTissues(assignmentMessage(tissue, BodyProtobuf.toTraining(training)))
                .build();
    }

    private static TissueTrainingAssignment assignmentMessage(String tissue, BodyMessages.TissueTraining training) {
        return TissueTrainingAssignment.newBuilder()
                .setTissueId(tissue)
                .setTraining(training)
                .build();
    }

    private static BodyCommandHandler<String> handler(InMemoryBodyStore store) {
        // 专用入口仍需通过宿主身份和私有策略；替换训练参数不读身体时钟。
        return new BodyCommandHandler<>((caller, command) -> {
            if (caller.equals("owner")) {
                return Optional.of(caller);
            }
            return Optional.empty();
        },
                (caller, command, body) -> caller.equals("owner"),
                (caller, body) -> { throw new AssertionError("替换训练参数不应读取时钟"); },
                store, (caller, receipt, before, after) -> { /* 回执由 Store 原子保存。 */ });
    }

    private static byte[] request(String id, BodySnapshot body, SetTissueTraining training) {
        var command = BodyCommand.newBuilder()
                .setBodyId(body.id().value())
                .setExpectedRevision(body.revision())
                .setSetTissueTraining(training)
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
