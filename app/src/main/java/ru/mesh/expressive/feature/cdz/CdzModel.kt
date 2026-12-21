package ru.mesh.expressive.feature.cdz

import org.json.JSONArray
import org.json.JSONObject

/**
 * Чистая модель задания ЦДЗ: без Android/Compose.
 *
 * Парсинг отделён от экрана и сетевого клиента, поэтому его легко покрыть
 * тестами и переиспользовать в других режимах (просмотр результата, черновики).
 */
data class CdzTask(
    val id: Long,
    val group: Int,
    val order: Int,
    val type: String,
    val question: JSONArray,
    val answer: JSONObject,
    val serverAnswer: JSONObject?,
)

/**
 * Стилевой диапазон API (`text_styles`).
 *
 * Позиции приходят в UTF-16 координатах исходной строки. Диапазон намеренно
 * не меняет текст: формулы в API лежат обычными символами (`H2O`), а
 * `SUB`/`SUP` лишь говорят, как их показать.
 */
data class CdzTextSpan(
    val start: Int,
    val end: Int,
    val tokens: Set<String>,
)

/** Один вариант ответа: текст, картинка, видео, аудио и роль в сопоставлении. */
data class CdzOption(
    val id: String,
    val text: String,
    val imageUrl: String,
    val description: String,
    val source: Boolean,
    val groupId: String = "",
    val textSpans: List<CdzTextSpan> = emptyList(),
    val video: JSONObject? = null,
    /** Заголовок группы в `answer/groups` (`option_type/group`), а не элемент. */
    val isGroup: Boolean = false,
    val audio: JSONObject? = null,
)

/**
 * Таблица `answer/table`.
 *
 * API хранит заголовки прямо в `answer.options[0].content[0].table.cells`
 * (строка `0` — заголовок столбцов), а типы ячеек — в `answer.cell_types`.
 * Поэтому таблицу нельзя разобрать как обычный список вариантов.
 */
data class CdzTable(
    val rows: Int,
    val columns: Int,
    val columnHeaders: Boolean,
    val rowHeaders: Boolean,
    val cells: Map<Pair<Int, Int>, String>,
    val inputCells: Set<Pair<Int, Int>>,
) {
    val headerRows: Int get() = if (columnHeaders) 1 else 0
    val headerColumns: Int get() = if (rowHeaders) 1 else 0

    fun value(row: Int, column: Int): String = cells[row to column].orEmpty()

    fun isInput(row: Int, column: Int): Boolean = row to column in inputCells
}

/**
 * Сетка `answer/grid` (таблица V2).
 *
 * В отличие от `answer/table`, каждая ячейка — самостоятельный объект с
 * координатами и вариантами ответа. Заголовки помечены `is_header`, а поля
 * ввода — `type=cell/input` и `input_type=cell-input/...`.
 */
data class CdzGridCell(
    val row: Int,
    val column: Int,
    val header: Boolean,
    val input: Boolean,
    val inputType: String,
    val text: String,
    val textSpans: List<CdzTextSpan>,
    val imageUrl: String,
    val imageDescription: String,
    val options: List<CdzOption>,
) {
    val manualInput: Boolean get() = input && options.isEmpty()
    val multiple: Boolean get() =
        inputType.contains("multi", ignoreCase = true) ||
            inputType.contains("multiple", ignoreCase = true)
}

data class CdzGrid(
    val rows: List<Int>,
    val columns: List<Int>,
    val cells: Map<Pair<Int, Int>, CdzGridCell>,
) {
    fun cell(row: Int, column: Int): CdzGridCell? = cells[row to column]
}

/** Значение одной ячейки `answer/grid`. */
data class CdzGridValue(
    val optionIds: List<String> = emptyList(),
    val manual: String = "",
)

/** Пропуск в тексте `answer/inline/choice/single`. */
data class CdzInlineChoice(
    val positionId: String,
    val textId: String,
    val position: Int,
    val options: List<CdzOption>,
)

/** Выбранный вариант для одного пропуска inline-задания. */
data class CdzInlineSelection(
    val textId: String,
    val positionId: String,
    val optionId: String,
)

/** Стабильный порядок заданий: группа, затем task_order внутри группы. */
fun parseTasks(attempt: JSONObject): List<CdzTask> {
    data class IndexedTask(
        val groupOrder: Int,
        val groupIndex: Int,
        val taskIndex: Int,
        val task: JSONObject,
    )

    val indexed = mutableListOf<IndexedTask>()
    val groups = attempt.optJSONArray("challenge_test_groups") ?: return emptyList()
    for (groupIndex in 0 until groups.length()) {
        val group = groups.optJSONObject(groupIndex) ?: continue
        val groupOrder = group.optInt("test_group_num", groupIndex)
        val tasks = group.optJSONArray("challenge_tasks") ?: continue
        for (taskIndex in 0 until tasks.length()) {
            val task = tasks.optJSONObject(taskIndex) ?: continue
            if (task.optLong("id") > 0L) {
                indexed += IndexedTask(groupOrder, groupIndex, taskIndex, task)
            }
        }
    }
    return indexed
        .sortedWith(
            compareBy(
                { it.groupOrder },
                { it.groupIndex },
                // task_order задаётся внутри группы; отсутствие поля не должно
                // выбрасывать задание в конец.
                { it.task.optInt("task_order", it.taskIndex) },
                { it.taskIndex },
            )
        )
        .map { indexedTask ->
            val task = indexedTask.task
            val answer = task.optJSONObject("answer") ?: JSONObject()
            CdzTask(
                id = task.optLong("id"),
                group = indexedTask.groupOrder,
                order = task.optInt("task_order", indexedTask.taskIndex),
                type = answerType(answer),
                question = task.optJSONArray("question_elements") ?: JSONArray(),
                answer = answer,
                serverAnswer = task.optJSONObject("user_answer"),
            )
        }
}

/** Задание в уже завершённой попытке: результат, ответ ученика и фидбек. */
data class CdzResultTask(
    val id: Long,
    val group: Int,
    val order: Int,
    val question: JSONArray,
    val answer: JSONObject,
    val userAnswer: JSONObject?,
    val feedback: JSONObject?,
    val score: Double,
    val maxScore: Double,
    val status: String,
)

