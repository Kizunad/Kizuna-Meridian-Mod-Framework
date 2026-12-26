package dev.kizuna.meridian.core;

import dev.kizuna.meridian.error.MeridianErrors;
import dev.kizuna.meridian.error.MeridianErrors.Data;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 可信构型声明的自然扩散；未开经脉参与生理流动，主动调用权限保持独立。 */
public final class PassiveQiDiffusion {
    private PassiveQiDiffusion() {
        // 调度只在资源变化及到达事件执行，平衡后的身体不需要轮询。
    }

    public static Optional<TimeCursor> nextBoundary(BodySnapshot body) {
        // 只有当前确实能发运的连接才安排唤醒；满载、阻塞和微小余差等待新的状态变化。
        MeridianErrors.required(body, Data.BODY_REQUIRED);
        if (body.vitality().dead() || body.vitality().remainingSeconds() == 0) {
            return Optional.empty();
        }
        List<Anatomy.Connection> connections = passiveConnections(body);
        if (connections.isEmpty()) {
            return Optional.empty();
        }
        var accounts = new QiAccounts(body);
        TransitLoad load = TransitLoad.of(accounts, body.transits());
        for (Anatomy.Connection connection : connections) {
            if (plan(accounts, load, connection, null).isPresent()) {
                return Optional.of(body.settledAt());
            }
        }
        return Optional.empty();
    }

    static List<Anatomy.Connection> passiveConnections(BodyView body) {
        // 分支按连接 ID 稳定处理，结果不依赖模板或存档列表的排列顺序。
        if (body.openingTask() != null && body.openingTask().active()) {
            // 开脉期间由专用引导接管经脉流向，避免自然压差立即把增压真元抽离。
            return List.of();
        }
        var guided = body.actions().stream().flatMap(action -> action.definition().guidedMeridianIds().stream())
                .collect(java.util.stream.Collectors.toSet());
        var controlledPorts = body.structure().meridians().stream().filter(item -> guided.contains(item.id()))
                .flatMap(item -> item.ports().stream()).map(Anatomy.Port::id)
                .collect(java.util.stream.Collectors.toSet());
        return body.structure().connections().stream()
                .filter(connection -> connection.passiveQiFlow() != null)
                .filter(connection -> !controlledPorts.contains(connection.from()) && !controlledPorts.contains(connection.to()))
                .sorted(Comparator.comparing(connection -> connection.id().value()))
                .toList();
    }

    /**
     * 一次推进里各条连接上回判「不发运」时看到的输入。一次长推进有几百个到达事件，每个事件只动一两个账户，
     * 其余连接两端都没变，再算一遍必然还是不发；输入有任何一项不同就照常重算。
     * 只能配同一份账户视图用：端点的容量和吞吐在一份视图里不变。
     */
    static final class Idle {
        private final Map<Anatomy.Connection, Inputs> inputs = new IdentityHashMap<>();
        /** 打开 {@code meridian.dedup.verify} 时照旧重算，结论不同就报错；单测默认打开。 */
        private final boolean verify = Boolean.getBoolean("meridian.dedup.verify");

        /** 账户明细不可变，按实例比；在途占用是汇总出来的数，按值比。 */
        private record Inputs(QiInventory source, QiInventory target, OrganProcess targetProcess,
                              double sourceUsed, double targetUsed, double targetReserved) {
            private boolean same(Inputs other) {
                return other != null && source == other.source && target == other.target
                        && targetProcess == other.targetProcess && sourceUsed == other.sourceUsed
                        && targetUsed == other.targetUsed && targetReserved == other.targetReserved;
            }
        }
    }

    static List<QiTransit> dispatchDue(BodyView body, QiAccounts accounts, List<QiTransit> transits,
                                      List<Anatomy.Connection> connections, Idle idle, long atMillis) {
        // 每次新预约马上加入当前候选账本，后续分支只能使用剩余吞吐和目标容量。
        // 在途占用进来时汇总一次；发运只会在列表末尾追加一批，追加后把这一批补记进汇总。
        List<QiTransit> pendingTransits = transits;
        TransitLoad load = TransitLoad.of(accounts, pendingTransits);
        boolean dispatched;
        do {
            // 同一事件内用尽可用批次或吞吐，避免宿主分段调用凭空提前启动额外批次。
            dispatched = false;
            for (Anatomy.Connection connection : connections) {
                Optional<QiTransport.Request> request = plan(accounts, load, connection, idle);
                if (request.isPresent()) {
                    pendingTransits = QiTransport.dispatchPassive(body, accounts, pendingTransits, connection,
                            request.get(), atMillis);
                    load.add(accounts, pendingTransits.getLast());
                    dispatched = true;
                }
            }
        } while (dispatched);
        return pendingTransits;
    }

