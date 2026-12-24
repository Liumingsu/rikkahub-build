package me.rerere.rikkahub.ui.pages.memory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.repository.CloudMemory
import me.rerere.rikkahub.data.repository.CloudMemoryStats
import me.rerere.rikkahub.data.repository.CloudSearchPage
import me.rerere.rikkahub.data.repository.MemoryCloudCache
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import me.rerere.rikkahub.ui.context.LocalNavController
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 小手机网页版记忆库（static/memory.js + static/style.css「记忆库 · 月光紫」）的只读 Compose 移植。
 * 只读：去掉「写一条」、编辑、删除入口；字段（衰减/想起/钉决/高亮/置顶）与来源/状态筛选对齐网页版。
 */

private val BgTop = Color(0xFFF7F3FB)
private val BgBottom = Color(0xFFEFE9F8)
private val Accent = Color(0xFF8B6FCE)
private val AccentDeep = Color(0xFF7A5FC0)
private val AccentInk = Color(0xFF6B53A8)
private val Ink = Color(0xFF2F2742)
private val HeadInk = Color(0xFF3A2F52)
private val Dim = Color(0x997A5FC0)
private val Dim60 = Color(0x997A5FC0)
private val Dim62 = Color(0x9E7A5FC0)
private val Dim70 = Color(0xB37A5FC0)
private val Faint = Color(0x8C7A5FC0)
private val CardBg = Color(0xEBFFFDFF)
private val CardBorder = Color(0x298B6FCE)
private val SoftBorder = Color(0x248B6FCE)
private val ChipBorder = Color(0x388B6FCE)
private val TagBg = Color(0x1A8B6FCE)
private val ChipBg = Color(0x99FFFFFF)
private val LevelBg = Color(0xB8FFFFFF)
private val PillBg = Color(0x99FFFFFF)
private val LevelBodyInk = Color(0xBF463769)
private val LevelCountInk = Color(0xB35A4882)
private val TimelineLine = Color(0x388B6FCE)
private val TimelineDotBorder = Color(0xFFF8F4FD)
private val StatValueInk = Color(0xFF4A3F6B)
private val StatDividerColor = Color(0x248B6FCE)

private val Newlines = Regex("\\n+")

/** 默认筛选（全部）每页条数；具体筛选仍沿用一次拉 120 条 */
private const val PAGE_SIZE = 30
private const val FILTER_PAGE_SIZE = 120
private const val LOAD_MORE_THRESHOLD = 4

/** 一次“加载更多”请求；token 保证失败后重试同一 offset 也会重新触发 LaunchedEffect */
private data class LoadMoreRequest(
    val token: Int,
    val query: String,
    val layer: String?,
    val source: String?,
    val offset: Int,
)

private data class CloudLayer(
    val id: String,
    val name: String,
    val color: Color,
)

private val Layers = listOf(
    CloudLayer("deep", "深层记忆", Color(0xFFD98A5C)),
    CloudLayer("experience", "经历", Color(0xFF4F6B60)),
    CloudLayer("dream", "梦", Color(0xFF6F7F9F)),
    CloudLayer("intimate", "私密记忆", Color(0xFF8D5F5F)),
    CloudLayer("letter", "信件", Color(0xFF5A6B8F)),
    CloudLayer("note", "自我笔记", Color(0xFF5F5F80)),
    CloudLayer("play", "游玩", Color(0xFF7D8F5A)),
)

private fun layerOf(id: String): CloudLayer =
    Layers.firstOrNull { it.id == id } ?: Layers[1]

private fun fmtDay(at: Long): String =
    if (at <= 0L) "—" else SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(at))

/** 详情时间：优先 happened_at（只到日期就只显示日期，带时分就带时分），否则 created_at。 */
private fun fmtWhen(memory: CloudMemory): String {
    val raw = memory.happenedAt.trim()
    if (raw.length >= 10) {
        val date = raw.substring(0, 10).split("-")
        val month = date.getOrNull(1)?.toIntOrNull()
        val day = date.getOrNull(2)?.toIntOrNull()
        if (month != null && day != null) {
            val hm = raw.drop(10).trim().trimStart('T').take(5)
            return if (hm.length == 5 && hm.contains(":")) "${month}月${day}日 $hm" else "${month}月${day}日"
        }
    }
    return fmtDay(memory.at)
}

private fun isAuto(memory: CloudMemory): Boolean = memory.source == "auto" || memory.createdBy == "ai"

private fun sourceLabel(memory: CloudMemory): String = when (memory.source) {
    "jiaren" -> "先生"
    "user", "manual", "self", "me" -> "诉诉"
    else -> "小深"
}