/** `attempt/{id}/result` → задания в том же групповом порядке, что и при прохождении. */
fun parseResultTasks(result: JSONObject): List<CdzResultTask> {
    data class IndexedTask(
        val groupOrder: Int,
        val groupIndex: Int,
        val taskIndex: Int,
        val task: JSONObject,
    )

    val indexed = mutableListOf<IndexedTask>()
    val groups = result.optJSONArray("results") ?: return emptyList()
    for (groupIndex in 0 until groups.length()) {
        val group = groups.optJSONObject(groupIndex) ?: continue
        val groupOrder = group.optInt("test_group_num", groupIndex)
        val tasks = group.optJSONArray("challenge_tasks") ?: continue
        for (taskIndex in 0 until tasks.length()) {
            val task = tasks.optJSONObject(taskIndex) ?: continue
            if (task.optLong("id") > 0L) {
                indexed += IndexedTask(groupOrder, groupIndex, taskIndex, task)
            }
        }
    }
    return indexed
        .sortedWith(
            compareBy(
                { it.groupOrder },
                { it.groupIndex },
                { it.task.optInt("task_order", it.taskIndex) },
                { it.taskIndex },
            )
        )
        .map { indexedTask ->
            val task = indexedTask.task
            val answer = task.optJSONObject("answer") ?: JSONObject()
            CdzResultTask(
                id = task.optLong("id"),
                group = indexedTask.groupOrder,
                order = task.optInt("task_order", indexedTask.taskIndex),
                question = task.optJSONArray("question_elements") ?: JSONArray(),
                answer = answer,
                userAnswer = task.optJSONObject("user_answer"),
                feedback = task.optJSONObject("answer_feedback"),
                score = optionalDouble(task, "score"),
                maxScore = optionalDouble(task, "max_score"),
                status = task.optString("status").trim(),
            )
        }
}

private fun optionalDouble(json: JSONObject, key: String): Double =
    if (json.has(key) && !json.isNull(key)) json.optDouble(key, -1.0) else -1.0

/**
 * Задание считается тем же, если совпадают id, тип, условие и структура ответа.
 *
 * В результате сервер скрывает правильный ответ (`right_answer`,
 * `correct_answer`), поэтому эти поля не сравниваем: иначе полностью
 * одинаковое задание никогда бы не совпало. Порядок вариантов в
 * `answer.options` может отличаться — сервер вправе перемешать их между
 * попытками; остальные массивы сравниваются с учётом порядка.
 */
fun sameCdzTask(current: CdzTask, previous: CdzResultTask): Boolean {
    if (current.id != previous.id) return false
    if (current.type != answerType(previous.answer)) return false
    if (!jsonEquivalent(current.question, previous.question)) return false
    return sameCdzAnswer(current.answer, previous.answer)
}

/** Автоматически проверенный ответ без ожидания учителя. */
fun isCorrectCdzResult(task: CdzResultTask): Boolean =
    task.status != "AWAIT_FOR_REVIEW" &&
        task.feedback?.optString("correctness")?.trim()
            ?.equals("CORRECT", ignoreCase = true) == true

/**
 * Локальные ответы, которые можно подставить из прошлых попыток.
 *
 * [previous] должен идти от новой попытки к старой: при нескольких верных
 * ответах на одно задание побеждает самый свежий. Возвращаются только
 * черновики — вызывающий код не должен добавлять их в `saved`, пока ученик
 * сам не нажмёт «Сохранить».
 */
fun prefillAnswers(
    tasks: List<CdzTask>,
    previous: List<CdzResultTask>,
    draft: Map<Long, JSONObject>,
    saved: Set<Long>,
): Map<Long, JSONObject> {
    val correct = previous.filter { isCorrectCdzResult(it) && hasVisibleAnswer(it.userAnswer) }
    val result = LinkedHashMap<Long, JSONObject>()
    tasks.forEach { task ->
        if (task.serverAnswer != null || task.id in saved) return@forEach
        if (hasAnswer(draft[task.id] ?: JSONObject())) return@forEach
        val source = correct.firstOrNull { sameCdzTask(task, it) } ?: return@forEach
        val answer = source.userAnswer ?: return@forEach
        result[task.id] = JSONObject(answer.toString())
    }
    return result
}

private val cdzHiddenAnswerKeys = setOf(
    "right_answer",
    "correct_answer",
    "detail_correctness",
    "hideCorrectAnswer",
    "answer_feedback",
)

private fun sameCdzAnswer(first: JSONObject, second: JSONObject): Boolean {
    val firstKeys = first.keys().asSequence()
        .filterNot { it in cdzHiddenAnswerKeys }
        .toSet()
    val secondKeys = second.keys().asSequence()
        .filterNot { it in cdzHiddenAnswerKeys }
        .toSet()
    if (firstKeys != secondKeys) return false
    return firstKeys.all { key ->
        if (key == "options") {
            jsonEquivalentOptions(first.optJSONArray(key), second.optJSONArray(key))
        } else {
            jsonEquivalent(first.opt(key), second.opt(key))
        }
    }
}

/** Варианты ответа сравниваются как множество: их порядок сервер может менять. */
private fun jsonEquivalentOptions(first: JSONArray?, second: JSONArray?): Boolean {
    if (first == null || second == null) return first == null && second == null
    if (first.length() != second.length()) return false
    val remaining = (0 until second.length()).map { second.opt(it) }.toMutableList()
    for (index in 0 until first.length()) {
        val item = first.opt(index)
        val match = remaining.indexOfFirst { jsonEquivalent(item, it) }
        if (match < 0) return false
        remaining.removeAt(match)
    }
    return true
}

private fun jsonEquivalent(first: Any?, second: Any?): Boolean {
    val firstNull = first == null || first === JSONObject.NULL
    val secondNull = second == null || second === JSONObject.NULL
    if (firstNull || secondNull) return firstNull && secondNull
    if (first is JSONObject && second is JSONObject) {
        val firstKeys = first.keys().asSequence()
            .filterNot { it in cdzHiddenAnswerKeys }
            .toSet()
        val secondKeys = second.keys().asSequence()
            .filterNot { it in cdzHiddenAnswerKeys }
            .toSet()
        if (firstKeys != secondKeys) return false
        return firstKeys.all { key -> jsonEquivalent(first.opt(key), second.opt(key)) }
    }
    if (first is JSONArray && second is JSONArray) {
        if (first.length() != second.length()) return false
        return (0 until first.length()).all { index ->
            jsonEquivalent(first.opt(index), second.opt(index))
        }
    }
    if (first is Number && second is Number) return first.toDouble() == second.toDouble()
    return first == second
}

/** `answer.type`; в старых ответах встречается просто `type`. */
fun answerType(answer: JSONObject): String =
    answer.optString("answer.type").ifBlank { answer.optString("type") }.trim()

