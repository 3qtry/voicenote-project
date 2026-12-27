package com.example.voicenote.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SummaryTextProcessorTest {

    @Test
    fun prepareTranscriptForSummary_stripsTimestampsAndNormalizesSpacing() {
        val raw = """
            [00:00] Добрый день, сегодня разберём архитектуру Transformer.

            [00:24] Механизм Self-Attention позволяет учитывать контекст.



            [1:05:12] На этом лекция завершена.
        """.trimIndent()

        val cleaned = SummaryTextProcessor.prepareTranscriptForSummary(raw)

        assertFalse(cleaned.contains("[00:00]"))
        assertFalse(cleaned.contains("[00:24]"))
        assertFalse(cleaned.contains("[1:05:12]"))
        assertTrue(cleaned.contains("Добрый день, сегодня разберём архитектуру Transformer."))
        assertTrue(cleaned.contains("Механизм Self-Attention позволяет учитывать контекст."))
        assertTrue(cleaned.contains("На этом лекция завершена."))
        assertFalse(cleaned.contains("\n\n\n"))
    }

    @Test
    fun splitIntoChunks_respectsLimitAndPreservesContent() {
        val p1 = "Абзац первый. ".repeat(30).trim()
        val p2 = "Абзац второй. ".repeat(30).trim()
        val p3 = "Абзац третий. ".repeat(30).trim()
        val full = listOf(p1, p2, p3).joinToString("\n\n")

        val chunks = SummaryTextProcessor.splitIntoChunks(full, maxChunkChars = 500)

        assertTrue(chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue("Chunk length ${chunk.length} exceeded 500", chunk.length <= 500)
        }
        val rejoined = chunks.joinToString(" ")
        assertTrue(rejoined.contains("Абзац первый."))
        assertTrue(rejoined.contains("Абзац второй."))
        assertTrue(rejoined.contains("Абзац третий."))
    }

    @Test
    fun stripThinkTags_removesCompletedAndOpenThinkBlocks() {
        val completed = "<think>\nНужно проанализировать текст.\n</think>\n\n## Тема\nЛекция по базам данных."
        assertEquals("## Тема\nЛекция по базам данных.", SummaryTextProcessor.stripThinkTags(completed))

        val streamingOpen = "<think>\nРассуждения модели ещё не закончились..."
        assertEquals("", SummaryTextProcessor.stripThinkTags(streamingOpen))

        val normal = "## Тема\nОбычный ответ без тегов."
        assertEquals(normal, SummaryTextProcessor.stripThinkTags(normal))
    }

    @Test
    fun buildSinglePassUserPrompt_includesFormulaSectionOnlyWithVisualMaterials() {
        val textOnly = SummaryTextProcessor.buildSinglePassUserPrompt(
            noteTitle = "История",
            transcript = "Лекция про 16 век.",
            visualMaterialsMarkdown = null
        )
        assertFalse(textOnly.contains("## Формулы и примеры решений"))

        val withPhotos = SummaryTextProcessor.buildSinglePassUserPrompt(
            noteTitle = "Матанализ",
            transcript = "Разбираем интегралы.",
            visualMaterialsMarkdown = "### Фото 1\n$$\\int_0^1 x^2 dx = \\frac{1}{3}$$"
        )
        assertTrue(withPhotos.contains("## Формулы и примеры решений"))
        assertTrue(withPhotos.contains("Материалы с прикреплённых фотографий"))
        assertTrue(withPhotos.contains("\\int_0^1"))
        assertTrue(textOnly.contains("связным текстом"))
    }

    @Test
    fun stitchContinuation_joinsSentencesAndSectionsCleanly() {
        assertEquals(
            "Объединение русских земель завершилось в XVI веке.",
            SummaryTextProcessor.stitchContinuation(
                "Объединение русских земель",
                "завершилось в XVI веке."
            )
        )
        assertEquals(
            "Конец абзаца.\n\n## Итоги\nВывод.",
            SummaryTextProcessor.stitchContinuation(
                "Конец абзаца.",
                "## Итоги\nВывод."
            )
        )
    }

    @Test
    fun trimAtNaturalBoundary_doesNotCutMidSentenceWhenPossible() {
        val text = "Первое предложение. Второе предложение. Третье очень длинное предложение."
        val trimmed = SummaryTextProcessor.trimAtNaturalBoundary(text, maxChars = 45)
        assertEquals("Первое предложение. Второе предложение.", trimmed)
    }

    @Test
    fun summaryStyles_generateDistinctTailoredPrompts() {
        val shortSys = SummaryTextProcessor.systemPromptForStyle(SummaryStyle.SHORT)
        val mediumSys = SummaryTextProcessor.systemPromptForStyle(SummaryStyle.MEDIUM)
        val detailedSys = SummaryTextProcessor.systemPromptForStyle(SummaryStyle.DETAILED)

        assertTrue(shortSys.contains("ЗАПРЕЩЕНО использовать маркированные списки"))
        assertTrue(shortSys.contains("связным текстом"))
        assertEquals(SummaryTextProcessor.systemPromptUniversal(), mediumSys)
        assertTrue(detailedSys.contains("подробных учебных конспектов"))
        assertTrue(detailedSys.contains("Markdown-таблицы"))

        val shortUser = SummaryTextProcessor.buildSinglePassUserPrompt(
            noteTitle = "Экономика",
            transcript = "Длинная лекция про инфляцию и ключевую ставку.",
            style = SummaryStyle.SHORT
        )
        assertTrue(shortUser.contains("максимально короткий конспект-выжимку"))
        assertTrue(shortUser.contains("НЕ используй маркированные списки"))
        assertFalse(shortUser.contains("## Тема"))

        val detailedUser = SummaryTextProcessor.buildSinglePassUserPrompt(
            noteTitle = "Экономика",
            transcript = "Длинная лекция про инфляцию и ключевую ставку.",
            visualMaterialsMarkdown = "### Фото 1\n$$\\pi = \\frac{P_t - P_{t-1}}{P_{t-1}}$$",
            style = SummaryStyle.DETAILED
        )
        assertTrue(detailedUser.contains("максимально подробный, развёрнутый учебный конспект"))
        assertTrue(detailedUser.contains("## Тема и контекст"))
        assertTrue(detailedUser.contains("## Формулы и примеры решений"))
        assertTrue(detailedUser.contains("## Ключевые понятия"))

        val shortMap = SummaryTextProcessor.buildMapChunkUserPrompt(1, 3, "Фрагмент", SummaryStyle.SHORT)
        val detailedMap = SummaryTextProcessor.buildMapChunkUserPrompt(1, 3, "Фрагмент", SummaryStyle.DETAILED)
        assertTrue(shortMap.contains("без списков"))
        assertTrue(detailedMap.contains("4–7 абзацев"))

        val shortReduce = SummaryTextProcessor.buildReduceUserPrompt("Тема", "Сводка", null, SummaryStyle.SHORT)
        val detailedReduce = SummaryTextProcessor.buildReduceUserPrompt("Тема", "Сводка", null, SummaryStyle.DETAILED)
        assertTrue(shortReduce.contains("максимально короткий цельный конспект-выжимку"))
        assertTrue(detailedReduce.contains("максимально подробный, развёрнутый учебный конспект"))

        assertTrue(SummaryTextProcessor.continuationUserPrompt(SummaryStyle.SHORT).contains("без списков"))
        assertTrue(SummaryTextProcessor.continuationUserPrompt(SummaryStyle.DETAILED).contains("подробный конспект"))
    }
}
