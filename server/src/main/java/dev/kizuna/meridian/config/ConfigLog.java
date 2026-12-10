package dev.kizuna.meridian.config;

import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * 配置读取的日志出口。游戏里走 slf4j，和其他模组一样进 latest.log；System.Logger 在 Minecraft 下只落到控制台。
 * 纯 JVM 用法（工具、单测）类路径上没有 slf4j 时退回 System.Logger。
 */
final class ConfigLog {
    private static final String NAME = "meridian_config";
    private static final int LISTED_KEYS = 8;
    private static final Sink SINK = sink();

    private ConfigLog() {
    }

    static void filled(String message, List<String> keys) {
        // 缺得多时一行会有上百个键，info 只列开头几个，全量留给 debug。
        SINK.info(message + "：" + summary(keys));
        if (keys.size() > LISTED_KEYS) {
            SINK.debug(message + "，全部 " + keys.size() + " 个：" + String.join("、", keys));
        }
    }

    static String summary(List<String> keys) {
        // N 是总数，不是没列出来的个数。
        if (keys.size() <= LISTED_KEYS) {
            return String.join("、", keys);
        }
        return String.join("、", keys.subList(0, LISTED_KEYS)) + " 等 " + keys.size() + " 个";
    }

    static void warn(String message) {
        // 只用于不挡启动、但运营方该知道的问题；文案已拼好，路径里的花括号不会被当成占位符。
        SINK.warn(message);
    }

    private static Sink sink() {
        // slf4j 的类只在 Slf4jSink 里引用，缺它时在这里一次性退回，后面不再判断。
        try {
            return new Slf4jSink();
        } catch (LinkageError missing) {
            return new SystemSink();
        }
    }

    private interface Sink {
        void debug(String message);

        void info(String message);

        void warn(String message);
    }

    private static final class Slf4jSink implements Sink {
        private final org.slf4j.Logger logger = LoggerFactory.getLogger(NAME);

        @Override
        public void debug(String message) {
            logger.debug(message);
        }

        @Override
        public void info(String message) {
            logger.info(message);
        }

        @Override
        public void warn(String message) {
            logger.warn(message);
        }
    }

    private static final class SystemSink implements Sink {
        private final System.Logger logger = System.getLogger(NAME);

        @Override
        public void debug(String message) {
            logger.log(System.Logger.Level.DEBUG, message);
        }

        @Override
        public void info(String message) {
            logger.log(System.Logger.Level.INFO, message);
        }

        @Override
        public void warn(String message) {
            logger.log(System.Logger.Level.WARNING, message);
        }
    }
}