fun parseOptions(answer: JSONObject): List<CdzOption> {
    val options = answer.optJSONArray("options") ?: return emptyList()
    val result = mutableListOf<CdzOption>()
    for (i in 0 until options.length()) {
        val option = options.optJSONObject(i) ?: continue
        val id = option.optString("id").trim()
        if (id.isBlank()) continue
        val content = option.optJSONArray("content")
        var image = ""
        var description = ""
        var video: JSONObject? = null
        var audio: JSONObject? = null
        val contentText = mutableListOf<String>()
        if (content != null) {
            for (j in 0 until content.length()) {
                val item = content.optJSONObject(j) ?: continue
                val type = item.optString("type").trim()
                val atomic = item.optString("atomic_type").trim()
                val media = cdzAtomicMediaType(item)
                when {
                    media == "image" -> {
                        if (image.isBlank()) {
                            image = cdzAbsoluteUrl(
                                item.optString("relative_url")
                                    .ifBlank { item.optString("preview_url") }
                            )
                            description = item.optString("description").trim()
                        }
                    }
                    media == "video" -> {
                        video = JSONObject(item.toString())
                        if (description.isBlank()) {
                            description = item.optString("description").trim()
                        }
                    }
                    media == "audio" -> {
                        audio = JSONObject(item.toString())
                        if (description.isBlank()) {
                            description = item.optString("description").trim()
                        }
                    }
                    type.startsWith("content/math") || atomic == "math" -> {
                        parseMathContent(
                            item.optString("content").ifBlank { item.optString("text") }
                        ).takeIf { it.isNotBlank() }?.let(contentText::add)
                    }
                    type.startsWith("content/text") -> {
                        item.optString("text").trim()
                            .takeIf { it.isNotBlank() }?.let(contentText::add)
                    }
                    else -> {
                        item.optString("text").trim()
                            .takeIf { it.isNotBlank() }?.let(contentText::add)
                    }
                }
            }
        }
        val styled = trimmedStyledText(
            raw = option.optString("text").ifBlank { contentText.joinToString(" ") },
            styles = option.optJSONArray("text_styles"),
        )
        result += CdzOption(
            id = id,
            text = styled.text,
            imageUrl = image,
            description = description,
            source = option.optString("type") == "option_type/match/source" ||
                option.optString("type") == "option_type/match/timeline/date",
            groupId = option.optString("group_id").trim(),
            textSpans = styled.spans,
            video = video,
            isGroup = option.optString("type") == "option_type/group",
            audio = audio,
        )
    }
    return result
}

/**
 * `content/math` в API — простая LaTeX-подобная запись (`{Na_2S}`, `x^{2}`).
 * Показываем её человеческим текстом: убираем группирующие скобки, а `_`/`^`
 * превращаем в Unicode-индексы. Это нужно и в условии, и в вариантах ответа.
 */
fun parseMathContent(raw: String?, asciiScripts: Boolean = false): String {
    var text = raw?.trim().orEmpty()
    if (text.isBlank()) return ""

    val fraction = Regex("""\\[dt]?frac\s*\{([^{}]*)\}\s*\{([^{}]*)\}""")
    repeat(3) {
        text = fraction.replace(text) { match ->
            "${match.groupValues[1]}/${match.groupValues[2]}"
        }
    }
    text = Regex("""\\sqrt\s*\{([^{}]*)\}""").replace(text) { "√(${it.groupValues[1]})" }
    val wrapper = Regex(
        """\\(?:text|textrm|textbf|textit|mathrm|mathbf|mathit|mathsf|mathcal|operatorname|ce|pu|overline|underline|vec|hat|bar|widetilde)\s*\{([^{}]*)\}"""
    )
    repeat(3) { text = wrapper.replace(text) { it.groupValues[1] } }

    text = text
        .replace(Regex("""\\(?:qquad|quad)\b"""), " ")
        .replace(Regex("""\\(?:limits|nolimits|displaystyle|textstyle|scriptstyle|scriptscriptstyle)\b"""), "")
        .replace(Regex("""\\(?:left|right)\."""), "")
        .replace(Regex("""\\(?:left|right|big|Big|bigg|Bigg)\b"""), "")
        .replace(Regex("""\\[,;!]"""), " ")
        .replace("\\ ", " ")
    mathSymbols.forEach { (command, symbol) -> text = text.replace(command, symbol) }
    text = Regex("""\\([A-Za-z]+)""").replace(text) { match ->
        mathSymbols["\\${match.groupValues[1]}"] ?: match.groupValues[1]
    }

    val out = StringBuilder()
    var index = 0
    while (index < text.length) {
        val char = text[index]
        if (char == '_' || char == '^') {
            val superscript = char == '^'
            val next = text.getOrNull(index + 1)
            if (next == null) {
                index++
                continue
            }
            val body: String
            val end: Int
            if (next == '{') {
                val parsed = readMathGroup(text, index + 1)
                body = parsed.first
                end = parsed.second
            } else if (next == '\\') {
                val command = Regex("""^\\[A-Za-z]+""").find(text.substring(index + 1))
                body = command?.value.orEmpty()
                end = if (command == null) index + 2 else index + 1 + command.value.length
            } else {
                body = next.toString()
                end = index + 2
            }
            if (asciiScripts) {
                val cleanBody = body.trim()
                if (cleanBody.isNotEmpty()) {
                    out.append(if (superscript) '^' else '_')
                    if (cleanBody.length == 1) out.append(cleanBody) else out.append('{').append(cleanBody).append('}')
                }
            } else {
                out.append(mathScript(body, superscript))
            }
            index = end
        } else if (char == '{' || char == '}') {
            index++
        } else {
            out.append(char)
            index++
        }
    }
    return out.toString().replace(Regex("""\s+"""), " ").trim()
}

private fun readMathGroup(text: String, open: Int): Pair<String, Int> {
    var depth = 0
    val body = StringBuilder()
    var index = open
    while (index < text.length) {
        when (text[index]) {
            '{' -> {
                if (depth > 0) body.append('{')
                depth++
            }
            '}' -> {
                depth--
                if (depth == 0) return body.toString() to (index + 1)
                if (depth > 0) body.append('}')
            }
            else -> body.append(text[index])
        }
        index++
    }
    return body.toString() to text.length
}

private fun mathScript(body: String, superscript: Boolean): String {
    val table = if (superscript) mathSuperscript else mathSubscript
    val out = StringBuilder()
    body.forEach { char -> out.append(table[char] ?: char) }
    return out.toString()
}

private val mathSubscript = mapOf(
    '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
    '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
    '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
    'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ',
    'k' to 'ₖ', 'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ',
    'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ',
    'v' to 'ᵥ', 'x' to 'ₓ',
)

private val mathSuperscript = mapOf(
    '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
    '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
    '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
    'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ',
    'f' to 'ᶠ', 'g' to 'ᵍ', 'h' to 'ʰ', 'i' to 'ⁱ', 'j' to 'ʲ',
    'k' to 'ᵏ', 'l' to 'ˡ', 'm' to 'ᵐ', 'n' to 'ⁿ', 'o' to 'ᵒ',
    'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ', 't' to 'ᵗ', 'u' to 'ᵘ',
    'v' to 'ᵛ', 'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ',
)