private fun decayText(memory: CloudMemory): String =
    memory.decay?.let { Math.round(it * 100).toString() } ?: "—"

private fun metaText(memory: CloudMemory): String = buildString {
    append("衰减 ")
    append(decayText(memory))
    append(" · 想起 ")
    append(memory.recallCount)
    append(" 次")
    if (memory.protected) append(" · 钉决")
    if (memory.highlight) append(" · 高亮")
}

private fun dayKey(at: Long): String =
    if (at <= 0L) "" else SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(at))

private fun cardBody(content: String): String =
    content.replace("**", "").replace(Newlines, " ").trim()

private fun detailBody(content: String): String = content.replace("**", "")

@Composable
fun MemoryCloudPage() {
    val navController = LocalNavController.current
    val context = LocalContext.current
    val settingsStore = koinInject<SettingsStore>()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var queryInput by rememberSaveable { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var layer by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("") }
    var viewMode by rememberSaveable { mutableStateOf("grid") }
    var items by remember { mutableStateOf<List<CloudMemory>>(emptyList()) }
    var stats by remember { mutableStateOf<CloudMemoryStats?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }

    // 分页与“保留旧数据”的刷新状态，独立于 items / loading / error
    var total by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var moreError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    var loadMoreToken by remember { mutableIntStateOf(0) }
    var loadMoreRequest by remember { mutableStateOf<LoadMoreRequest?>(null) }
    var cacheRestored by remember { mutableStateOf(false) }
    var lastRequestKey by remember { mutableStateOf<String?>(null) }

    var opened by remember { mutableStateOf<CloudMemory?>(null) }
    var continuityOpen by rememberSaveable { mutableStateOf(false) }

    var levelLayer by remember { mutableStateOf<String?>(null) }
    var levelItems by remember { mutableStateOf<List<CloudMemory>>(emptyList()) }
    var levelLoading by remember { mutableStateOf(false) }
    var levelError by remember { mutableStateOf<String?>(null) }
    var levelReloadKey by remember { mutableIntStateOf(0) }

    // 搜索防抖，对齐小手机 memory.js 的 250ms
    LaunchedEffect(queryInput) {
        val next = queryInput.trim()
        if (next != query) {
            delay(250)
            query = next
        }
    }

    // 首次进入且为默认筛选时，先恢复本地缓存：有缓存立刻显示，再由下面的请求后台刷新。
    // 只做一次，不随搜索/层/来源/文字筛选切换反复读缓存。
    LaunchedEffect(Unit) {
        if (query.isBlank() && layer.isBlank() && source.isBlank() && filter.isBlank()) {
            val snapshot = try {
                MemoryCloudCache.load(context)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (snapshot != null && items.isEmpty() && (snapshot.stats != null || snapshot.items.isNotEmpty())) {
                val cachedItems = snapshot.items.distinctBy { it.id }
                snapshot.stats?.let { stats = it }
                items = cachedItems
                total = snapshot.stats?.total ?: cachedItems.size
                hasMore = cachedItems.isNotEmpty() && cachedItems.size < total
                loading = false
                // 缓存先展示时不允许触发分页，等首屏刷新结果回来再启用，避免和刷新请求并发
                refreshing = true
            }
        }
        cacheRestored = true
    }

    // 统计：默认筛选由首屏请求一并刷新并写缓存；其它筛选/重试时单独取。
    LaunchedEffect(reloadKey, cacheRestored) {
        if (!cacheRestored) return@LaunchedEffect
        val handledByList = query.isBlank() && layer.isBlank() && source.isBlank() && filter.isBlank()
        if (handledByList) return@LaunchedEffect
        try {
            stats = MemoryCloudClient.stats()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 统计失败不阻塞列表；标题退化为「记忆」
        }
    }

    val filterActive = filter.isNotBlank()

    // 首屏/筛选列表：默认筛选按 30 条分页；“钉决/高亮/重要 4+/在淡”沿用 120 条一次性拉取（客户端筛选，分页会漏）。
    // key 只放 filterActive 布尔值：具体筛选之间切换不请求云端，只在“全部 ↔ 某个筛选”时重拉。
    LaunchedEffect(query, layer, source, reloadKey, filterActive, cacheRestored) {
        if (!cacheRestored) return@LaunchedEffect
        val requestKey = listOf(query, layer, source, filterActive.toString()).joinToString("\u0001")
        val filtersChanged = lastRequestKey != null && lastRequestKey != requestKey
        lastRequestKey = requestKey

        // 取消可能进行中的加载更多，重置分页状态；不动已有 items（若这次只是重试/后台刷新）
        loadMoreRequest = null
        loadingMore = false
        moreError = null
        refreshing = true
        error = null
        refreshError = null
        if (filtersChanged) {
            items = emptyList()
            total = 0
            hasMore = false
        }
        if (items.isEmpty()) loading = true

        val layerArg = layer.ifBlank { null }
        val sourceArg = source.ifBlank { null }
        try {
            if (!filterActive) {
                val isDefault = query.isBlank() && layer.isBlank() && source.isBlank()
                coroutineScope {
                    val pageDeferred = async {
                        MemoryCloudClient.searchPage(
                            q = query,
                            layer = layerArg,
                            source = sourceArg,
                            k = PAGE_SIZE,
                            offset = 0,
                        )
                    }
                    // 首屏同时取统计；统计失败不影响列表，也不覆盖已有（缓存）统计
                    val statsDeferred = if (isDefault) {
                        async {
                            try {
                                MemoryCloudClient.stats()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    } else {
                        null
                    }
                    val page: CloudSearchPage = pageDeferred.await()
                    val deduped = page.items.distinctBy { it.id }
                    items = deduped
                    total = page.total
                    hasMore = deduped.isNotEmpty() && deduped.size < page.total
                    loading = false
                    refreshing = false
                    val freshStats = statsDeferred?.await()
                    if (freshStats != null) stats = freshStats
                    if (isDefault) {
                        try {
                            MemoryCloudCache.save(context, freshStats ?: stats, deduped.take(PAGE_SIZE))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 缓存写入失败不影响列表展示
                        }
                    }
                }
            } else {
                val loaded: List<CloudMemory> = MemoryCloudClient.search(
                    q = query,
                    layer = layerArg,
                    source = sourceArg,
                    k = FILTER_PAGE_SIZE,
                    offset = 0,
                )
                val deduped = loaded.distinctBy { it.id }
                items = deduped
                total = deduped.size
                hasMore = false
                loading = false
                refreshing = false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loading = false
            refreshing = false
            if (items.isEmpty()) {
                error = e.message ?: "网络错误"
            } else {
                // 已有缓存/列表：不清空，不整页报错，只在内容上方提示
                refreshError = e.message ?: "网络错误"
            }
        }
    }

    // 加载下一页：仅“全部”且分页模式启用；请求挂在独立 LaunchedEffect 上，筛选/查询/重试变化时由上面的 effect 置 null 取消。
    LaunchedEffect(loadMoreRequest) {
        val request = loadMoreRequest ?: return@LaunchedEffect
        loadingMore = true
        moreError = null
        try {
            val page: CloudSearchPage = MemoryCloudClient.searchPage(
                q = request.query,
                layer = request.layer,
                source = request.source,
                k = PAGE_SIZE,
                offset = request.offset,
            )
            val knownIds = items.mapTo(HashSet()) { it.id }
            val appended = page.items.distinctBy { it.id }.filter { it.id !in knownIds }
            val merged = items + appended
            items = merged
            total = page.total
            // 空结果、没有新增（全重复）或已覆盖 total 都停止
            hasMore = page.items.isNotEmpty() && appended.isNotEmpty() && merged.size < page.total
            loadingMore = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            moreError = e.message ?: "网络错误"
            loadingMore = false
        }
    }

    val loadMore: () -> Unit = {
        if (!filterActive && !refreshing && hasMore && !loadingMore) {
            val nextToken = loadMoreToken + 1
            loadMoreToken = nextToken
            loadMoreRequest = LoadMoreRequest(
                token = nextToken,
                query = query,
                layer = layer.ifBlank { null },
                source = source.ifBlank { null },
                offset = items.size,
            )
        }
    }

    val filteredItems = remember(items, filter) {
        when (filter) {
            "pin" -> items.filter { it.protected }
            "hl" -> items.filter { it.highlight }
            "imp" -> items.filter { (it.importance ?: 0) >= 4 }
            "fading" -> items.filter { (it.decay ?: 0.0) < 0.5 }
            else -> items
        }
    }

    LaunchedEffect(levelLayer) {
        if (levelLayer == "" && stats == null) {
            try {
                stats = MemoryCloudClient.stats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 分类页没有统计时数量按 0 展示
            }
        }
    }

    LaunchedEffect(levelLayer, levelReloadKey) {
        val current = levelLayer
        if (current.isNullOrEmpty()) {
            levelItems = emptyList()
            levelLoading = false
            levelError = null
            return@LaunchedEffect
        }
        levelLoading = true
        levelError = null
        try {
            levelItems = MemoryCloudClient.search(q = "", layer = current, k = 200, offset = 0)
            levelLoading = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            levelError = e.message ?: "网络错误"
            levelLoading = false
        }
    }

    BackHandler(enabled = opened != null || levelLayer != null || continuityOpen) {
        when {
            continuityOpen -> continuityOpen = false
            opened != null -> opened = null
            levelLayer == "" -> levelLayer = null
            levelLayer != null -> levelLayer = ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, BgBottom)))
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        val detail = opened
        val level = levelLayer
        when {
            continuityOpen -> MemoryContinuityScreen(
                onBack = { continuityOpen = false },
            )

            detail != null -> MemoryDetail(
                memory = detail,
                onBack = { opened = null },
            )

            level != null -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HeadBack {
                            levelLayer = if (level.isEmpty()) null else ""
                        }
                        Text(
                            text = if (level.isEmpty()) "记忆" else layerOf(level).name,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 6.dp),
                            fontSize = 16.sp,
                            fontFamily = FontFamily.Serif,
                            color = HeadInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.width(36.dp))
                    }
                    when {
                        level.isEmpty() -> LevelHome(
                            stats = stats,
                            onPick = { levelLayer = it },
                        )

                        levelError != null -> LevelErrorNotice(
                            onRetry = { levelReloadKey += 1 },
                        )

                        levelLoading -> LevelNotice(text = "读取中…", top = 20.dp)

                        levelItems.isEmpty() -> LevelNotice(text = "这一类还是空的", top = 24.dp)

                        else -> LevelCards(
                            items = levelItems,
                            onOpen = { opened = it },
                        )
                    }
                }
            }

            else -> {
                val title = when {
                    layer.isNotBlank() -> layerOf(layer).name
                    stats != null -> "记忆 · ${stats!!.total} 条"
                    else -> "记忆"
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HeadBack { navController.popBackStack() }
                        Text(
                            text = title,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 6.dp),
                            fontSize = 16.sp,
                            fontFamily = FontFamily.Serif,
                            color = HeadInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "分类",
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { levelLayer = "" }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            fontSize = 12.5.sp,
                            color = AccentDeep,
                        )
                    }
                    CloudMemorySwitchRow(
                        checked = settings.cloudMemoryEnabled,
                        onCheckedChange = { checked ->
                            scope.launch {
                                settingsStore.update { it.copy(cloudMemoryEnabled = checked) }
                            }
                        },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .height(44.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MemorySearchField(
                            value = queryInput,
                            onValueChange = { queryInput = it },
                            modifier = Modifier.weight(1f),
                        )
                        ViewToggleButton(
                            symbol = when (viewMode) {
                                "grid" -> "▦"
                                "list" -> "▤"
                                else -> "≡"
                            },
                            onClick = {
                                viewMode = when (viewMode) {
                                    "grid" -> "list"
                                    "list" -> "timeline"
                                    else -> "grid"
                                }
                            },
                            modifier = Modifier.fillMaxHeight(),
                        )
                    }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "all") {
                            LayerChip(
                                name = "全部",
                                count = stats?.total,
                                dotColor = null,
                                selected = !continuityOpen && layer.isEmpty(),
                                onClick = {
                                    continuityOpen = false
                                    layer = ""
                                },
                            )
                        }
                        listItems(Layers, key = { it.id }) { info ->
                            LayerChip(
                                name = info.name,
                                count = stats?.layers?.get(info.id),
                                dotColor = info.color,
                                selected = !continuityOpen && layer == info.id,
                                onClick = {
                                    continuityOpen = false
                                    layer = info.id
                                },
                            )
                        }
                        item(key = "continuity") {
                            LayerChip(
                                name = "连续记忆",
                                count = null,
                                dotColor = Accent,
                                selected = continuityOpen,
                                onClick = { continuityOpen = true },
                            )
                        }
                    }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "src-all") {
                            LayerChip(
                                name = "全部",
                                count = null,
                                dotColor = null,
                                selected = source.isEmpty(),
                                onClick = { source = "" },
                            )
                        }
                        item(key = "src-shen") {
                            LayerChip(
                                name = "小深",
                                count = null,
                                dotColor = null,
                                selected = source == "shen",
                                onClick = { source = "shen" },
                            )
                        }
                        item(key = "src-jiaren") {
                            LayerChip(
                                name = "先生",
                                count = null,
                                dotColor = null,
                                selected = source == "jiaren",
                                onClick = { source = "jiaren" },
                            )
                        }
                    }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listItems(
                            listOf(
                                "" to "全部",
                                "pin" to "钉决",
                                "hl" to "高亮",
                                "imp" to "重要 4+",
                                "fading" to "在淡",
                            ),
                            key = { it.first },
                        ) { (value, label) ->
                            LayerChip(
                                name = label,
                                count = null,
                                dotColor = null,
                                selected = filter == value,
                                onClick = { filter = value },
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        when {
                            error != null && items.isEmpty() -> ErrorNotice(
                                detail = error,
                                onRetry = { reloadKey += 1 },
                            )

                            loading && items.isEmpty() -> Notice(text = "读取中…")

                            else -> Column(modifier = Modifier.fillMaxSize()) {
                                // 已有缓存/列表时刷新失败：保留内容，只给一条轻量提示
                                if (refreshError != null && items.isNotEmpty()) {
                                    RefreshFailedBar(onRetry = { reloadKey += 1 })
                                }
                                // 列表区用 weight 吃掉剩余高度，保证提示条与内容不重叠
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                ) {
                                    if (filteredItems.isEmpty()) {
                                        Notice(
                                            text = when {
                                                query.isNotBlank() -> "没有搜到相关的记忆"
                                                filter.isNotBlank() || source.isNotBlank() -> "没有符合条件的记忆"
                                                else -> "这里还空着。\n聊几轮，她会自己记下来。"
                                            }
                                        )
                                    } else {
                                        key(query, layer, source, filter, viewMode) {
                                            val paginated = filter.isBlank() && !refreshing
                                            when (viewMode) {
                                                "grid" -> MemoryGrid(
                                                    items = filteredItems,
                                                    onOpen = { opened = it },
                                                    paginated = paginated,
                                                    hasMore = hasMore,
                                                    loadingMore = loadingMore,
                                                    moreError = moreError,
                                                    onLoadMore = loadMore,
                                                )

                                                "timeline" -> MemoryTimeline(
                                                    items = filteredItems,
                                                    onOpen = { opened = it },
                                                    paginated = paginated,
                                                    hasMore = hasMore,
                                                    loadingMore = loadingMore,
                                                    moreError = moreError,
                                                    onLoadMore = loadMore,
                                                )

                                                else -> MemoryList(
                                                    items = filteredItems,
                                                    onOpen = { opened = it },
                                                    paginated = paginated,
                                                    hasMore = hasMore,
                                                    loadingMore = loadingMore,
                                                    moreError = moreError,
                                                    onLoadMore = loadMore,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudMemorySwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(CardBg)
            .border(1.dp, CardBorder, shape)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "聊天使用云端记忆",
                fontSize = 14.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Medium,
                color = HeadInk,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "关闭后聊天不再查小手机记忆库",
                fontSize = 11.5.sp,
                color = Dim70,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Accent,
                checkedBorderColor = Accent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = ChipBg,
                uncheckedBorderColor = ChipBorder,
            ),
        )
    }
}

@Composable
private fun HeadBack(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = HugeIcons.ArrowLeft01,
            contentDescription = "返回",
            tint = HeadInk,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun MemorySearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxHeight()
            .clip(shape)
            .background(Color(0xD9FFFFFF))
            .border(1.dp, CardBorder, shape)
            .padding(horizontal = 15.dp, vertical = 11.dp),
        singleLine = true,
        textStyle = TextStyle(fontSize = 14.sp, color = Ink),
        cursorBrush = SolidColor(Accent),
        decorationBox = { innerTextField ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(text = "搜一条记忆…", fontSize = 14.sp, color = Dim)
                }
                innerTextField()
            }
        },
    )
}

@Composable
private fun ViewToggleButton(
    symbol: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .width(36.dp)
            .clip(shape)
            .background(Color(0xB3FFFFFF))
            .border(1.dp, ChipBorder, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = symbol, fontSize = 15.sp, color = AccentDeep)
    }
}

