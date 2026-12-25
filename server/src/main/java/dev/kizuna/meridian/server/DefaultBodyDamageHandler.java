package dev.kizuna.meridian.server;

import dev.kizuna.meridian.error.MeridianErrors;
import dev.kizuna.meridian.protocol.HealthProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.BodyMessages.PartState;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageContext;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** 通用兜底：未指定命中时随机选取存活部位，只扣该账户，全部部位归零时判死。 */
public final class DefaultBodyDamageHandler implements BodyDamageHandler {
    @Override
    public byte[] resolve(byte[] payload) {
        // 字节入口：解码校验后走同一套对象计算，结果编码前再校验一遍。
        return HealthProtobuf.encodeResolution(resolve(HealthProtobuf.decodeContext(payload)));
    }

    @Override
    public DamageResolution resolve(DamageContext context) {
        // 使用已校验的权威快照选取一次命中；具体目标随损失方案保存到回执。
        HealthTarget hit = selectHit(context);
        double damageHp = context.getDamage().getDamageHp();

        // 兜底只在所有部位都无 HP 时判死，关键部位及特殊生命规则由附属覆盖。
        boolean lethal = true;
        for (PartState part : context.getBody().getPartStatesList()) {
            double remainingHp = part.getHp();
            if (hit.hasPartId() && part.getId().equals(hit.getPartId())) {
                remainingHp = Math.max(0, remainingHp - damageHp);
            }
            if (remainingHp > 0) {
                lethal = false;
                break;
            }
        }

        var resolution = DamageResolution.newBuilder().setLethal(lethal);
        if (moves(currentHp(context, hit), damageHp)) {
            resolution.addLosses(HpLoss.newBuilder().setTarget(hit).setHp(damageHp));
        }
        return resolution.build();
    }

    private static boolean moves(double hp, double amount) {
        // 减不动血量的零头按没伤到处理，否则提交时会按精度丢失拒绝整笔；已经归零的账户照旧记损失，由提交方裁剪。
        return hp == 0 || hp - Math.min(hp, amount) != hp;
    }

    private static double currentHp(DamageContext context, HealthTarget target) {
        // 身上没有的目标当作 0：损失原样留着，由提交方按找不到模块拒绝。
        var body = context.getBody();
        return switch (target.getModuleCase()) {
            case PART_ID -> body.getPartStatesList().stream().filter(part -> part.getId().equals(target.getPartId()))
                    .mapToDouble(part -> part.getHp()).findFirst().orElse(0);
            case TISSUE_ID -> body.getTissueStatesList().stream()
                    .filter(tissue -> tissue.getId().equals(target.getTissueId()))
                    .mapToDouble(tissue -> tissue.getHp()).findFirst().orElse(0);
            case ORGAN_ID -> body.getOrganStatesList().stream()
                    .filter(organ -> organ.getId().equals(target.getOrganId()))
                    .mapToDouble(organ -> organ.getHp()).findFirst().orElse(0);
            case MODULE_NOT_SET -> 0;
        };
    }

    public static HealthTarget selectHit(DamageContext context) {
        // 生物附属可复用相同选点规则；上下文应先由 HealthProtobuf 解码校验。
        if (context.getDamage().hasHit()) {
            return context.getDamage().getHit();
        }

        // 不推断人类部位名、体积或权重；每个尚有 HP 的实际部位被命中的概率相同。
        List<PartState> candidates = context.getBody().getPartStatesList().stream()
                .filter(part -> part.getHp() > 0)
                .toList();
        if (candidates.isEmpty()) {
            throw MeridianErrors.rejectHealth(FailureCode.MODULE_UNAVAILABLE);
        }
        int selectedIndex = ThreadLocalRandom.current().nextInt(candidates.size());
        return HealthTarget.newBuilder().setPartId(candidates.get(selectedIndex).getId()).build();
    }
}