private val mathSymbols = mapOf(
    "\\cdot" to "·", "\\times" to "×", "\\div" to "÷",
    "\\pm" to "±", "\\approx" to "≈", "\\le" to "≤", "\\ge" to "≥",
    "\\ne" to "≠", "\\rightarrow" to "→", "\\to" to "→",
    "\\leftarrow" to "←", "\\rightleftharpoons" to "⇌",
    "\\uparrow" to "↑", "\\downarrow" to "↓", "\\infty" to "∞",
    "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ",
    "\\delta" to "δ", "\\Delta" to "Δ", "\\epsilon" to "ε",
    "\\varepsilon" to "ε", "\\lambda" to "λ", "\\mu" to "μ",
    "\\pi" to "π", "\\rho" to "ρ", "\\sigma" to "σ",
    "\\theta" to "θ", "\\varphi" to "φ", "\\phi" to "φ",
    "\\omega" to "ω", "\\Omega" to "Ω", "\\degree" to "°",
    "\\circ" to "°",
)

/**
 * Тип атома: `image` или `video`.
 *
 * `content/atomic` без `atomic_type` встречается у фото и у видео; тип нельзя
 * угадывать только по `type`, иначе картинка попадает в VideoView и висит.
 */
fun cdzAtomicMediaType(block: JSONObject): String {
    val type = block.optString("type").trim().lowercase()
    val atomic = block.optString("atomic_type").trim().lowercase()
    val contentType = block.optString("content_type").trim().lowercase()
    val url = block.optString("file_url")
        .ifBlank { block.optString("relative_url") }
        .ifBlank { block.optString("preview_url") }
        .ifBlank { block.optString("url") }
    if (contentType.startsWith("image")) return "image"
    if (contentType.startsWith("video")) return "video"
    if (contentType.startsWith("audio")) return "audio"
    if (atomic == "sound" || atomic == "audio" || type == "content/sound" || type == "content/audio" || cdzLooksLikeAudioUrl(url)) return "audio"
    if (atomic == "image" || type == "content/image" || looksLikeImage(url)) return "image"
    if (atomic == "video" || type == "content/video" || looksLikeVideo(url)) return "video"
    // У фото/таблиц atomic_type иногда отсутствует, но URL уже есть.
    if (type == "content/atomic" && atomic.isBlank() && url.isNotBlank()) return "image"
    return ""
}

private fun looksLikeImage(value: String): Boolean {
    val lower = value.substringBefore('?').lowercase()
    return lower.endsWith(".png") ||
        lower.endsWith(".jpg") ||
        lower.endsWith(".jpeg") ||
        lower.endsWith(".webp") ||
        lower.endsWith(".gif") ||
        lower.endsWith(".bmp") ||
        lower.endsWith(".svg")
}

private fun looksLikeVideo(value: String): Boolean {
    val lower = value.substringBefore('?').lowercase()
    return lower.endsWith(".mp4") ||
        lower.endsWith(".m3u8") ||
        lower.endsWith(".webm") ||
        lower.endsWith(".mov") ||
        lower.contains("/video/")
}

/**
 * Таблица из `answer/table`.
 *
 * `options[0].content[0].table` содержит сетку и заголовки, а `cell_types`
 * говорит, какие ячейки нужно заполнять. Если `cell_types` нет, вводными
 * считаются все ячейки ниже/правее заголовков.
 */
fun parseTable(answer: JSONObject): CdzTable? {
    val table = findTable(answer) ?: return null
    val declaredRows = table.optInt("rows", 0)
    val declaredColumns = table.optInt("columns", 0)
    val rawCells = table.optJSONObject("cells") ?: return null

    // Иногда `rows`/`columns` меньше фактической сетки или равны 0. Берём максимум из cells.
    var rows = declaredRows
    var columns = declaredColumns
    val rowKeys = rawCells.keys()
    while (rowKeys.hasNext()) {
        val rowKey = rowKeys.next()
        val row = rowKey.toIntOrNull() ?: continue
        rows = maxOf(rows, row + 1)
        val rowJson = rawCells.optJSONObject(rowKey) ?: continue
        val columnKeys = rowJson.keys()
        while (columnKeys.hasNext()) {
            val column = columnKeys.next().toIntOrNull() ?: continue
            columns = maxOf(columns, column + 1)
        }
    }
    if (rows <= 0 || columns <= 0) return null

    val cells = linkedMapOf<Pair<Int, Int>, String>()
    for (row in 0 until rows) {
        val rowJson = rawCells.optJSONObject(row.toString()) ?: continue
        for (column in 0 until columns) {
            cells[row to column] = cellText(rowJson.opt(column.toString()))
        }
    }

    val columnHeaders = table.optBoolean("columnHeaders", false)
    val rowHeaders = table.optBoolean("rowHeaders", false)
    val headerRows = if (columnHeaders) 1 else 0
    val headerColumns = if (rowHeaders) 1 else 0
    val cellTypes = answer.optJSONObject("cell_types")
    val input = linkedSetOf<Pair<Int, Int>>()
    for (row in headerRows until rows) {
        for (column in headerColumns until columns) {
            val type = cellTypes
                ?.optJSONObject(row.toString())
                ?.optString(column.toString())
                .orEmpty()
                .trim()
                .uppercase()
            if (cellTypes == null || type.isBlank() ||
                "INPUT" in type || "MANUAL" in type
            ) {
                input += row to column
            }
        }
    }

    return CdzTable(
        rows = rows,
        columns = columns,
        columnHeaders = columnHeaders,
        rowHeaders = rowHeaders,
        cells = cells,
        inputCells = input,
    )
}

/** Значения `cells` из `user_answer` или `right_answer` таблицы. */
fun parseTableValues(answer: JSONObject?): Map<Pair<Int, Int>, String> {
    val cells = answer?.optJSONObject("cells") ?: return emptyMap()
    val result = linkedMapOf<Pair<Int, Int>, String>()
    val rowKeys = cells.keys()
    while (rowKeys.hasNext()) {
        val rowKey = rowKeys.next()
        val row = rowKey.toIntOrNull() ?: continue
        val rowJson = cells.optJSONObject(rowKey) ?: continue
        val columnKeys = rowJson.keys()
        while (columnKeys.hasNext()) {
            val columnKey = columnKeys.next()
            val column = columnKey.toIntOrNull() ?: continue
            val text = cellText(rowJson.opt(columnKey)).trim()
            if (text.isNotBlank()) result[row to column] = text
        }
    }
    return result
}

/** Тело ответа `answer/table` в формате сервера. */
fun tableAnswer(type: String, values: Map<Pair<Int, Int>, String>): JSONObject {
    val cells = JSONObject()
    values.toSortedMap(compareBy<Pair<Int, Int>>({ it.first }, { it.second }))
        .forEach { (key, text) ->
        if (text.isNotBlank()) {
            val rowKey = key.first.toString()
            val row = cells.optJSONObject(rowKey) ?: JSONObject().also {
                cells.put(rowKey, it)
            }
            row.put(key.second.toString(), JSONArray().put(text))
        }
    }
    if (cells.length() == 0) return JSONObject()
    return JSONObject()
        .put("@answer_type", type)
        .put("cells", cells)
}

/**
 * Разбирает `answer/grid`. Координаты строк/столбцов приходят с единицы и
 * могут быть разреженными, поэтому сетка хранит реальные ключи API, а не
 * предполагаемый диапазон `0..rows`.
 */
