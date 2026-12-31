package me.rerere.rikkahub.data.workspace

import kotlin.uuid.Uuid

/** 后台壳任务状态的数据层快照取值。 */
enum class WorkspaceShellTaskStatus {
    RUNNING,
    EXITED,
    KILLED,
}

/**
 * 数据层所需的后台壳任务字段快照。
 *
 * 只保留 workspace_shell / workspace_shell_output / workspace_shell_kill 工具结果实际用到的字段;
 * 字段与稳定 JSON 的对应关系由 WorkspaceTools 的 toJson 负责 (taskId/status/exitCode/logPath)。
 * 这是数据层自有 DTO, 不引用 service 层任务类型。
 */
data class WorkspaceShellTask(
    val id: String,
    val status: WorkspaceShellTaskStatus,
    val exitCode: Int?,
    val logPath: String,
)

/** 一次读取的结果: [output] 为上次读取之后的新输出, 超出上限时跳过了中间的 [skippedBytes] 字节。 */
data class WorkspaceShellOutput(
    val task: WorkspaceShellTask,
    val output: String,
    val skippedBytes: Long,
)

/**
 * 数据层对后台壳任务的窄契约: 启动、读取增量输出、终止。
 *
 * 数据层只使用这三个能力; 任务列表、结束通知、日志末尾读取、按会话或工作区批量终止
 * 仍由 service/UI 层直接使用实现方, 不放进本契约。
 *
 * 实现方需保持原有语义:
 * - 任务按 [conversationId] 归属, 不能读取或终止其他会话的任务;
 * - 每个会话运行中的任务数上限与超限时的错误文本不变;
 * - 未知任务抛出 IllegalArgumentException, 错误文本不变;
 * - [readTaskOutput] 的 [waitMillis] 大于 0 时最多等待这么久让任务结束, 超时照常返回当前输出;
 * - [killTask] 返回终止后的最新任务快照, 被模型终止的任务不发送结束通知。
 */
interface WorkspaceShellTaskGateway {
    /** 启动后台命令并立即返回任务快照。 */
    suspend fun startTask(
        conversationId: Uuid,
        workspaceId: String,
        command: String,
        cwd: String,
    ): WorkspaceShellTask

    /** 读取上次之后的新输出; [waitMillis] 大于 0 时先等待任务结束, 超时后照常返回。 */
    suspend fun readTaskOutput(
        conversationId: Uuid,
        taskId: String,
        waitMillis: Long = 0,
    ): WorkspaceShellOutput

    /** 终止任务及其子进程并返回最新任务快照。 */
    suspend fun killTask(
        conversationId: Uuid,
        taskId: String,
    ): WorkspaceShellTask
}
