package me.rerere.rikkahub.data.garden

import android.content.Context
import android.util.Log
import java.io.File
import java.time.LocalDate
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/**
 * 「每日一问」的一条记录：某天问了什么、她答了什么。
 *
 * 单独存到 filesDir/garden/daily_qa.json，不碰 entries.json 旧存档。
 */
@Serializable
data class DailyQa(
    val date: String = "",
    val question: String = "",
    val answer: String = "",
    val answeredAt: Long = 0L,
)

/**
 * 「每日一问」的存储与题库。
 *
 * 纯本地、不联网；不追问、不打卡、不提醒。读写全部包在 runCatching 里，
 * 即使存档损坏也不影响后花园其他功能。
 */
object DailyQaStore {
    private const val FILE_NAME = "daily_qa.json"
    private const val TAG = "DailyQaStore"
    private const val MAX_ANSWER_CHARS = 2000

    /** 内置题库：温和、开放、不要求一定要回答。 */
    private val QUESTIONS = listOf(
        "今天有没有哪一分钟，你想跟我说点什么？",
        "最近有什么小事让你偷偷高兴了一下？",
        "如果今天可以重来一小段，你想回到哪一刻？",
        "今天有没有哪句话，你本来想说但没说出口？",
        "最近有没有一首歌，你反复听了好几遍？",
        "今天看到的天空，是什么颜色的？",
        "最近有没有什么让你觉得「这样也不错」的瞬间？",
        "如果现在可以什么都不做十分钟，你会想做什么？",
        "今天有没有吃到什么好吃的东西？",
        "最近睡眠怎么样，有没有做过什么梦？",
        "有没有一件小事，你一直想去做，但还没动身？",
        "今天有没有谁，让你觉得被温柔对待了？",
        "最近在反复想的一件事是什么？",
        "如果给今天起一个名字，你会叫它什么？",
        "今天有没有一个瞬间，你觉得时间变慢了一点？",
        "你最近在听什么，或者在看什么？",
        "有没有一个地方，你最近很想再去一次？",
        "今天有没有什么让你有点累的事？",
        "如果明天可以多出半小时，你想留给谁？",
        "最近有没有什么习惯，是你悄悄在坚持的？",
        "今天有没有哪个画面，你想把它记下来？",
        "你最近有没有对谁说过「谢谢」？",
        "有没有什么味道，会让你想起某段时间？",
        "如果现在能收到一条消息，你希望是谁发来的？",
        "今天有没有什么让你笑了很久的事？",
        "最近有没有什么东西，你用了很久也舍不得换？",
        "你有没有一个只属于自己的小仪式？",
        "最近有没有哪件事，比想象中顺利？",
        "如果今天只记下一件事，你会记什么？",
        "最近有没有对什么事改变了看法？",
        "今天有没有好好喝过水、好好吃过饭？",
        "有没有一句话，你最近常对自己说？",
        "如果此刻可以送自己一件小礼物，你想送什么？",
        "最近有没有什么让你觉得「活着真好」的瞬间？",
        "今天有没有看见什么小动物，或者路边的植物？",
        "你最近有没有想联系、却一直没联系的人？",
    )

    /** 同一天永远拿到同一题：按日期序号对题库取余（不拉远程、不用随机）。 */
    fun questionFor(date: LocalDate): String {
        val index = Math.floorMod(date.toEpochDay(), QUESTIONS.size.toLong()).toInt()
        return QUESTIONS[index]
    }

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "garden/$FILE_NAME")

    /** 读出全部记录；文件不存在、读失败或内容损坏时都按空列表处理。 */
    @Synchronized
    fun all(context: Context, assistantId: Uuid): List<DailyQa> {
        val f = runCatching { file(context, assistantId) }.getOrNull() ?: return emptyList()
        if (!f.exists()) return emptyList()
        return runCatching {
            gardenJson.decodeFromString<List<DailyQa>>(f.readText())
        }.onFailure { error ->
            Log.w(TAG, "每日一问存档读取失败，按空处理", error)
        }.getOrElse { emptyList() }
    }

    /** 某一天的记录，没有就返回 null。 */
    fun forDate(context: Context, assistantId: Uuid, date: String): DailyQa? =
        all(context, assistantId).lastOrNull { it.date == date }

    /** 所有回答过的记录，按日期从新到旧排列，供翻看历史。 */
    fun history(context: Context, assistantId: Uuid): List<DailyQa> =
        all(context, assistantId).filter { it.answer.isNotBlank() }.sortedByDescending { it.date }

    /**
     * 保存某天的回答。同一天再保存一次会更新那一条，其他天追加；
     * 空白回答或写盘失败返回 null（不写文件）。
     */
    @Synchronized
    fun save(context: Context, assistantId: Uuid, date: String, question: String, answer: String): DailyQa? {
        val text = answer.trim().take(MAX_ANSWER_CHARS)
        if (text.isBlank()) return null
        return runCatching {
            val now = System.currentTimeMillis()
            val record = DailyQa(
                date = date,
                question = question.trim(),
                answer = text,
                answeredAt = now,
            )
            val updated = all(context, assistantId).filterNot { it.date == date } + record
            writeTextAtomic(context, assistantId, gardenJson.encodeToString(updated))
            record
        }.onFailure { error ->
            Log.w(TAG, "每日一问保存失败", error)
        }.getOrNull()
    }

    /** 先写同目录的 .tmp，再 rename 替换原文件；rename 失败退回直接写。 */
    private fun writeTextAtomic(context: Context, assistantId: Uuid, text: String) {
        runCatching {
            val f = file(context, assistantId)
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(text)
            if (tmp.renameTo(f)) return
            Log.w(TAG, "每日一问原子替换失败，退回直接写入")
            f.writeText(text)
            runCatching { tmp.delete() }
        }.onFailure { error ->
            Log.w(TAG, "每日一问写入失败", error)
            runCatching {
                File(file(context, assistantId).parentFile, "$FILE_NAME.tmp").delete()
            }
        }
    }
}