fun parseGrid(answer: JSONObject): CdzGrid? {
    val rawCells = answer.optJSONArray("cells") ?: return null
    val cells = linkedMapOf<Pair<Int, Int>, CdzGridCell>()
    val rowKeys = linkedSetOf<Int>()
    val columnKeys = linkedSetOf<Int>()

    for (index in 0 until rawCells.length()) {
        val raw = rawCells.optJSONObject(index) ?: continue
        val row = raw.optInt("row", -1)
        val column = raw.optInt("column", -1)
        if (row < 0 || column < 0) continue

        val type = raw.optString("type").trim()
        val inputType = raw.optString("input_type").trim()
        val optionArray = raw.optJSONArray("options")
        val options = if (optionArray == null) {
            emptyList()
        } else {
            parseOptions(JSONObject().put("options", optionArray))
        }
        val header = raw.optBoolean("is_header", false) ||
            (type == "cell/attachment" && inputType.isBlank() && options.isEmpty())
        val input = !header && (
            type == "cell/input" ||
                inputType.isNotBlank() ||
                options.isNotEmpty()
            )
        val styled = gridCellContent(raw)

        cells[row to column] = CdzGridCell(
            row = row,
            column = column,
            header = header,
            input = input,
            inputType = inputType,
            text = styled.text,
            textSpans = styled.spans,
            imageUrl = styled.imageUrl,
            imageDescription = styled.imageDescription,
            options = options,
        )
        rowKeys += row
        columnKeys += column
    }

    if (cells.isEmpty()) return null
    return CdzGrid(
        rows = rowKeys.sorted(),
        columns = columnKeys.sorted(),
        cells = cells,
    )
}

/** Заголовок/подпись ячейки сетки: текст, формулы и картинка. */
private fun gridCellContent(cell: JSONObject): StyledTextWithImage {
    val texts = mutableListOf<String>()
    val spans = mutableListOf<CdzTextSpan>()
    var imageUrl = ""
    var imageDescription = ""

    fun addText(raw: String, styles: JSONArray?) {
        val styled = trimmedStyledText(raw, styles)
        if (styled.text.isBlank()) return
        val offset = if (texts.isEmpty()) 0 else texts.sumOf { it.length + 1 }
        texts += styled.text
        spans += styled.spans.map { span ->
            span.copy(start = span.start + offset, end = span.end + offset)
        }
    }

    val content = cell.optJSONArray("content")
    if (content != null) {
        for (index in 0 until content.length()) {
            val part = content.optJSONObject(index) ?: continue
            val type = part.optString("type").trim()
            val atomic = part.optString("atomic_type").trim()
            if (type.startsWith("content/math") || atomic == "math") {
                addText(
                    parseMathContent(
                        part.optString("content").ifBlank { part.optString("text") }
                    ),
                    null,
                )
                continue
            }
            if (cdzAtomicMediaType(part) == "image") {
                if (imageUrl.isBlank()) {
                    imageUrl = cdzAbsoluteUrl(
                        part.optString("relative_url")
                            .ifBlank { part.optString("preview_url") }
                    )
                    imageDescription = part.optString("description").trim()
                }
                continue
            }
            addText(part.optString("text"), part.optJSONArray("text_styles"))
        }
    }

    if (texts.isEmpty()) {
        addText(cell.optString("text"), cell.optJSONArray("text_styles"))
    }

    return StyledTextWithImage(
        text = texts.joinToString("\n"),
        spans = spans,
        imageUrl = imageUrl,
        imageDescription = imageDescription,
    )
}

private data class StyledTextWithImage(
    val text: String,
    val spans: List<CdzTextSpan>,
    val imageUrl: String,
    val imageDescription: String,
)

/** Значения ячеек из `user_answer` или `right_answer` сетки. */
fun parseGridValues(answer: JSONObject?): Map<Pair<Int, Int>, CdzGridValue> {
    val cells = answer?.optJSONArray("cells") ?: return emptyMap()
    val result = linkedMapOf<Pair<Int, Int>, CdzGridValue>()
    for (index in 0 until cells.length()) {
        val cell = cells.optJSONObject(index) ?: continue
        val row = cell.optInt("row", index + 1)
        val column = cell.optInt("column", 1)
        if (row < 0 || column < 0) continue

        val optionIds = linkedSetOf<String>()
        cell.visibleString("option_id")?.let(optionIds::add)
        cell.optJSONArray("option_ids")?.let { ids ->
            for (idIndex in 0 until ids.length()) {
                ids.visibleString(idIndex)?.let(optionIds::add)
            }
        }
        cell.optJSONArray("ids")?.let { ids ->
            for (idIndex in 0 until ids.length()) {
                ids.visibleString(idIndex)?.let(optionIds::add)
            }
        }
        val manual = cellText(cell.opt("answer")).trim()
            .takeUnless { it.equals("null", ignoreCase = true) }
            .orEmpty()
        if (optionIds.isEmpty() && manual.isBlank()) continue
        result[row to column] = CdzGridValue(optionIds.toList(), manual)
    }
    return result
}

/** Тело ответа `answer/grid` в формате сервера. */
fun gridAnswer(
    type: String,
    values: Map<Pair<Int, Int>, CdzGridValue>,
    grid: CdzGrid? = null,
): JSONObject {
    val cells = JSONArray()
    values.toSortedMap(compareBy<Pair<Int, Int>>({ it.first }, { it.second }))
        .forEach { (key, value) ->
            if (value.optionIds.isEmpty() && value.manual.isBlank()) return@forEach
            val cell = grid?.cell(key.first, key.second)
            val multi = cell?.multiple == true
            val inputType = cell?.inputType?.takeIf { it.isNotBlank() }
                ?: when {
                    multi -> "cell-input/multi-select"
                    value.optionIds.isNotEmpty() -> "cell-input/single-select"
                    else -> "cell-input/manual-input"
                }
            val out = JSONObject()
                .put("input_type", inputType)
                .put("row", key.first)
                .put("column", key.second)

            if (value.optionIds.isNotEmpty()) {
                if (multi) {
                    out.put("option_ids", JSONArray().apply {
                        value.optionIds.forEach { id -> put(id) }
                    })
                } else {
                    out.put("option_id", value.optionIds.first())
                }
            }
            if (value.manual.isNotBlank()) out.put("answer", value.manual)

            cells.put(out)
        }

    if (cells.length() == 0) return JSONObject()
    return JSONObject()
        .put("@answer_type", type)
        .put("cells", cells)
}

private fun findTable(answer: JSONObject): JSONObject? {
    answer.optJSONObject("table")?.let { return it }
    val options = answer.optJSONArray("options") ?: return null
    for (optionIndex in 0 until options.length()) {
        val option = options.optJSONObject(optionIndex) ?: continue
        val content = option.optJSONArray("content") ?: continue
        for (partIndex in 0 until content.length()) {
            val part = content.optJSONObject(partIndex) ?: continue
            part.optJSONObject("table")?.let { return it }
        }
    }
    return null
}