@Composable
private fun LayerChip(
    name: String,
    count: Int?,
    dotColor: Color?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Accent else ChipBg)
            .border(1.dp, if (selected) Color.Transparent else CardBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = name,
            fontSize = 12.5.sp,
            color = if (selected) Color.White else Ink,
        )
        if (count != null) {
            Text(
                text = count.toString(),
                modifier = Modifier.padding(start = 5.dp),
                fontSize = 11.sp,
                color = (if (selected) Color.White else Ink).copy(alpha = 0.65f),
            )
        }
    }
}

@Composable
private fun Notice(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 44.dp),
        color = Dim,
        fontSize = 13.sp,
        lineHeight = 24.7.sp,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun LevelNotice(text: String, top: androidx.compose.ui.unit.Dp) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = top),
        color = Dim,
        fontSize = 13.sp,
    )
}

@Composable
private fun LevelErrorNotice(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 20.dp),
    ) {
        Text(text = "读不到", color = Dim, fontSize = 13.sp)
        Text(
            text = "重试",
            modifier = Modifier
                .padding(top = 8.dp)
                .clickable(onClick = onRetry),
            fontSize = 12.sp,
            color = AccentDeep,
        )
    }
}

@Composable
private fun ErrorNotice(detail: String?, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "读取失败，可能是口令过期，重新登录一下",
            color = Dim,
            fontSize = 13.sp,
            lineHeight = 24.7.sp,
            textAlign = TextAlign.Center,
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = "原因：$detail",
                modifier = Modifier.padding(top = 4.dp),
                color = Faint,
                fontSize = 10.5.sp,
                textAlign = TextAlign.Center,
            )
        }
        Text(
            text = "重试",
            modifier = Modifier
                .padding(top = 10.dp)
                .clip(RoundedCornerShape(50))
                .background(TagBg)
                .clickable(onClick = onRetry)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            fontSize = 12.5.sp,
            color = AccentDeep,
        )
    }
}

