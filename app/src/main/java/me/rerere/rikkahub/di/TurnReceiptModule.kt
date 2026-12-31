package me.rerere.rikkahub.di

import me.rerere.rikkahub.data.usage.TurnReceiptRecorder
import me.rerere.rikkahub.data.usage.TurnReceiptStore
import org.koin.dsl.module

/**
 * 回合小票（027）独立依赖模块：只注册小票存储与运行时记录器，不改动已有模块。
 *
 * 接线（由主代理合入 RikkaHubApp.kt）：`modules(appModule, viewModelModule, dataSourceModule, repositoryModule, turnReceiptModule)`。
 * `TurnReceiptStore` 构造会读取该独立 prefs 的映射；首次在后台线程创建（Koin single 懒加载，页面/记录器首次使用时）。
 * 记录器可在生成线程/IO 线程调用（内部 Mutex + Store 内切 IO）。
 * `get()` 解析 Application Context（RikkaHubApp 已通过 `androidContext(this@RikkaHubApp)` 注册，
 * AppModule 中其他 single 同样用 `context = get()`），无需额外 import。
 */
val turnReceiptModule = module {
    single { TurnReceiptStore(context = get()) }
    single { TurnReceiptRecorder(store = get()) }
}
