package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按身体 ID 记住最近一次转出的快照和消息，供下一次转换沿用没变的部分。
 * 只弱引用快照：身体换了新版本或整具卸载后，旧条目随回收清掉，不会越积越多。
 */
final class EncodedBodies {
    private final Map<String, Held> latest = new ConcurrentHashMap<>();
    private final ReferenceQueue<BodySnapshot> collected = new ReferenceQueue<>();

    /** 取出时快照还在，才算有这一条；用的人持有强引用，中途不会被回收。 */
    record Entry(BodySnapshot body, ProtoWire.Checked checked) {
        BodyMessages.BodySnapshot message() {
            return (BodyMessages.BodySnapshot) checked.message();
        }
    }

    private static final class Held extends WeakReference<BodySnapshot> {
        private final String id;
        private final ProtoWire.Checked checked;

        private Held(BodySnapshot body, ProtoWire.Checked checked, ReferenceQueue<BodySnapshot> collected) {
            super(body, collected);
            id = body.id().value();
            this.checked = checked;
        }
    }

    Entry latest(String id) {
        // 同一个 ID 可能同时有两份身体（客户端预演、测试），使用方按实例核对，拿错只会少复用。
        Held held = latest.get(id);
        BodySnapshot body = held == null ? null : held.get();
        return body == null ? null : new Entry(body, held.checked);
    }

    void remember(BodySnapshot body, ProtoWire.Checked checked) {
        latest.put(body.id().value(), new Held(body, checked, collected));
        // 顺手清掉已回收的；同一个 ID 已换成新条目时不动新的。
        for (var gone = collected.poll(); gone != null; gone = collected.poll()) {
            Held held = (Held) gone;
            latest.remove(held.id, held);
        }
    }
}