/** 已有缓存/列表时刷新失败的轻量提示：保留原内容，点此重试 */
@Composable
private fun RefreshFailedBar(onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(50))
            .background(TagBg)
            .clickable(onClick = onRetry)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "更新失败，显示的是上次内容 · 重试",
            fontSize = 11.5.sp,
            color = AccentDeep,
        )
    }
}

/** 列表底部的加载更多状态：加载中 / 没有更多了 / 失败可点重试 */
@Composable
private fun LoadMoreFooter(
    loadingMore: Boolean,
    hasMore: Boolean,
    error: String?,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            error != null -> Text(
                text = "加载失败，点此重试",
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(TagBg)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                fontSize = 12.sp,
                color = AccentDeep,
            )

            loadingMore -> Text(
                text = "加载中…",
                fontSize = 12.sp,
                color = Dim,
            )

            !hasMore -> Text(
                text = "没有更多了",
                fontSize = 12.sp,
                color = Dim62,
            )
        }
    }
}

/** 滚到接近底部时触发加载下一页；失败后不自动重试（等用户点底部重试） */
@Composable
private fun LoadMoreEffect(
    nearEnd: Boolean,
    enabled: Boolean,
    hasMore: Boolean,
    loadingMore: Boolean,
    moreError: String?,
    onLoadMore: () -> Unit,
) {
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(nearEnd, enabled, hasMore, loadingMore, moreError) {
        if (nearEnd && enabled && hasMore && !loadingMore && moreError == null) {
            currentOnLoadMore()
        }
    }
}

