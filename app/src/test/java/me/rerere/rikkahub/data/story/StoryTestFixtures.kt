package me.rerere.rikkahub.data.story

import org.junit.Assume.assumeTrue
import java.io.File

/** 测试夹具：真实剧本包路径查找 + 最小可用的 classic/manual 内联样例。 */
object StoryTestFixtures {
    /** 把若干动作对象包成标准 DM 输出（只用于测试）。 */
    fun dm(vararg actions: String): String =
        """{"say":"","actions":[${actions.joinToString(",")}]}"""

    private val realBookCandidates: List<String> = listOfNotNull(
        System.getProperty("storybook.real.path"),
        System.getenv("STORY_REAL_BOOK"),
        "G:/小深工作区/剧本杀/_归档/2026-12-17-不能说的秘密/out/books/bunengshuode-mimi/book.json",
    )

    fun realBookFile(): File? = realBookCandidates
        .map { File(it) }
        .firstOrNull { it.isFile }

    /** 找不到真实剧本包时用 Assume 跳过，而不是让整套测试失败。 */
    fun requireRealBookFile(): File {
        val file = realBookFile()
        assumeTrue(
            "未找到真实 book.json（可通过 -Dstorybook.real.path=... 指定），跳过真实剧本包测试",
            file != null,
        )
        return file!!
    }

    fun requireRealBook(): StoryBook = StoryBookLoader.loadBookFile(requireRealBookFile())

    fun classicJson(): String = """
        {
          "version": 2,
          "id": "classic-test",
          "title": "经典测试本",
          "type": "classic",
          "players": 2,
          "meta": {"author": "测试作者", "source": "测试", "tags": ["推理"], "note": "夹具"},
          "guide": [{"page": 1, "text": "主持人流程指引：先读第一幕，再搜证。"}],
          "roles": [
            {
              "id": "r1", "name": "甲", "aliases": ["阿甲"], "brief": "甲的简介",
              "private": "甲的私密设定：其实我是卧底。",
              "book": [
                {"n": 1, "act": "a1", "text": "甲的第一页正文", "private": true},
                {"n": 2, "act": "a2", "text": "甲的第二页正文", "private": true}
              ]
            },
            {
              "id": "r2", "name": "乙", "brief": "乙的简介", "private": "乙的私密设定",
              "book": [{"n": 1, "act": "a1", "text": "乙的第一页正文", "private": true}]
            }
          ],
          "props": [
            {
              "id": "p1", "name": "道具一", "kind": "prop", "pages": 1, "text": "道具总说明",
              "page_texts": [{"n": 1, "text": "道具第一页正文"}],
              "release": {"act": "a1", "to": "all"}
            }
          ],
          "acts": [
            {
              "id": "a1", "title": "第一幕", "order": 1,
              "dm": [{"at": "start", "text": "第一幕旁白"}],
              "actions": [
                {"type": "read", "to": "r1", "pages": [1]},
                {"type": "release", "prop": "p1"},
                {"type": "advance"}
              ]
            },
            {
              "id": "a2", "title": "第二幕", "order": 2,
              "dm": [{"at": "start", "text": "第二幕旁白"}],
              "actions": [{"type": "advance"}]
            }
          ],
          "endings": [
            {"id": "e1", "name": "结局一", "condition": "推理正确", "pages": [{"text": "结局一页正文"}]}
          ],
          "truth": {"pages": [{"text": "真相内容XYZ"}]},
          "clues": [
            {"id": "c1", "title": "线索一", "text": "线索正文", "answer": "线索答案ABC", "act": "a1", "to": "all"}
          ],
          "spots": [
            {"id": "s1", "name": "书房", "act": "a1", "text": "书房描述", "clue": "c1"}
          ],
          "votes": [
            {"id": "v1", "title": "投票一", "question": "谁是凶手", "options": ["甲", "乙"], "act": "a2", "answer": "真正的凶手是甲"}
          ],
          "npcs": [
            {"id": "n1", "name": "管家", "brief": "管家简介", "persona": "恭敬而寡言", "secret": "管家秘密XYZ", "roleId": "r1"}
          ]
        }
    """.trimIndent()

    fun classicBook(): StoryBook = StoryBookLoader.parse(classicJson())

    fun manualJson(): String = """
        {
          "id": "manual-test",
          "title": "极简手册本",
          "type": "manual",
          "players": 1,
          "unknownTopLevelField": "应当被忽略",
          "roles": [
            {"id": "r1", "name": "甲", "book": [{"n": 1, "act": "a1", "text": "甲页一"}]}
          ],
          "props": [{"id": "p1", "name": "道具一"}],
          "acts": [{"id": "a1", "title": "第一幕", "order": 1}]
        }
    """.trimIndent()

    fun manualBook(): StoryBook = StoryBookLoader.parse(manualJson())
}