private fun cellText(value: Any?): String = when (value) {
    null, JSONObject.NULL -> ""
    is JSONArray -> (0 until value.length())
        .mapNotNull { index -> cellText(value.opt(index)).takeIf { it.isNotBlank() } }
        .joinToString("\n")
    is JSONObject -> {
        val type = value.optString("type").trim()
        val atomic = value.optString("atomic_type").trim()
        if (type.startsWith("content/math") || atomic == "math") {
            parseMathContent(value.optString("content").ifBlank { value.optString("text") })
        } else {
            val contentArr = value.optJSONArray("content")
            if (contentArr != null && contentArr.length() > 0) {
                val fromContent = cellText(contentArr)
                fromContent.ifBlank { cellText(value.opt("text")) }
            } else {
                cellText(value.opt("text"))
            }
        }
    }
    is String -> value
    else -> value.toString()
}.trim()

/**
 * Относительные ссылки ЦДЗ приходят и как `/system/...`, и как полный URL.
 * База всегда uchebnik.mos.ru, поэтому school-хелпер здесь не подходит.
 */
fun cdzAbsoluteUrl(raw: String?): String {
    val value = raw?.trim().orEmpty()
    if (value.isBlank()) return ""
    if (value.startsWith("//")) return "https:$value"
    if (value.startsWith("http://") || value.startsWith("https://")) return value
    return "https://uchebnik.mos.ru/${value.trimStart('/')}"
}

/**
 * Границы текстовых блоков inline-задания.
 *
 * `text_styles.position` в ЦДЗ считается от начала своего `text_block_index`,
 * а не от всей склеенной строки. Пропуски (`text_position`) находятся ровно
 * между этими блоками, поэтому их позиции и дают границы.
 */
fun inlineTextBlockStarts(textLength: Int, positions: Iterable<Int>): List<Int> {
    val starts = mutableListOf(0)
    positions.asSequence()
        .filter { it in 0..textLength }
        .sorted()
        .forEach { position ->
            if (starts.last() != position) starts += position
        }
    if (starts.last() != textLength) starts += textLength
    return starts
}

/**
 * Разбирает `text_styles` и обрезает диапазоны по границам текста.
 *
 * [blockStarts] нужен для inline-заданий: в них API нумерует текстовые блоки,
 * и `position` каждого стиля относится к своему блоку. Без этой карты
 * индексы SUB/SUP попадали на случайные буквы и визуально «уплывали» вниз.
 */
fun parseTextSpans(
    text: String,
    styles: JSONArray?,
    blockStarts: List<Int>? = null,
): List<CdzTextSpan> {
    if (text.isEmpty() || styles == null) return emptyList()
    val blocks = blockStarts
        ?.takeIf { it.size >= 2 && it.first() == 0 && it.last() == text.length }
    val result = mutableListOf<CdzTextSpan>()
    for (index in 0 until styles.length()) {
        val style = styles.optJSONObject(index) ?: continue
        val rawStart = style.optInt("position", -1)
        if (rawStart < 0) continue

        val blockIndex = style.optInt("text_block_index", -1)
        val local = if (blockIndex >= 0 && blocks != null && blockIndex < blocks.lastIndex) {
            val blockStart = blocks[blockIndex]
            val blockEnd = blocks[blockIndex + 1]
            val start = blockStart + rawStart
            val end = blockStart + rawStart + style.optInt("offset", 0)
            if (start in blockStart..blockEnd && end >= start) start to end.coerceAtMost(blockEnd) else null
        } else {
            // Старый формат: координаты уже от начала всей строки.
            if (style.has("text_block_index") && blockIndex > 0) null
            else rawStart to rawStart + style.optInt("offset", 0)
        } ?: continue

        var start = local.first.coerceIn(0, text.length)
        var end = local.second.coerceAtLeast(start).coerceIn(0, text.length)
        // API иногда включает в SUB завершающий пробел: "O2 " с offset=2.
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) continue

        val tokens = linkedSetOf<String>()
        val content = style.optJSONArray("content")
        if (content != null) {
            for (tokenIndex in 0 until content.length()) {
                content.optString(tokenIndex).trim()
                    .takeIf { it.isNotBlank() }
                    ?.uppercase()
                    ?.let(tokens::add)
            }
        } else {
            style.optString("content").trim()
                .takeIf { it.isNotBlank() }
                ?.uppercase()
                ?.let(tokens::add)
        }
        if (tokens.isNotEmpty()) result += CdzTextSpan(start, end, tokens)
    }
    return result
}

private data class StyledText(val text: String, val spans: List<CdzTextSpan>)

/**
 * Обрезает внешние пробелы и сдвигает стилевые диапазоны на ту же величину.
 * Для обычного текста это сохраняет визуальную позицию формулы.
 */
private fun trimmedStyledText(raw: String, styles: JSONArray?): StyledText {
    val first = raw.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return StyledText("", emptyList())
    val last = raw.indexOfLast { !it.isWhitespace() }
    val text = raw.substring(first, last + 1)
    val spans = parseTextSpans(raw, styles).mapNotNull { span ->
        val start = (span.start - first).coerceIn(0, text.length)
        val end = (span.end - first).coerceIn(0, text.length)
        if (end > start) span.copy(start = start, end = end) else null
    }
    return StyledText(text, spans)
}

/** Пропуски `answer/inline/choice/single`, `answer/gap/match/text` и `answer/text/line_highlighting/match`. */
fun parseInlineChoices(answer: JSONObject): List<CdzInlineChoice> {
    val positions = answer.optJSONArray("text_position") ?: return emptyList()
    // `answer/gap/match/text` и `answer/text/line_highlighting/match` хранят общий список вариантов в answer.options,
    // а `answer/inline/choice/single` — у каждого пропуска свой список.
    val type = answerType(answer)
    val sharedOptions = if (isGapMatchText(type) || type == "answer/text/line_highlighting/match") {
        parseOptions(answer)
    } else {
        emptyList()
    }
    val result = mutableListOf<CdzInlineChoice>()
    for (index in 0 until positions.length()) {
        val position = positions.optJSONObject(index) ?: continue
        val positionId = position.visibleString("position_id").orEmpty()
        val textId = position.visibleString("text_id").orEmpty()
        val charPosition = position.optInt("position", -1)
        val options = parseOptions(position).ifEmpty { sharedOptions }
        if (positionId.isBlank() || textId.isBlank() || charPosition < 0 || options.isEmpty()) continue
        result += CdzInlineChoice(
            positionId = positionId,
            textId = textId,
            position = charPosition,
            options = options,
        )
    }
    return result
}

