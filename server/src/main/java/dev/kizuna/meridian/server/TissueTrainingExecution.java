package dev.kizuna.meridian.server;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.error.MeridianErrors;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.SetTissueTraining;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.TissueTrainingAssignment;

import java.util.HashSet;

import static dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode.MODULE_NOT_FOUND;
import static dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode.REVISION_EXHAUSTED;

/**
 * 可信构型维护整块替换组织的训练参数，让已有身体跟上内容当前的训练定义。
 * 已巩固成长超过新耐力上限的截到上限，待巩固负荷保留；命令执行与事务暂存复算共用同一规则。
 */
public final class TissueTrainingExecution {
    private TissueTrainingExecution() {
        // 训练参数由经过授权的内容宿主提供，这里只做规则。
    }

    public static void validate(SetTissueTraining request) {
        // 协议先限制工作量、唯一目标和参数范围；组织存在与否在锁定身体后检查。
        if (request.getTissuesCount() == 0 || request.getTissuesCount() > MeridianProtocol.MAX_LIST_ENTRIES) {
            throw MeridianErrors.invalid(MeridianErrors.INVALID_TISSUE_TRAINING);
        }
        var targets = new HashSet<String>();
        for (TissueTrainingAssignment assignment : request.getTissuesList()) {
            String id = new Anatomy.TissueId(assignment.getTissueId()).value();
            if (!targets.add(id) || !assignment.hasTraining()) {
                throw MeridianErrors.invalid(MeridianErrors.INVALID_TISSUE_TRAINING);
            }
            // 由核心 record 检查各参数范围，越界时抛出数据校验异常。
            BodyProtobuf.fromTraining(assignment.getTraining());
        }
    }

    public static BodySnapshot apply(BodySnapshot body, SetTissueTraining request) {
        // 保留其余构型和全部状态，只在权威候选上改指定组织的训练参数、截顶成长与版本。
        validate(request);
        if (body.revision() == Long.MAX_VALUE) {
            throw MeridianErrors.rejectTissueTraining(REVISION_EXHAUSTED);
        }
        BodyMessages.BodySnapshot.Builder updated = BodyProtobuf.toMessage(body).toBuilder();
        for (TissueTrainingAssignment assignment : request.getTissuesList()) {
            replaceDefinition(updated.getStructureBuilder(), assignment);
            capGrowth(updated, assignment);
        }
        return BodyProtobuf.fromMessage(updated.setRevision(body.revision() + 1).build());
    }

    private static void replaceDefinition(BodyMessages.BodyStructure.Builder structure,
                                          TissueTrainingAssignment assignment) {
        // 仅按组织实际 ID 定位；编码经核心 record 往返，取缺省值的可选项与内容新建身体一致。
        BodyMessages.TissueTraining training = BodyProtobuf.toTraining(
                BodyProtobuf.fromTraining(assignment.getTraining()));
        for (int index = 0; index < structure.getTissuesCount(); index++) {
            BodyMessages.TissueDefinition tissue = structure.getTissues(index);
            if (tissue.getId().equals(assignment.getTissueId())) {
                structure.setTissues(index, tissue.toBuilder().setTraining(training));
                return;
            }
        }
        throw MeridianErrors.rejectTissueTraining(MODULE_NOT_FOUND);
    }

    private static void capGrowth(BodyMessages.BodySnapshot.Builder body, TissueTrainingAssignment assignment) {
        // 新上限低于已巩固成长时截到上限；待巩固负荷保留，巩固时按新上限减速。
        double maximumGrowth = assignment.getTraining().getMaximumGrowth();
        for (int index = 0; index < body.getTissueStatesCount(); index++) {
            BodyMessages.TissueState state = body.getTissueStates(index);
            if (state.getId().equals(assignment.getTissueId())) {
                double growth = Math.min(state.getTrainingGrowth(), maximumGrowth);
                body.setTissueStates(index, state.toBuilder().setTrainingGrowth(growth));
                return;
            }
        }
        throw MeridianErrors.rejectTissueTraining(MODULE_NOT_FOUND);
    }
}
