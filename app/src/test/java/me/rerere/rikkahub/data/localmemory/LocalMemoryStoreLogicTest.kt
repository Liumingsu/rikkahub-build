package me.rerere.rikkahub.data.localmemory

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JUnit 入口：执行 [LocalMemoryChecks] 的全部纯逻辑断言。
 * 不依赖 Android SDK / Robolectric / SQLite（SQLite 相关路径在真机/仪器测试验收，见 handoff）。
 */
class LocalMemoryStoreLogicTest {
    @Test
    fun allLocalMemoryChecksPass() {
        val failures = LocalMemoryChecks.runAll()
        assertTrue(failures.joinToString(separator = "\n"), failures.isEmpty())
    }
}