/** id вариантов inline-задания: position_id → id. */
fun inlineSelections(answer: JSONObject): Map<String, String> {
    val positions = answer.optJSONArray("text_position_answer") ?: return emptyMap()
    val result = linkedMapOf<String, String>()
    for (index in 0 until positions.length()) {
        val item = positions.optJSONObject(index) ?: continue
        val positionId = item.visibleString("position_id").orEmpty()
        val optionId = item.visibleString("id").orEmpty()
        if (positionId.isNotBlank() && optionId.isNotBlank()) result[positionId] = optionId
    }
    return result
}

/** Тело ответа `answer/inline/choice/single` в формате сервера. */
fun inlineAnswer(type: String, selections: List<CdzInlineSelection>): JSONObject {
    if (selections.isEmpty()) return JSONObject()
    val positions = JSONArray()
    selections.forEach { selection ->
        positions.put(
            JSONObject()
                .put("text_id", selection.textId)
                .put("position_id", selection.positionId)
                .put("id", selection.optionId)
        )
    }
    return JSONObject()
        .put("@answer_type", type)
        .put("text_position_answer", positions)
}

/** true для типов, где ответ выбирается прямо в тексте задания. */
fun isInlineChoice(type: String): Boolean =
    type == "answer/inline/choice/single" ||
        isGapMatchText(type) ||
        type == "answer/text/line_highlighting/match"

/** `answer/gap/match/text` использует общий список вариантов и пропуски в тексте. */
fun isGapMatchText(type: String): Boolean =
    type == "answer/gap/match/text"

/** `answer/gap/text/input`: пропуски в тексте, в которые вводятся буквы или слова. */
fun isGapTextInput(type: String): Boolean =
    type == "answer/gap/text/input"

data class CdzGapInput(
    val positionId: String,
    val textId: String,
    val position: Int,
)

fun parseGapTextInputs(answer: JSONObject): List<CdzGapInput> {
    val positions = answer.optJSONArray("text_position") ?: return emptyList()
    val result = mutableListOf<CdzGapInput>()
    for (index in 0 until positions.length()) {
        val pos = positions.optJSONObject(index) ?: continue
        val positionId = pos.visibleString("position_id").orEmpty()
        val textId = pos.visibleString("text_id").orEmpty()
        val charPos = pos.optInt("position", -1)
        if (positionId.isBlank() || textId.isBlank() || charPos < 0) continue
        result += CdzGapInput(positionId = positionId, textId = textId, position = charPos)
    }
    return result
}

fun gapTextInputSelections(answer: JSONObject?): LinkedHashMap<String, String> {
    val result = LinkedHashMap<String, String>()
    if (answer == null) return result
    val inputs = answer.optJSONArray("text_input_answer") ?: return result
    for (index in 0 until inputs.length()) {
        val item = inputs.optJSONObject(index) ?: continue
        val positionId = item.visibleString("position_id").orEmpty()
        val strings = item.optJSONArray("input_strings")
        val value = when {
            strings != null && strings.length() > 0 -> strings.visibleString(0).orEmpty()
            else -> item.visibleString("string").orEmpty()
        }
        if (positionId.isNotBlank() && value.isNotBlank()) {
            result[positionId] = value
        }
    }
    return result
}

fun gapTextInputAnswer(entries: List<Triple<String, String, String>>): JSONObject {
    val arr = JSONArray()
    entries.forEach { (textId, positionId, value) ->
        if (value.isNotBlank()) {
            arr.put(
                JSONObject()
                    .put("text_id", textId)
                    .put("position_id", positionId)
                    .put("input_strings", JSONArray().put(value))
            )
        }
    }
    if (arr.length() == 0) return JSONObject()
    return JSONObject()
        .put("@answer_type", "answer/gap/text/input")
        .put("text_input_answer", arr)
}

data class CdzOrderGroup(
    val groupId: String,
    val options: List<CdzOption>,
)

fun parseOrderMultiple(answer: JSONObject): List<CdzOrderGroup> {
    val groups = answer.optJSONArray("group_options") ?: return emptyList()
    val result = mutableListOf<CdzOrderGroup>()
    for (i in 0 until groups.length()) {
        val group = groups.optJSONObject(i) ?: continue
        val groupId = group.optString("order_group_id").trim()
        val options = parseOptions(group)
        if (groupId.isNotBlank() && options.isNotEmpty()) {
            result += CdzOrderGroup(groupId = groupId, options = options)
        }
    }
    return result
}

fun orderMultipleSelections(
    answer: JSONObject?,
    groups: List<CdzOrderGroup>,
): LinkedHashMap<String, List<String>> {
    val result = LinkedHashMap<String, List<String>>()
    val rawGroups = answer?.optJSONArray("grouped_options")
    val rawById = LinkedHashMap<String, List<String>>()
    if (rawGroups != null) {
        for (i in 0 until rawGroups.length()) {
            val g = rawGroups.optJSONObject(i) ?: continue
            val id = g.optString("order_group_id").trim()
            val orderArr = g.optJSONArray("ids_order") ?: continue
            val ids = (0 until orderArr.length()).map { orderArr.optString(it) }.filter { it.isNotBlank() }
            if (id.isNotBlank() && ids.isNotEmpty()) rawById[id] = ids
        }
    }
    groups.forEach { group ->
        val validIds = group.options.map { it.id }
        val savedIds = rawById[group.groupId].orEmpty().filter { it in validIds }
        val merged = (savedIds + validIds.filterNot { it in savedIds })
        result[group.groupId] = merged
    }
    return result
}

fun orderMultipleAnswer(grouped: Map<String, List<String>>): JSONObject {
    val arr = JSONArray()
    grouped.forEach { (groupId, ids) ->
        if (ids.isNotEmpty()) {
            arr.put(
                JSONObject()
                    .put("order_group_id", groupId)
                    .put("ids_order", JSONArray(ids))
            )
        }
    }
    if (arr.length() == 0) return JSONObject()
    return JSONObject()
        .put("@answer_type", "answer/order/multiple")
        .put("grouped_options", arr)
}

/** Пары из `answer.match` (source → target). */
fun parseMatch(value: JSONObject?): LinkedHashMap<String, String> {
    val result = LinkedHashMap<String, String>()
    if (value == null) return result
    val match = value.optJSONObject("match") ?: return result
    val keys = match.keys()
    while (keys.hasNext()) {
        val source = keys.next()
        val targets = match.optJSONArray(source) ?: continue
        val target = if (targets.length() > 0) targets.optString(0) else ""
        if (source.isNotBlank() && target.isNotBlank()) result[source] = target
    }
    return result
}

/** Тело ответа `answer/match` в формате сервера. */
fun matchAnswer(pairs: Map<String, String>): JSONObject {
    val match = JSONObject()
    pairs.forEach { (source, target) ->
        match.put(source, JSONArray().put(target))
    }
    return JSONObject()
        .put("@answer_type", "answer/match")
        .put("match", match)
}

