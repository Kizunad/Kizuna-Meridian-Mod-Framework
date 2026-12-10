package dev.kizuna.meridian.config;

import org.junit.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.Assert.assertEquals;

/** 补键提示的长度：少的全列，多的只列开头并报总数。 */
public final class ConfigLogTest {
    @Test
    public void listsEveryKeyUpToEight() {
        // 正好 8 个时不截。
        assertEquals("k1、k2、k3、k4、k5、k6、k7、k8", ConfigLog.summary(keys(8)));
        assertEquals("k1", ConfigLog.summary(keys(1)));
    }

    @Test
    public void listsFirstEightAndTheTotalBeyondThat() {
        // 报的是总数。
        assertEquals("k1、k2、k3、k4、k5、k6、k7、k8 等 9 个", ConfigLog.summary(keys(9)));
        assertEquals("k1、k2、k3、k4、k5、k6、k7、k8 等 120 个", ConfigLog.summary(keys(120)));
    }

    private static List<String> keys(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> "k" + i).toList();
    }
}
