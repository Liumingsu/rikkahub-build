package me.rerere.rikkahub.data.astro

import java.time.LocalDate

/** 一个星座：id 用于存档与模型请求，name 用于界面显示，startMonth/startDay 是它的起始日。 */
data class AstroZodiac(
    val id: String,
    val name: String,
    val startMonth: Int,
    val startDay: Int,
)

/** 十二星座，按一年里的起始日排序。起始日当天及之后出生属于该星座。 */
object AstroZodiacs {
    val ALL: List<AstroZodiac> = listOf(
        AstroZodiac("aquarius", "水瓶座", 1, 20),
        AstroZodiac("pisces", "双鱼座", 2, 19),
        AstroZodiac("aries", "白羊座", 3, 21),
        AstroZodiac("taurus", "金牛座", 4, 20),
        AstroZodiac("gemini", "双子座", 5, 21),
        AstroZodiac("cancer", "巨蟹座", 6, 22),
        AstroZodiac("leo", "狮子座", 7, 23),
        AstroZodiac("virgo", "处女座", 8, 23),
        AstroZodiac("libra", "天秤座", 9, 23),
        AstroZodiac("scorpio", "天蝎座", 10, 24),
        AstroZodiac("sagittarius", "射手座", 11, 23),
        AstroZodiac("capricorn", "摩羯座", 12, 22),
    )

    /** 按 id 找星座；找不到返回 null。 */
    fun find(id: String): AstroZodiac? = ALL.firstOrNull { it.id == id }

    /**
     * 按生日算星座。1 月 1 日到 1 月 19 日是摩羯座（跨年），
     * 其余取「起始日不晚于生日」的最后一个星座。
     */
    fun ofBirthday(birthday: LocalDate): AstroZodiac {
        val md = birthday.monthValue * 100 + birthday.dayOfMonth
        var result = ALL.last() // 摩羯座，覆盖 1 月 1 日到 1 月 19 日
        for (zodiac in ALL) {
            if (md >= zodiac.startMonth * 100 + zodiac.startDay) {
                result = zodiac
            } else {
                break
            }
        }
        return result
    }
}

/** 手动选的星座优先；没选就用生日推；都没有返回 null（页面按通用处理）。 */
fun AstroProfile.effectiveZodiac(): AstroZodiac? {
    val manual = zodiacId.takeIf { it.isNotBlank() }?.let { AstroZodiacs.find(it) }
    if (manual != null) return manual
    val birthdayDate = birthday.takeIf { it.isNotBlank() }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    return birthdayDate?.let { AstroZodiacs.ofBirthday(it) }
}

/** 运势存档里用来对齐「今天这份是给谁的」：星座 id 或空串。 */
val AstroProfile.zodiacKey: String
    get() = effectiveZodiac()?.id.orEmpty()

/** 界面显示用的星座名；没设置时显示「通用」。 */
val AstroProfile.zodiacDisplayName: String
    get() = effectiveZodiac()?.name ?: "通用"