/** id, выбранные в single/multiple. */
fun selectedOptionIds(answer: JSONObject): Set<String> {
    val ids = answer.optJSONArray("ids")
    if (ids != null) {
        return (0 until ids.length())
            .mapNotNull { ids.visibleString(it) }
            .toSet()
    }
    return setOfNotNull(answer.visibleString("id"))
}

/** Значение текстового ответа (string/number/free). */
fun textAnswer(answer: JSONObject): String {
    answer.optJSONArray("answers")?.let { answers ->
        val parts = (0 until answers.length()).mapNotNull { i ->
            val strings = answers.optJSONObject(i)?.optJSONArray("strings") ?: return@mapNotNull null
            (0 until strings.length()).firstNotNullOfOrNull { j ->
                strings.visibleString(j)
            }
        }
        if (parts.isNotEmpty()) return parts.joinToString("; ")
    }
    answer.optJSONArray("string")?.let { array ->
        (0 until array.length()).firstNotNullOfOrNull { array.visibleString(it) }?.let { return it }
    }
    answer.optJSONArray("number")?.let { array ->
        (0 until array.length()).firstNotNullOfOrNull { array.visibleString(it) }?.let { return it }
    }
    answer.visibleString("number")?.let { return it }
    return answer.visibleString("string").orEmpty()
}

/** Порядок вариантов answer/order. */
fun orderIds(answer: JSONObject, options: List<CdzOption>): MutableList<String> {
    val saved = answer.optJSONArray("ids_order")
    val result = mutableListOf<String>()
    if (saved != null) {
        for (i in 0 until saved.length()) {
            val id = saved.visibleString(i) ?: continue
            if (options.any { it.id == id }) result += id
        }
    }
    options.forEach { option -> if (option.id !in result) result += option.id }
    return result
}


/** Есть ли в ответе содержательные данные (а не пустая оболочка типа). */
fun hasAnswer(answer: JSONObject): Boolean {
    if (answer.length() <= 1) return false
    answer.optJSONObject("match")?.let { return it.length() > 0 }
    answer.optJSONArray("ids")?.let { ids ->
        return (0 until ids.length()).any { ids.visibleString(it) != null }
    }
    answer.optJSONArray("ids_order")?.let { ids ->
        return (0 until ids.length()).any { ids.visibleString(it) != null }
    }
    answer.optJSONArray("grouped_options")?.let { return it.length() > 0 }
    answer.optJSONArray("answers")?.let { answers ->
        for (i in 0 until answers.length()) {
            val strings = answers.optJSONObject(i)?.optJSONArray("strings") ?: continue
            for (j in 0 until strings.length()) {
                if (strings.visibleString(j) != null) return true
            }
        }
        return false
    }
    answer.optJSONArray("text_position_answer")?.let { return it.length() > 0 }
    answer.optJSONArray("text_input_answer")?.let { inputs ->
        for (i in 0 until inputs.length()) {
            val item = inputs.optJSONObject(i) ?: continue
            val strings = item.optJSONArray("input_strings")
            if (strings != null) {
                for (j in 0 until strings.length()) {
                    if (strings.visibleString(j) != null) return true
                }
            }
            if (item.visibleString("string") != null) return true
        }
        return false
    }
    answer.optJSONArray("groups")?.let { groups ->
        for (i in 0 until groups.length()) {
            val ids = groups.optJSONObject(i)?.optJSONArray("options_ids")
            if (ids != null && (0 until ids.length()).any { ids.visibleString(it) != null }) return true
        }
        return false
    }
    answer.optJSONArray("cells")?.let { cells ->
        for (i in 0 until cells.length()) {
            val cell = cells.optJSONObject(i) ?: continue
            if (cell.visibleString("answer") != null) return true
            if (cell.visibleString("option_id") != null) return true
            cell.optJSONArray("option_ids")?.let { ids ->
                if ((0 until ids.length()).any { ids.visibleString(it) != null }) return true
            }
            cell.optJSONArray("ids")?.let { ids ->
                if ((0 until ids.length()).any { ids.visibleString(it) != null }) return true
            }
        }
        return false
    }
    answer.optJSONObject("cells")?.let {
        return parseTableValues(answer).isNotEmpty()
    }
    answer.optJSONArray("string")?.let { values ->
        for (i in 0 until values.length()) {
            if (values.visibleString(i) != null) return true
        }
        return false
    }
    answer.optJSONArray("number")?.let { values ->
        for (i in 0 until values.length()) {
            if (values.visibleString(i) != null) return true
        }
        return false
    }
    return answer.visibleString("id") != null ||
        answer.visibleString("string") != null ||
        answer.visibleString("number") != null
}

/**
 * Есть ли в payload правильный ответ, который можно показать.
 *
 * Сервер в `JUST_CORRECTNESS` возвращает заглушки `{"id":null}`,
 * `{"ids":[]}`, `{"match":{}}` и `{"cells":{}}`; их нельзя выдавать за ответ.
 */
fun hasVisibleAnswer(answer: JSONObject?): Boolean {
    if (answer == null || answer.length() == 0) return false
    if (answer.visibleString("id") != null) return true
    answer.optJSONArray("ids")?.let { ids ->
        return (0 until ids.length()).any { ids.visibleString(it) != null }
    }
    answer.optJSONArray("options_ids")?.let { ids ->
        return (0 until ids.length()).any { ids.visibleString(it) != null }
    }
    answer.optJSONArray("position_ids")?.let { ids ->
        return (0 until ids.length()).any { ids.visibleString(it) != null }
    }
    answer.optJSONObject("match")?.let { return it.length() > 0 }
    answer.optJSONObject("cells")?.let { return parseTableValues(answer).isNotEmpty() }
    answer.optJSONArray("cells")?.let { return hasAnswer(answer) }
    answer.optJSONArray("groups")?.let { return hasAnswer(answer) }
    answer.optJSONArray("ids_order")?.let { ids ->
        return (0 until ids.length()).any { ids.visibleString(it) != null }
    }
    answer.optJSONArray("grouped_options")?.let { return it.length() > 0 }
    answer.optJSONArray("answers")?.let { answers ->
        for (i in 0 until answers.length()) {
            val strings = answers.optJSONObject(i)?.optJSONArray("strings") ?: continue
            for (j in 0 until strings.length()) {
                if (strings.visibleString(j) != null) return true
            }
        }
        return false
    }
    answer.optJSONArray("text_position_answer")?.let { return it.length() > 0 }
    answer.optJSONArray("text_input_answer")?.let { return hasAnswer(answer) }
    answer.optJSONArray("string")?.let { array ->
        for (index in 0 until array.length()) {
            if (array.visibleString(index) != null) return true
        }
    }
    answer.optJSONArray("number")?.let { array ->
        for (index in 0 until array.length()) {
            if (array.visibleString(index) != null) return true
        }
    }
    if (answer.visibleString("string") != null) return true
    if (answer.visibleString("number") != null) return true
    return false
}
