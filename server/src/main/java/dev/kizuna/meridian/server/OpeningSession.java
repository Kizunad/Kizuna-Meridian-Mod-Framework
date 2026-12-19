package dev.kizuna.meridian.server;

import dev.kizuna.meridian.core.BodyId;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.OpeningTask;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.OpeningProtobuf;
import dev.kizuna.meridian.protocol.pb.OpeningMessages.MeridianOpeningRequest;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 连接内的开脉入口；串行结清旧时间后再开始操作，身体事实仍由命令处理器保存。
 *
 * <p>请求里的身体版本是客户端画面上的版本，不要求等于当前版本：真元流动和恢复几乎每刻都改版本，要求相等就点不成。
 * <ul>
 * <li>接受：版本不比当前新，且开脉任务从那一版以来没有开始、结束或换过目标。条件与余量一律按当前身体重新裁定。</li>
 * <li>照拒（{@code REVISION_CONFLICT}）：版本早于任务最近一次变化、比当前还新，或早于会话首次请求时的版本。</li>
 * </ul>
 * 这只放宽本入口；直接提交身体命令仍要求版本相等。
 */
public final class OpeningSession<C> {
    private final C context;
    private final BodyId bodyId;
    private final BodyCommandHandler<C> commands;
    private final BodySnapshotReader bodies;
    private final BodyReadPolicy<C> access;
    private final Map<String, Reply> replies = new LinkedHashMap<>();
    /** 客户端的依据不能早于这一版：开脉任务从这一版起没有开始、结束或换过目标。 */
    private long taskRevision = -1;
    private String taskIdentity = "";

    public OpeningSession(C context, BodyId bodyId, BodyCommandHandler<C> commands,
                          BodySnapshotReader bodies, BodyReadPolicy<C> access) {
        // 宿主绑定身份与身体；所有调用和其他身体事件在同一宿主执行序列中处理。
        this.context = context;
        this.bodyId = bodyId;
        this.commands = commands;
        this.bodies = bodies;
        this.access = access;
    }

    public ResponseEnvelope handle(MeridianOpeningRequest request) {
        // 重试先重新确认授权，再比较原始意图；不能用旧连接回执绕过撤权。
        OpeningProtobuf.validateRequest(request);
        if (!request.getBodyId().equals(bodyId.value()) || !access.canRead(context, bodyId)) {
            return failure(request, FailureCode.ACCESS_DENIED);
        }
        Reply previous = replies.get(request.getRequestId());
        if (previous != null) {
            if (!previous.request().equals(request)) {
                return failure(request, FailureCode.REQUEST_ID_CONFLICT);
            }
            return previous.response();
        }

        // 真元流动和恢复每刻都改身体版本，画面上的版本几乎总是旧的；只有开脉任务变过以后，旧依据才作废。
        BodySnapshot body = bodies.find(bodyId).orElse(null);
        ResponseEnvelope response;
        if (body == null) {
            response = failure(request, FailureCode.BODY_NOT_FOUND);
        } else {
            observeTask(body);
            if (request.getExpectedRevision() > body.revision()
                    || request.getExpectedRevision() < taskRevision) {
                response = failure(request, FailureCode.REVISION_CONFLICT);
            } else {
                response = execute(request, body);
                observeTask(bodies.find(bodyId).orElseThrow());
            }
        }
        replies.put(request.getRequestId(), new Reply(request, response));
        if (replies.size() > 64) {
            // 回执缓存只解决当前连接的重试；淘汰时抬高可接受的最早版本，旧意图再来仍按版本拒绝。
            Reply evicted = replies.remove(replies.keySet().iterator().next());
            taskRevision = Math.max(taskRevision, evicted.request().getExpectedRevision() + 1);
        }
        return response;
    }

    private void observeTask(BodySnapshot body) {
        // 会话看不到两次请求之间任务是哪一版变的，发现变了就以当前版为界；首次请求同样从当前版起算。
        OpeningTask task = body.openingTask();
        String identity = "";
        if (task != null && task.active()) {
            identity = task.actionInstanceId();
        }
        if (taskRevision < 0 || !identity.equals(taskIdentity)) {
            taskRevision = body.revision();
            taskIdentity = identity;
        }
    }

    private ResponseEnvelope execute(MeridianOpeningRequest request, BodySnapshot body) {
        // 旧区间沿旧动作结算，避免把按下按钮以前的时间算作凝聚或免除已有负载。
        ResponseEnvelope settled = command(UUID.randomUUID().toString(), BodyCommand.newBuilder()
                .setBodyId(bodyId.value()).setExpectedRevision(body.revision())
                .setAdvanceTime(AdvanceTime.getDefaultInstance()));
        if (settled.hasFailure() && settled.getFailure().getCode() != FailureCode.TIME_NOT_ADVANCED) {
            return failure(request, settled.getFailure().getCode());
        }

        BodySnapshot current = bodies.find(bodyId).orElseThrow();
        var intent = BodyCommand.newBuilder().setBodyId(bodyId.value()).setExpectedRevision(current.revision());
        if (request.hasStart()) {
            intent.setStartMeridianOpening(request.getStart());
        } else {
            intent.setPauseMeridianOpening(request.getPause());
        }
        return command(request.getRequestId(), intent);
    }

    private ResponseEnvelope command(String requestId, BodyCommand.Builder command) {
        // 授权、私有策略、目录、版本、费用与事务仍经过唯一权威处理器。
        var envelope = RequestEnvelope.newBuilder().setProtocolVersion(1).setRequestId(requestId)
                .setBodyCommand(command).build();
        return MeridianProtocol.decodeResponse(commands.handle(context, MeridianProtocol.encodeRequest(envelope)));
    }

    private static ResponseEnvelope failure(MeridianOpeningRequest request, FailureCode code) {
        // 对外仅返回公开失败码，响应身份固定为本次请求。
        return ResponseEnvelope.newBuilder().setProtocolVersion(1).setRequestId(request.getRequestId())
                .setFailure(RequestFailure.newBuilder().setCode(code)).build();
    }

    private record Reply(MeridianOpeningRequest request, ResponseEnvelope response) { }
}
