package dev.kizuna.meridian.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.CommandReceipt;

/**
 * 只给本包的 {@link BodyCommandHandler} 用：它暂存的身体是自己用存储复核时会调的同一个纯函数、
 * 从同一份事务快照和回执里的同一组输入算出来的，存储可以省掉那次重算。
 * 身份、修订号、回执校验和身体可编码这几道照旧在 {@link BodyTransactionStore.Transaction#stage} 的同一路径里做。
 * 不公开：附属拿到的事务对象只能走 stage，照旧整份复核。
 */
interface ComputedStaging {
    void stageComputed(BodySnapshot next, CommandReceipt receipt);
}