    private static Optional<QiTransport.Request> plan(QiAccounts accounts, TransitLoad load,
                                                     Anatomy.Connection connection, Idle idle) {
        // 1. 只沿完好的已声明通路扩散；外壁和器官加工原料不进入自然流动账户。
        QiAccounts.Endpoint source = accounts.endpoint(connection.from());
        QiAccounts.Endpoint target = accounts.endpoint(connection.to());
        if (!accounts.available(source) || !accounts.available(target)) {
            return Optional.empty();
        }
        if (idle == null) {
            return plan(accounts, load, connection, source, target);
        }
        var inputs = new Idle.Inputs(accounts.inventory(source), accounts.inventory(target), accounts.process(target),
                load.usedThroughput(source), load.usedThroughput(target), load.reservedVolume(target));
        boolean unchanged = inputs.same(idle.inputs.get(connection));
        if (unchanged && !idle.verify) {
            return Optional.empty();
        }
        Optional<QiTransport.Request> request = plan(accounts, load, connection, source, target);
        if (unchanged && request.isPresent()) {
            throw MeridianErrors.inconsistent(MeridianErrors.Host.TRANSPORT_STAGE_MISMATCH);
        }
        if (request.isEmpty()) {
            idle.inputs.put(connection, inputs);
        }
        return request;
    }

    private static Optional<QiTransport.Request> plan(QiAccounts accounts, TransitLoad load,
                                                     Anatomy.Connection connection, QiAccounts.Endpoint source,
                                                     QiAccounts.Endpoint target) {
        // 带属性的真元留在本经，只有无属性真元随压差流动；属性真元照样占容，计入压差。
        QiInventory sourceQi = accounts.inventory(source);
        QiInventory movableQi = sourceQi.ofAttribute(Qi.QiAttribute.NONE);
        Anatomy.PassiveQiFlow flow = connection.passiveQiFlow();
        QiTransport.DispatchCapacity capacity = QiTransport.availableCapacity(accounts, load,
                new QiTransport.Route(source, target), Map.of());
        double throughputPerSecond = Math.min(flow.throughputPerSecond(), capacity.throughputPerSecond());
        if (throughputPerSecond <= 0 || movableQi.totalQi() < flow.minimumBatchQi()
                || capacity.targetVolume() <= 0) {
            return Optional.empty();
        }

        // 2. 以局部储量占比模拟压差。目标的入向预约已经占容，源的未到货不能拿来发送。
        double sourceFraction = sourceQi.volume() / source.capacity();
        double targetFraction = 1 - capacity.targetVolume() / target.capacity();
        double fractionDifference = sourceFraction - targetFraction;
        if (fractionDifference <= 0) {
            return Optional.empty();
        }
        double smallerCapacity = Math.min(source.capacity(), target.capacity());
        double largerCapacity = Math.max(source.capacity(), target.capacity());
        double equalizingVolume = fractionDifference * smallerCapacity / (1 + smallerCapacity / largerCapacity);
        // 各相态按源经脉里的比例一起搬，气态不会排在游离态后面等前者搬完。
        double cargoVolume = Math.min(equalizingVolume, capacity.targetVolume());
        QiInventory cargo = movableQi.takeProportionally(flow.maximumBatchQi(), cargoVolume);
        if (cargo.totalQi() < flow.minimumBatchQi()) {
            // 有限阈值避免循环图在接近平衡后产生无限小批次；余额完整留在原账户。
            return Optional.empty();
        }

        // 调度只搬运原货物，批次和耗时仍按元计，不在路上改变密度。
        return Optional.of(new QiTransport.Request(connection.id(), cargo, throughputPerSecond));
    }
}