@Composable
private fun MemoryGrid(
    items: List<CloudMemory>,
    onOpen: (CloudMemory) -> Unit,
    paginated: Boolean,
    hasMore: Boolean,
    loadingMore: Boolean,
    moreError: String?,
    onLoadMore: () -> Unit,
) {
    val gridState = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - LOAD_MORE_THRESHOLD
        }
    }
    LoadMoreEffect(
        nearEnd = nearEnd,
        enabled = paginated,
        hasMore = hasMore,
        loadingMore = loadingMore,
        moreError = moreError,
        onLoadMore = onLoadMore,
    )
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        gridItems(items, key = { it.id }) { memory ->
            MemoryCardItem(
                memory = memory,
                grid = true,
                onClick = { onOpen(memory) },
            )
        }
        if (paginated && (loadingMore || moreError != null || !hasMore)) {
            item(key = "load-more-footer", span = { GridItemSpan(maxLineSpan) }) {
                LoadMoreFooter(
                    loadingMore = loadingMore,
                    hasMore = hasMore,
                    error = moreError,
                    onRetry = onLoadMore,
                )
            }
        }
    }
}

@Composable
private fun MemoryList(
    items: List<CloudMemory>,
    onOpen: (CloudMemory) -> Unit,
    paginated: Boolean,
    hasMore: Boolean,
    loadingMore: Boolean,
    moreError: String?,
    onLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - LOAD_MORE_THRESHOLD
        }
    }
    LoadMoreEffect(
        nearEnd = nearEnd,
        enabled = paginated,
        hasMore = hasMore,
        loadingMore = loadingMore,
        moreError = moreError,
        onLoadMore = onLoadMore,
    )
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        listItems(items, key = { it.id }) { memory ->
            MemoryCardItem(
                memory = memory,
                grid = false,
                onClick = { onOpen(memory) },
            )
        }
        if (paginated && (loadingMore || moreError != null || !hasMore)) {
            item(key = "load-more-footer") {
                LoadMoreFooter(
                    loadingMore = loadingMore,
                    hasMore = hasMore,
                    error = moreError,
                    onRetry = onLoadMore,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryCardItem(
    memory: CloudMemory,
    grid: Boolean,
    onClick: () -> Unit,
) {
    val layer = layerOf(memory.layer)
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(CardBg)
            .border(1.dp, CardBorder, shape)
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (grid) 12.dp else 15.dp,
                vertical = if (grid) 12.dp else 13.dp,
            )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(layer.color)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = buildString {
                    append(layer.name)
                    append(" · ")
                    append(fmtDay(memory.at))
                    if (memory.source == "auto") append(" · 自动")
                    if (memory.pinned) append(" · 置顶")
                    if (memory.foreign) append(" · 祂的笔记")
                },
                modifier = Modifier.weight(1f),
                fontSize = 11.sp,
                color = Dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = memory.title.ifBlank { "（无标题）" },
            modifier = Modifier.padding(top = 7.dp, bottom = 4.dp),
            fontSize = if (grid) 14.sp else 14.5.sp,
            lineHeight = if (grid) 18.9.sp else 20.3.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Serif,
            color = Ink,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (memory.summary.isNotBlank()) {
            Text(
                text = memory.summary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 4.dp),
                fontSize = if (grid) 10.5.sp else 11.5.sp,
                lineHeight = if (grid) 15.75.sp else 17.25.sp,
                color = AccentDeep.copy(alpha = 0.75f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (memory.content.isNotBlank()) {
            Text(
                text = cardBody(memory.content),
                modifier = Modifier.fillMaxWidth(),
                fontSize = if (grid) 11.5.sp else 12.5.sp,
                lineHeight = if (grid) 18.4.sp else 20.sp,
                color = Dim,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!grid && memory.tags.isNotEmpty()) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                memory.tags.forEach { tag -> McTag(tag) }
            }
        }
        Text(
            text = metaText(memory),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            fontSize = 10.5.sp,
            color = Dim62,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun McTag(tag: String) {
    Text(
        text = tag,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(TagBg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        fontSize = 10.5.sp,
        color = AccentDeep,
    )
}

@Composable
private fun MemoryTimeline(
    items: List<CloudMemory>,
    onOpen: (CloudMemory) -> Unit,
    paginated: Boolean,
    hasMore: Boolean,
    loadingMore: Boolean,
    moreError: String?,
    onLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - LOAD_MORE_THRESHOLD
        }
    }
    val days = remember(items) {
        items
            .groupBy { dayKey(it.at) }
            .entries
            .sortedByDescending { it.key }
            .map { entry -> entry.key to entry.value.sortedByDescending { it.at } }
    }
    if (days.isEmpty()) {
        Notice(text = "这段时间没有记忆")
        return
    }
    LoadMoreEffect(
        nearEnd = nearEnd,
        enabled = paginated,
        hasMore = hasMore,
        loadingMore = loadingMore,
        moreError = moreError,
        onLoadMore = onLoadMore,
    )
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 20.dp),
    ) {
        days.forEach { (day, dayItems) ->
            item(key = "day-$day") {
                TimelineHead(dayKey = day, count = dayItems.size)
            }
            listItems(dayItems, key = { it.id }) { memory ->
                TimelineRow(
                    memory = memory,
                    onClick = { onOpen(memory) },
                )
            }
        }
        if (paginated && (loadingMore || moreError != null || !hasMore)) {
            item(key = "timeline-load-more-footer") {
                LoadMoreFooter(
                    loadingMore = loadingMore,
                    hasMore = hasMore,
                    error = moreError,
                    onRetry = onLoadMore,
                )
            }
        }
    }
}

@Composable
private fun TimelineHead(dayKey: String, count: Int) {
    val parts = dayKey.split("-")
    val dateText = if (parts.size == 3) {
        val month = parts[1].toIntOrNull() ?: 0
        val day = parts[2].toIntOrNull() ?: 0
        "$month 月 $day 日"
    } else {
        "未知日期"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = dateText,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF5B448F),
            letterSpacing = 0.5.sp,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = "$count 条",
            modifier = Modifier.padding(bottom = 1.dp),
            fontSize = 10.5.sp,
            color = Dim,
        )
    }
}

