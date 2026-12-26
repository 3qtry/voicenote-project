package com.example.voicenote.llm

/**
 * Чистые функции подготовки расшифровки, разбиения на фрагменты для map-reduce,
 * фильтрации служебных тегов <think>...</think> и сборки промптов (включая фото/LaTeX).
 */
object SummaryTextProcessor {

    const val SINGLE_PASS_MAX_CHARS = 7_500
    const val MAP_CHUNK_MAX_CHARS = 6_500

    private val TIMESTAMP_PREFIX_REGEX = Regex("^\\[\\d{1,2}:\\d{2}(?::\\d{2})?]\\s*")
    private val COMPLETED_THINK_REGEX = Regex("<think>[\\s\\S]*?</think>\\s*", RegexOption.IGNORE_CASE)
    private val OPEN_THINK_TAIL_REGEX = Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE)
    private val MULTI_BLANK_LINES_REGEX = Regex("\\n{3,}")

    /**
     * Убирает таймкоды [MM:SS] в начале строк и лишние пустые строки,
     * чтобы модель тратила контекст на смысл речи, а не на разметку времени.
     */
    fun prepareTranscriptForSummary(rawTranscript: String): String {
        if (rawTranscript.isBlank()) return ""
        val cleanedLines = rawTranscript
            .replace("\r\n", "\n")
            .lineSequence()
            .map { line -> line.trim().replace(TIMESTAMP_PREFIX_REGEX, "").trim() }
            .toList()

        return cleanedLines
            .joinToString("\n")
            .replace(MULTI_BLANK_LINES_REGEX, "\n\n")
            .trim()
    }

    /**
     * Разбивает длинную расшифровку на части не больше [maxChunkChars],
     * стараясь резать по границам абзацев, строк и предложений.
     */
    fun splitIntoChunks(cleanedText: String, maxChunkChars: Int = MAP_CHUNK_MAX_CHARS): List<String> {
        val text = cleanedText.trim()
        if (text.isEmpty()) return emptyList()
        if (text.length <= maxChunkChars) return listOf(text)

        val paragraphs = text.split(Regex("\\n\\s*\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val chunks = mutableListOf<String>()
        val current = StringBuilder()

        fun flushCurrent() {
            if (current.isNotEmpty()) {
                chunks += current.toString().trim()
                current.clear()
            }
        }

        for (para in paragraphs) {
            if (para.length > maxChunkChars) {
                flushCurrent()
                splitLargeParagraph(para, maxChunkChars, chunks)
                continue
            }
            val separatorLen = if (current.isEmpty()) 0 else 2
            if (current.length + separatorLen + para.length > maxChunkChars) {
                flushCurrent()
            }
            if (current.isNotEmpty()) {
                current.append("\n\n")
            }
            current.append(para)
        }
        flushCurrent()

        return chunks
    }

    private fun splitLargeParagraph(paragraph: String, maxChunkChars: Int, out: MutableList<String>) {
        var start = 0
        val total = paragraph.length
        while (start < total) {
            val remaining = total - start
            if (remaining <= maxChunkChars) {
                out += paragraph.substring(start).trim()
                break
            }
            val windowEnd = start + maxChunkChars
            val slice = paragraph.substring(start, windowEnd)
            val cutOffset = findNaturalSplitOffset(slice, minOffset = (maxChunkChars * 0.55f).toInt())
            val actualEnd = start + cutOffset
            val part = paragraph.substring(start, actualEnd).trim()
            if (part.isNotEmpty()) {
                out += part
            }
            start = actualEnd
            while (start < total && paragraph[start].isWhitespace()) {
                start++
            }
        }
    }

    private fun findNaturalSplitOffset(slice: String, minOffset: Int): Int {
        val sentenceIdx = slice.lastIndexOfAny(charArrayOf('.', '!', '?', '\n'))
        if (sentenceIdx >= minOffset) return sentenceIdx + 1

        val spaceIdx = slice.lastIndexOf(' ')
        if (spaceIdx >= minOffset) return spaceIdx

        return slice.length
    }

    /**
     * Обрезает текст по границе абзаца или предложения, чтобы не рвать фразы на полуслове.
     */
    fun trimAtNaturalBoundary(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val slice = text.substring(0, maxChars)
        val cutOffset = findNaturalSplitOffset(slice, minOffset = (maxChars * 0.65f).toInt())
        return slice.substring(0, cutOffset).trim()
    }

    /**
     * Удаляет блоки <think>...</think> (в том числе незакрытые на этапе стриминга)
     * и нормализует переводы строк.
     */
    fun stripThinkTags(rawOutput: String): String {
        if (rawOutput.isEmpty()) return ""
        val withoutCompleted = COMPLETED_THINK_REGEX.replace(rawOutput, "")
        val withoutTrailingOpen = OPEN_THINK_TAIL_REGEX.replace(withoutCompleted, "")
        return withoutTrailingOpen
            .replace("\r\n", "\n")
            .trimStart('\n', ' ')
    }

    /**
     * Аккуратно склеивает основной вывод и продолжение после MAX_TOKENS без лишних разрывов.
     */
    fun stitchContinuation(baseText: String, continuation: String): String {
        val cleanBase = baseText.trimEnd()
        val cleanCont = continuation.trimStart()
        if (cleanCont.isEmpty()) return cleanBase
        if (cleanBase.isEmpty()) return cleanCont

        val needsSpace = cleanBase.last().isLetterOrDigit() && cleanCont.first().isLetterOrDigit()
        val startsNewBlock = cleanCont.startsWith("#") ||
            cleanCont.startsWith("- ") ||
            Regex("^\\d+\\.\\s").containsMatchIn(cleanCont)

        return when {
            startsNewBlock -> "$cleanBase\n\n$cleanCont"
            needsSpace -> "$cleanBase $cleanCont"
            else -> cleanBase + cleanCont
        }
    }

    fun systemPromptUniversal(): String = """
        Ты опытный редактор учебных конспектов по записям лекций, семинаров и практических занятий.
        Пиши на грамотном, естественном русском языке связным, логично выстроенным текстом (полноценными абзацами, как в качественном учебном конспекте), сохраняя оригинальные английские технические термины, имена, даты и аббревиатуры.
        Не превращай весь конспект в набор коротких обрывочных тезисов и маркированных списков: объяснения, аргументацию и ход рассуждений излагай цельными абзацами. Нумерованное разделение (1., 2., 3.) используй только там, где в материале действительно есть последовательность этапов, перечисление причин, классификация, алгоритм или шаги решения задачи.
        Все математические, физические и химические формулы оформляй строго в LaTeX: строчные через $...$, вынесенные уравнения и формулы через $$...$$ на отдельной строке.
        Опирайся строго на предоставленный материал, ничего не выдумывай и не добавляй вводных фраз от себя (вроде «Вот конспект:»). Всегда доводи мысль и структуру конспекта до логического завершения.
    """.trimIndent()

    fun systemPromptVisionOcr(): String = """
        Ты точный ассистент для распознавания фотографий доски, слайдов и тетрадей с лекций и практик.
        Переписывай все формулы, выражения, матрицы, интегралы и шаги решений задач строго в корректный LaTeX ($...$ для строчных, $$...$$ для вынесенных блоков).
        Сохраняй русский текст, обозначения переменных, условия задач и итоговые ответы максимально точно. Не добавляй рассуждений и вводных фраз.
    """.trimIndent()

    fun buildVisionOcrUserPrompt(photoIndex: Int, totalPhotos: Int): String = buildString {
        appendLine("Проанализируй изображение $photoIndex из $totalPhotos с лекции/семинара.")
        appendLine("Извлеки в формате Markdown:")
        appendLine("1. Все формулы и уравнения строго в LaTeX ($...$ и $$...$$).")
        appendLine("2. Условия задач и пошаговые примеры решений (если есть на фото).")
        appendLine("3. Ключевые текстовые подписи, определения, таблицы или схемы.")
        append("Отвечай кратко, точно и без вступления.")
    }

    fun buildSinglePassUserPrompt(
        noteTitle: String,
        transcript: String,
        visualMaterialsMarkdown: String? = null
    ): String = buildString {
        val hasVisuals = !visualMaterialsMarkdown.isNullOrBlank()
        val hasTranscript = transcript.isNotBlank()

        appendLine("Составь полноценный, связный учебный конспект в формате Markdown по материалам ниже.")
        appendLine()
        appendLine("Требования к стилю и структуре:")
        appendLine("- Начни с раздела `## Тема`: 1-2 связных предложения, задающих предмет и контекст занятия.")
        appendLine("- Основную часть разбей на логические смысловые разделы (`## Заголовок раздела`) в порядке изложения материала. Внутри разделов пиши нормальным связным текстом (полными абзацами), не дробя каждую мысль в отдельный буллит.")
        appendLine("- Там, где в лекции действительно идёт перечисление этапов, причин, видов, свойств или шагов, оформляй их аккуратным нумерованным списком (`1.`, `2.`, `3.`), а там, где идёт объяснение или повествование, оставляй сплошной связный текст.")
        if (hasVisuals) {
            appendLine("- Включи раздел `## Формулы и примеры решений` (либо органично встрой формулы в LaTeX (`\$...\$` и `\$\$...\$\$`) и пошаговые разборы задач с фотографий в соответствующие разделы, сохранив все ключевые уравнения и выкладки).")
        }
        appendLine("- Важные термины, имена и даты поясняй прямо по ходу изложения; при большом числе новых понятий можно добавить короткий раздел `## Ключевые понятия`.")
        appendLine("- Заверши конспект коротким связным разделом `## Итоги` (1 абзац с главными выводами и практическими задачами, если они звучали). Обязательно заверши последнее предложение и не обрывай текст.")
        appendLine()
        if (noteTitle.isNotBlank() && noteTitle != "Новая заметка" && noteTitle != "Без названия") {
            appendLine("Название занятия: $noteTitle")
            appendLine()
        }
        if (hasTranscript) {
            appendLine("Текст расшифровки:")
            appendLine(transcript)
        }
        if (hasVisuals) {
            if (hasTranscript) appendLine()
            appendLine("Материалы с прикреплённых фотографий (доска, слайды, формулы):")
            append(visualMaterialsMarkdown)
        }
    }

    fun buildMapChunkUserPrompt(chunkIndex: Int, totalChunks: Int, chunkText: String): String = buildString {
        appendLine("Это фрагмент $chunkIndex из $totalChunks длинной записи.")
        appendLine("Сделай плотный, связный пересказ этого фрагмента в 2-4 абзацах на русском языке.")
        appendLine("Сохрани логику изложения, причинно-следственные связи, ключевые факты, термины, даты, имена, формулы и выводы, но убери оговорки, слова-паразиты, отступления и повторы.")
        appendLine("Если в этом фрагменте явно перечисляются этапы, причины или шаги, сохрани их нумерацией (1., 2., 3.); в остальном пиши связным текстом. Без вступления и комментариев от себя.")
        appendLine()
        appendLine("Фрагмент:")
        append(chunkText)
    }

    fun buildReduceUserPrompt(
        noteTitle: String,
        combinedNotes: String,
        visualMaterialsMarkdown: String? = null
    ): String = buildString {
        val hasVisuals = !visualMaterialsMarkdown.isNullOrBlank()
        appendLine("Ниже собраны последовательные пересказы частей одной длинной записи" +
            if (hasVisuals) " и материалы с прикреплённых фотографий доски/слайдов." else ".")
        appendLine("Объедини их в единый цельный, связный учебный конспект без повторов и без упоминания «часть 1 / часть 2» в формате Markdown.")
        appendLine()
        appendLine("Требования к стилю и структуре:")
        appendLine("- Начни с раздела `## Тема` (1-2 связных предложения о предмете занятия).")
        appendLine("- Основную часть структурируй по смысловым разделам (`## Заголовок раздела`). Излагай материал нормальным связным текстом в абзацах, а не разрозненными пунктами.")
        appendLine("- Нумерованные списки (`1.`, `2.`, `3.`) используй только там, где это логично по смыслу (этапы, классификация, перечень причин, шаги алгоритма или решения задачи); в остальных местах пиши цельным текстом.")
        if (hasVisuals) {
            appendLine("- Включи раздел `## Формулы и примеры решений` (или органично впиши формулы с фото в LaTeX (`\$...\$` и `\$\$...\$\$`) и пошаговые решения задач в нужные разделы, не теряя уравнений).")
        }
        appendLine("- При необходимости выдели краткий блок `## Ключевые понятия` для важнейших терминов, имён и дат.")
        appendLine("- Заверши конспект связным абзацем `## Итоги` с главными выводами. Обязательно логически закончи текст.")
        appendLine()
        if (noteTitle.isNotBlank() && noteTitle != "Новая заметка" && noteTitle != "Без названия") {
            appendLine("Название занятия: $noteTitle")
            appendLine()
        }
        appendLine("Материалы по ходу записи:")
        appendLine(combinedNotes)
        if (hasVisuals) {
            appendLine()
            appendLine("Материалы с прикреплённых фотографий (доска, слайды, формулы):")
            append(visualMaterialsMarkdown)
        }
    }

    fun continuationUserPrompt(): String =
        "Продолжи конспект ровно с того места, где оборвался текст, без повторения уже написанного, сохраняя тот же стиль связного текста, и логически заверши конспект."
}
