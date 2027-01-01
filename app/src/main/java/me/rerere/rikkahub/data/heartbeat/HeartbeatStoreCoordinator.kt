package me.rerere.rikkahub.data.heartbeat

/**
 * 心跳各 Store 之间唯一的跨 Store 编排点，集中声明并维持单向锁序。
 *
 * 锁序约定（临界区不嵌套）：
 * 1. `HeartbeatLoopStore` 监视器只保护 loop.json 的读-改-写与 cache；
 * 2. `HeartbeatTimelineStore` 监视器只保护 timeline_beats.json 的读-改-写与版本信号；
 * 3. `HeartbeatArchiveStore` 监视器只保护 records.json；
 * 4. 持有任一 Store 监视器时，绝不调用另一个 Store 的 @Synchronized 方法。
 *
 * 因此跨 Store 依赖只有「Loop 写盘完成并释放 Loop 锁 → Timeline.merge」这一个方向；
 * Timeline.snapshot 读取外部 Store 时不持有 Timeline 锁。注入式函数参数使该编排
 * 可在纯 JVM 单测中用 barrier 做并发交错验证。
 */
internal object HeartbeatStoreCoordinator {
    /** Loop 写盘完成后再合并 Timeline；合并失败只交给 onMergeError 记日志，不影响心跳返回。 */
    fun <S> commitLoopThenMerge(
        commitLoop: () -> S,
        mergeTimeline: (S) -> Unit,
        onMergeError: (Throwable) -> Unit = {},
    ): S {
        val next = commitLoop()
        runCatching { mergeTimeline(next) }.onFailure(onMergeError)
        return next
    }

    /** 先在无锁区读取外部 Store，再进入 Timeline 临界区构造快照。 */
    fun <T> snapshotFromInputs(
        readLoopWindow: () -> List<HeartbeatLoopBeat>,
        readLegacy: () -> List<HeartbeatRecord>,
        buildSnapshot: (List<HeartbeatLoopBeat>, List<HeartbeatRecord>) -> T,
    ): T {
        val loopWindow = readLoopWindow()
        val legacy = readLegacy()
        return buildSnapshot(loopWindow, legacy)
    }
}