@Composable
private fun TimelineRow(
    memory: CloudMemory,
    onClick: () -> Unit,
) {
    val layer = layerOf(memory.layer)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .width(18.dp)
                .fillMaxHeight()
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = 5.dp)
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(TimelineLine)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = 1.dp, y = 16.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(layer.color)
                    .border(2.dp, TimelineDotBorder, CircleShape)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp, end = 10.dp, top = 9.dp, bottom = 9.dp)
        ) {
            Text(
                text = memory.title.ifBlank { "（无标题）" },
                fontSize = 13.5.sp,
                lineHeight = 18.2.sp,
                color = HeadInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(layer.name)
                    append(" · 衰减 ")
                    append(decayText(memory))
                    if (memory.protected) append(" · 钉决")
                    if (memory.foreign) append(" · 祂的笔记")
                },
                modifier = Modifier.padding(top = 3.dp),
                fontSize = 10.5.sp,
                color = Dim,
            )
        }
    }
}

@Composable
private fun LevelHome(
    stats: CloudMemoryStats?,
    onPick: (String) -> Unit,
) {
    val byLayer = stats?.layers ?: emptyMap()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        listItems(Layers, key = { it.id }) { info ->
            val shape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(LevelBg)
                    .border(1.dp, SoftBorder, shape)
                    .clickable { onPick(info.id) }
                    .padding(13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(info.color)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = info.name,
                    modifier = Modifier.weight(1f),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = HeadInk,
                )
                Text(
                    text = (byLayer[info.id] ?: 0).toString(),
                    fontSize = 13.sp,
                    color = LevelCountInk,
                )
            }
        }
    }
}

