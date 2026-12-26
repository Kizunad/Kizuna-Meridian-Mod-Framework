package dev.kizuna.meridian.protocol;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.BodyTimeAdvancement;
import dev.kizuna.meridian.core.DefinitionId;
import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.TimeCursor;
import org.junit.Test;

import java.util.Random;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 同一具身体前后两次转消息时沿用没变的部分（12-26）：沿用的必须真是没变的，结果和从头转一样。 */
public class EncodedBodyReuseTest {
    private static final String VERIFY = "meridian.dedup.verify";
    private static final String ID_ALPHABET = "az09_.-:/A é";
    private static final int RANDOM_IDS = 20_000;

    @Test
    public void unchangedPartsKeepTheirMessagesAndTheWholeEqualsAFreshEncoding() {
        // 只推进时间：构型和部位沿用同一个消息对象；疲劳在恢复的组织必须是新的。
        BodySnapshot before = CapabilityModifiersTest.recoveringBody();
        var first = BodyProtobuf.toMessage(before);
        BodySnapshot after = advance(before, 1_000);
        var second = BodyProtobuf.toMessage(after);
        assertSame(first.getStructure(), second.getStructure());
        assertSame(first.getPartStates(0), second.getPartStates(0));
        assertNotSame(first.getTissueStates(0), second.getTissueStates(0));
        assertTrue(second.getTissueStates(0).getFatigue() < first.getTissueStates(0).getFatigue());

        // 编成字节再解开的身体和谁都不共享实例，从头转出来的消息必须逐字段相同。
        BodySnapshot restored = BodyProtobuf.decodeSnapshot(second.toByteArray());
        assertNotSame(after, restored);
        assertEquals(after, restored);
        assertEquals(second, BodyProtobuf.toMessage(restored));
    }

    @Test
    public void readingBackAnEncodedBodyReturnsItUnlessVerifying() {
        String saved = System.getProperty(VERIFY);
        try {
            BodySnapshot body = CapabilityModifiersTest.recoveringBody();
            var message = BodyProtobuf.toMessage(body);
            System.setProperty(VERIFY, "false");
            assertSame(body, BodyProtobuf.fromMessage(message));
            // 改过一个字段的消息不是转出来的那份，照常重建并拒绝越界的值。
            var broken = message.toBuilder();
            broken.getPartStatesBuilder(0).setHp(message.getStructure().getParts(0).getMaxHp() * 2);
            assertThrows(IllegalArgumentException.class, () -> BodyProtobuf.fromMessage(broken.build()));
            System.setProperty(VERIFY, "true");
            assertNotSame(body, BodyProtobuf.fromMessage(message));
            assertEquals(body, BodyProtobuf.fromMessage(message));
        } finally {
            if (saved == null) {
                System.clearProperty(VERIFY);
            } else {
                System.setProperty(VERIFY, saved);
            }
        }
    }

    @Test
    public void reusedChildrenStillCountAndNewChildrenAreStillChecked() {
        // 沿用上一份时，每个直属子消息占的字段值数和从头校验一样；新换上的坏子消息照样拒绝。
        var message = BodyProtobuf.toMessage(CapabilityModifiersTest.recoveringBody());
        var full = ProtoWire.validateAfter(message, null);
        var next = message.toBuilder().setRevision(message.getRevision() + 1).build();
        assertEquals(ProtoWire.validateAfter(next, null), ProtoWire.validateAfter(next, full));
        var broken = message.toBuilder();
        broken.getTissueStatesBuilder(0).setFatigue(Double.NaN);
        assertThrows(IllegalArgumentException.class, () -> ProtoWire.validateAfter(broken.build(), full));
    }

    @Test
    public void handWrittenIdChecksAcceptExactlyWhatThePatternsAccepted() {
        // 原来的两条正则当标准答案，拿随机串逐条对。
        var contentId = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
        var localId = Pattern.compile("[a-z0-9_.-]+");
        var random = new Random(1226);
        for (int index = 0; index < RANDOM_IDS; index++) {
            var text = new StringBuilder();
            for (int length = random.nextInt(8); length > 0; length--) {
                text.append(ID_ALPHABET.charAt(random.nextInt(ID_ALPHABET.length())));
            }
            String id = text.toString();
            assertEquals(id, contentId.matcher(id).matches(), accepted(id, value -> new DefinitionId(value) != null));
            assertEquals(id, localId.matcher(id).matches(), accepted(id, value -> new Anatomy.PortId(value) != null));
        }
    }

    private static boolean accepted(String id, Predicate<String> create) {
        try {
            return create.test(id);
        } catch (IllegalArgumentException rejected) {
            return false;
        }
    }

    private static BodySnapshot advance(BodySnapshot body, long millis) {
        TimeCursor start = body.settledAt();
        var target = new TimeCursor(start.domain(), start.epoch(), start.elapsedMillis() + millis);
        return BodyTimeAdvancement.apply(body, new BodyTimeAdvancement.Plan(target, 0,
                BodyTimeAdvancement.Mode.ACTIVE)).body();
    }
}
