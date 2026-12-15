package dev.kizuna.meridian.protocol;

import com.google.protobuf.Any;
import com.google.protobuf.DoubleValue;
import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.OrganTraits;
import dev.kizuna.meridian.core.TissueTraits;

/** 测试用特质：进度里存一个倍率，同时作用于组织力量和器官的摄入、吞吐、恢复、耐力。 */
public final class SampleTraits {
    public static final String KEY = "sample:traits";

    private SampleTraits() {
        // 只放两个服务实现。
    }

    static double factor(Any progress) {
        // 测试进度类型固定，读不出来就是测试写错了。
        try {
            return progress.unpack(DoubleValue.class).getValue();
        } catch (InvalidProtocolBufferException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    public static final class Tissue implements TissueTraits {
        @Override
        public String progressKey() {
            return KEY;
        }

        @Override
        public Factors factors(Any progress, Anatomy.TissueDefinition tissue) {
            // 只改力量，耐力和爆发保持原样，方便断言新维度独立生效。
            return new Factors(1, 1, factor(progress));
        }
    }

    public static final class Organ implements OrganTraits {
        @Override
        public String progressKey() {
            return KEY;
        }

        @Override
        public Factors factors(Any progress, Anatomy.OrganDefinition organ) {
            // 四项同一倍率。
            double value = factor(progress);
            return new Factors(value, value, value, value);
        }
    }
}