@Composable
private fun LevelCards(
    items: List<CloudMemory>,
    onOpen: (CloudMemory) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        listItems(items, key = { it.id }) { memory ->
            LevelCard(
                memory = memory,
                onClick = { onOpen(memory) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LevelCard(
    memory: CloudMemory,
    onClick: () -> Unit,
) {
    val layer = layerOf(memory.layer)
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LevelBg)
            .border(1.dp, SoftBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = memory.title.ifBlank { "没写标题" },
                modifier = Modifier.weight(1f),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(layer.color)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = "${layer.name} · ${fmtDay(memory.at)}",
                fontSize = 10.sp,
                color = Dim62,
                maxLines = 1,
            )
        }
        Text(
            text = memory.content.replace('\n', ' ').trim(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 7.dp),
            fontSize = 12.sp,
            lineHeight = 19.2.sp,
            color = LevelBodyInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (memory.tags.isNotEmpty()) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                memory.tags.take(3).forEach { tag -> LvTag(tag) }
            }
        }
        Text(
            text = metaText(memory),
            modifier = Modifier.padding(top = 6.dp),
            fontSize = 10.sp,
            color = Dim62,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LvTag(tag: String) {
    Text(
        text = tag,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(TagBg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        fontSize = 10.sp,
        color = AccentInk,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryDetail(
    memory: CloudMemory,
    onBack: () -> Unit,
) {
    val layer = layerOf(memory.layer)
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeadBack(onClick = onBack)
            Spacer(Modifier.width(10.dp))
            Text(
                text = fmtWhen(memory),
                modifier = Modifier.weight(1f),
                fontSize = 11.sp,
                color = Dim70,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = layer.name,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(PillBg)
                    .border(1.dp, layer.color.copy(alpha = 0.33f), RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                fontSize = 10.5.sp,
                color = layer.color,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp)
        ) {
            Text(
                text = memory.title.ifBlank { "（无标题）" },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                textAlign = TextAlign.Center,
                fontFamily = FontFamily.Serif,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 28.5.sp,
                color = Ink,
            )
            if (memory.tags.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    memory.tags.forEach { tag -> MdTag(tag) }
                }
            }
            Text(
                text = detailBody(memory.content),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp),
                fontSize = 14.sp,
                lineHeight = 26.6.sp,
                color = Ink,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = buildString {
                        append("写入 ")
                        append(fmtDay(memory.at))
                        append(if (isAuto(memory)) " · 自动整理" else " · 手动写下")
                        if (memory.foreign) append(" · 祂的笔记")
                    },
                    modifier = Modifier.weight(1f),
                    fontSize = 10.5.sp,
                    color = Dim62,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "${sourceLabel(memory)} · 重要度 ${memory.importance?.toString() ?: "—"}",
                    fontSize = 10.5.sp,
                    color = Dim62,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(LevelBg)
                    .border(1.dp, SoftBorder, RoundedCornerShape(16.dp))
                    .padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatCell(
                    value = decayText(memory),
                    label = "衰减",
                    modifier = Modifier.weight(1f),
                )
                StatDivider()
                StatCell(
                    value = memory.recallCount.toString(),
                    label = "想起",
                    modifier = Modifier.weight(1f),
                )
                StatDivider()
                StatCell(
                    value = memory.importance?.toString() ?: "—",
                    label = "重要度",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MdTag(tag: String) {
    Text(
        text = tag,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(TagBg)
            .padding(horizontal = 9.dp, vertical = 2.dp),
        fontSize = 10.sp,
        color = AccentInk,
    )
}

@Composable
private fun StatCell(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            fontSize = 20.sp,
            fontWeight = FontWeight.Medium,
            color = StatValueInk,
        )
        Text(
            text = label,
            modifier = Modifier.padding(top = 3.dp),
            fontSize = 10.sp,
            color = Dim62,
        )
    }
}

@Composable
private fun StatDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(36.dp)
            .background(StatDividerColor)
    )
}
