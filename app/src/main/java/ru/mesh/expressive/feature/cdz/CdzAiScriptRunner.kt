package ru.mesh.expressive.feature.cdz

import org.json.JSONArray
import org.json.JSONObject
import ru.mesh.expressive.data.repository.CdzSolveClient

enum class CdzPromptMode {
    NORMAL,
    SCRIPT,
}

data class CdzExtractedExport(
    val imagesArray: JSONArray,
    val imageTagsByTask: Map<Int, List<String>>,
    val failedLinks: List<String> = emptyList(),
)

data class CdzAiParseResult(
    val answersByTaskId: Map<Long, JSONObject>,
    val totalInScript: Int,
    val warnings: List<String>,
    val error: String? = null,
)

/**
 * Собирает список всех изображений из вопросов, вариантов и таблиц-сеток ЦДЗ.
 */
internal fun collectCdzImages(tasks: List<CdzTask>): CdzExtractedExport {
    val imagesArray = JSONArray()
    val seenImageUrls = linkedSetOf<String>()
    val tagsByTask = LinkedHashMap<Int, MutableList<String>>()

    fun addImage(taskNumber: Int, url: String, tag: String) {
        if (url.isBlank()) return
        val fullUrl = cdzAbsoluteUrl(url)
        if (fullUrl.isBlank()) return
        tagsByTask.getOrPut(taskNumber) { mutableListOf() }.add("$tag ($fullUrl)")
        if (!seenImageUrls.add(fullUrl)) return
        imagesArray.put(
            JSONObject()
                .put("url", fullUrl)
                .put("tag", tag)
        )
    }

    tasks.forEachIndexed { idx, task ->
        val taskNumber = idx + 1
        for (bIdx in 0 until task.question.length()) {
            val block = task.question.optJSONObject(bIdx) ?: continue
            collectBlockImages(block, taskNumber, ::addImage)
            val content = block.optJSONArray("content")
            if (content != null) {
                for (pIdx in 0 until content.length()) {
                    val part = content.optJSONObject(pIdx) ?: continue
                    collectBlockImages(part, taskNumber, ::addImage)
                }
            }
        }
        parseOptions(task.answer).forEachIndexed { oIdx, opt ->
            if (opt.imageUrl.isNotBlank()) {
                val desc = opt.description.ifBlank { opt.label().ifBlank { "Вариант ${indexToLetter(oIdx)}" } }
                addImage(taskNumber, opt.imageUrl, "Задание $taskNumber, вариант ${indexToLetter(oIdx)}: $desc")
            }
        }
        parseGrid(task.answer)?.let { grid ->
            grid.rows.forEach { r ->
                grid.columns.forEach { c ->
                    val cell = grid.cell(r, c)
                    if (cell != null && cell.imageUrl.isNotBlank()) {
                        val desc = cell.imageDescription.ifBlank { "Ячейка $r,$c" }
                        addImage(taskNumber, cell.imageUrl, "Задание $taskNumber ($r,$c): $desc")
                    }
                }
            }
        }
    }

    return CdzExtractedExport(
        imagesArray = imagesArray,
        imageTagsByTask = tagsByTask,
    )
}

/**
 * Генерирует промпт для ИИ (обычный для самостоятельного заполнения или строгий JSON-DSL для автозаполнения).
 */
internal fun buildCdzPromptText(
    title: String,
    tasks: List<CdzTask>,
    mode: CdzPromptMode,
    copiedImagesCount: Int,
    failedImageLinks: List<String>,
    imageTagsByTask: Map<Int, List<String>>,
): String {
    val sb = StringBuilder()
    when (mode) {
        CdzPromptMode.NORMAL -> {
            sb.append("Реши следующие задания из ЦДЗ (тема: ")
            sb.append(title.ifBlank { "ЦДЗ" })
            sb.append("). Дай понятные, точные ответы по каждому номеру.\n\n")
        }
        CdzPromptMode.SCRIPT -> {
            sb.append("Реши задания из ЦДЗ (тема: ")
            sb.append(title.ifBlank { "ЦДЗ" })
            sb.append(") и верни JSON со СВОИМИ РЕШЁННЫМИ ОТВЕТАМИ для автозаполнения.\n")
            sb.append("Никаких заглушек: сначала прочитай вопрос и варианты каждого задания, затем вычисли правильный ответ и запиши его в поле \"answer\".\n")
            sb.append("Выводи только валидный JSON (можно внутри ```json ... ```).\n\n")
            sb.append("СТРУКТУРА JSON:\n")
            sb.append("{\n")
            sb.append("  \"answers\": [\n")
            sb.append("    { \"task\": <номер_задания>, \"answer\": <вычисленный_ответ> }\n")
            sb.append("  ]\n")
            sb.append("}\n\n")
            sb.append("ТИПЫ ПОЛЯ \"answer\":\n")
            sb.append("- single: строка с одной буквой верного варианта (например \"<буква>\")\n")
            sb.append("- multiple: массив букв всех верных вариантов (например [\"<буква1>\", \"<буква2>\"])\n")
            sb.append("- number: число (например 42 или 3.14)\n")
            sb.append("- number/interval: строка интервала (например \"[x; y)\")\n")
            sb.append("- string / free: строка с текстом ответа\n")
            sb.append("- order / order/multiple: массив букв в нужном порядке (или {\"G1\": [...], \"G2\": [...]})\n")
            sb.append("- match: объект {\"<буква_слева>\": \"<номер_справа>\", ...}\n")
            sb.append("- groups: объект {\"G1\": [\"<буква>\", ...], \"G2\": [...]}\n")
            sb.append("- inline / gap (выбор в тексте): объект {\"<номер_пропуска>\": \"<буква>\", ...}\n")
            sb.append("- gap/text/input (ввод в пропуски): объект {\"<номер_пропуска>\": \"<текст>\", ...}\n")
            sb.append("- table (таблица): объект {\"<строка>,<столбец>\": \"<текст>\"} — ключи ровно как в подсказках [ввод r,c] (нумерация строк и столбцов с 0, например \"0,1\"). Заполняй ВСЕ ячейки [ввод ...].\n")
            sb.append("- grid (сетка): объект {\"<строка>,<столбец>\": \"<буква>\"} — ключи ровно как в подсказках [выбор r,c]/[ввод r,c] (например \"1,2\"). Для ячейки с выбором укажи букву варианта (или массив букв, если можно выбрать несколько), для ручного ввода — текст. Заполняй ВСЕ ячейки для ввода.\n\n")
            sb.append("ВАЖНО: для table/grid нельзя возвращать пустой объект или пропускать задание — координаты бери из подсказок задания, а не придумывай свою нумерацию.\n\n")
        }
    }

    if (copiedImagesCount > 0) {
        sb.append("[ВНИМАНИЕ: К этому сообщению прикреплены изображения ($copiedImagesCount шт.) из заданий, соотнеси их по меткам к номерам заданий.]\n\n")
    }
    if (failedImageLinks.isNotEmpty()) {
        sb.append("Ссылки на изображения, которые не удалось прикрепить автоматически:\n")
        failedImageLinks.forEach { sb.append("- ").append(it).append('\n') }
        sb.append('\n')
    }

    sb.append("=== ЗАДАНИЯ ===\n\n")

    tasks.forEachIndexed { idx, task ->
        val taskNumber = idx + 1
        sb.append("Задание $taskNumber [${shortTypeHint(task.type)}]:\n")

        val questionText = extractQuestionText(task)
        if (questionText.isNotBlank()) {
            sb.append(questionText).append('\n')
        }

        imageTagsByTask[taskNumber]?.forEach { tag ->
            sb.append("  [Изображение: ").append(tag).append("]\n")
        }

        val parsedOptions = parseOptions(task.answer)
        when {
            task.type == "answer/match" ||
                task.type == "answer/match/timeline" ||
                task.type == "answer/match/rebus" -> {
                val left = parsedOptions.filter { it.source }
                val right = parsedOptions.filterNot { it.source }
                sb.append("  Левый столбец:\n")
                left.forEachIndexed { i, opt ->
                    sb.append("    ").append(indexToLetter(i)).append(") ").append(optionDesc(opt)).append('\n')
                }
                sb.append("  Правый столбец:\n")
                right.forEachIndexed { i, opt ->
                    sb.append("    ").append(i + 1).append(") ").append(optionDesc(opt)).append('\n')
                }
                if (mode == CdzPromptMode.SCRIPT) {
                    val lastLeft = if (left.isNotEmpty()) indexToLetter(left.lastIndex) else "a"
                    val maxRight = right.size.coerceAtLeast(1)
                    sb.append("  Тип answer: словарь вида {\"<буква a..$lastLeft>\": \"<номер 1..$maxRight>\", ...}\n")
                }
            }
            task.type == "answer/groups" -> {
                val groups = parsedOptions.filter { it.isGroup }
                val items = parsedOptions.filterNot { it.isGroup }
                sb.append("  Группы:\n")
                groups.forEachIndexed { i, opt ->
                    sb.append("    G").append(i + 1).append(": ").append(optionDesc(opt)).append('\n')
                }
                sb.append("  Элементы:\n")
                items.forEachIndexed { i, opt ->
                    sb.append("    ").append(indexToLetter(i)).append(") ").append(optionDesc(opt)).append('\n')
                }
                if (mode == CdzPromptMode.SCRIPT) {
                    val lastItem = if (items.isNotEmpty()) indexToLetter(items.lastIndex) else "a"
                    val gList = groups.indices.joinToString(", ") { "\"G${it + 1}\": [\"<буквы a..$lastItem>\"]" }
                    sb.append("  Тип answer: словарь {$gList}\n")
                }
            }
            isInlineChoice(task.type) -> {
                val gaps = parseInlineChoices(task.answer)
                if (gaps.isNotEmpty()) {
                    gaps.forEachIndexed { gIdx, choice ->
                        sb.append("  Пропуск ").append(gIdx + 1).append(": ")
                        val optsLine = choice.options.mapIndexed { oIdx, opt ->
                            "${indexToLetter(oIdx)}) ${optionDesc(opt)}"
                        }.joinToString(" | ")
                        sb.append(optsLine).append('\n')
                    }
                    if (mode == CdzPromptMode.SCRIPT) {
                        val gHints = gaps.indices.joinToString(", ") { "\"${it + 1}\": \"<буква>\"" }
                        sb.append("  Тип answer: словарь {$gHints}\n")
                    }
                } else if (parsedOptions.isNotEmpty()) {
                    sb.append("  Варианты:\n")
                    parsedOptions.forEachIndexed { i, opt ->
                        sb.append("    ").append(indexToLetter(i)).append(") ").append(optionDesc(opt)).append('\n')
                    }
                }
            }
            isGapTextInput(task.type) -> {
                val gaps = parseGapTextInputs(task.answer)
                sb.append("  Пропуски для ввода: ").append(gaps.size).append(" шт.\n")
                if (mode == CdzPromptMode.SCRIPT && gaps.isNotEmpty()) {
                    val gHints = gaps.indices.joinToString(", ") { "\"${it + 1}\": \"<текст>\"" }
                    sb.append("  Тип answer: словарь {$gHints}\n")
                }
            }
            task.type == "answer/order/multiple" -> {
                val groups = parseOrderMultiple(task.answer)
                groups.forEachIndexed { gIdx, group ->
                    sb.append("  Цепочка G").append(gIdx + 1).append(": ")
                    val optsLine = group.options.mapIndexed { oIdx, opt ->
                        "${indexToLetter(oIdx)}) ${optionDesc(opt)}"
                    }.joinToString(" | ")
                    sb.append(optsLine).append('\n')
                }
                if (mode == CdzPromptMode.SCRIPT && groups.isNotEmpty()) {
                    val gHints = groups.indices.joinToString(", ") { gIdx ->
                        val lastL = indexToLetter(groups[gIdx].options.lastIndex.coerceAtLeast(0))
                        "\"G${gIdx + 1}\": [\"<буквы a..$lastL>\"]"
                    }
                    sb.append("  Тип answer: словарь {$gHints}\n")
                }
            }
            task.type == "answer/table" -> {
                parseTable(task.answer)?.let { table ->
                    sb.append("  Таблица (координаты строка,столбец от 0):\n")
                    val inputCoords = mutableListOf<String>()
                    for (r in 0 until table.rows) {
                        val cols = mutableListOf<String>()
                        for (c in 0 until table.columns) {
                            if (table.isInput(r, c)) {
                                val coord = "$r,$c"
                                inputCoords += coord
                                cols += "[ввод $coord]"
                            } else {
                                cols += table.value(r, c).ifBlank { "-" }
                            }
                        }
                        sb.append("    ").append(cols.joinToString(" | ")).append('\n')
                    }
                    if (mode == CdzPromptMode.SCRIPT && inputCoords.isNotEmpty()) {
                        sb.append("  Заполни все ячейки [ввод ...]. Ответ — объект с ключами \"строка,столбец\" (с 0), например {\"${inputCoords.first()}\": \"<ответ>\"}.\n")
                        sb.append("  Тип answer: словарь {${inputCoords.joinToString(", ") { "\"$it\": \"<ответ>\"" }}}\n")
                    }
                }
            }
            task.type == "answer/grid" -> {
                parseGrid(task.answer)?.let { grid ->
                    sb.append("  Сетка:\n")
                    val formatHints = mutableListOf<String>()
                    grid.rows.forEach { r ->
                        val rowStr = grid.columns.joinToString(" | ") { c ->
                            val cell = grid.cell(r, c)
                            when {
                                cell == null -> "-"
                                cell.input -> {
                                    val coord = "$r,$c"
                                    if (cell.options.isNotEmpty()) {
                                        val optsStr = cell.options.mapIndexed { i, o ->
                                            "${indexToLetter(i)}) ${optionDesc(o)}"
                                        }.joinToString(", ")
                                        val lastOpt = indexToLetter(cell.options.lastIndex)
                                        formatHints += "\"$coord\": ${if (cell.multiple) "[\"<буквы a..$lastOpt>\"]" else "\"<буква a..$lastOpt>\""}"
                                        "[выбор $coord: $optsStr]"
                                    } else {
                                        formatHints += "\"$coord\": \"<текст>\""
                                        "[ввод $coord]"
                                    }
                                }
                                cell.imageUrl.isNotBlank() && cell.text.isBlank() -> "[фото $r,$c]"
                                else -> cell.text.ifBlank { "-" }
                            }
                        }
                        sb.append("    ").append(rowStr).append('\n')
                    }
                    if (mode == CdzPromptMode.SCRIPT && formatHints.isNotEmpty()) {
                        sb.append("  Заполни все ячейки [выбор ...]/[ввод ...]. Ключи бери ровно из подсказок (\"строка,столбец\"), для выбора — буква варианта (a, b, ...) или массив букв, для ввода — текст.\n")
                        sb.append("  Тип answer: словарь {${formatHints.joinToString(", ")}}\n")
                    }
                }
            }
            parsedOptions.isNotEmpty() -> {
                sb.append("  Варианты:\n")
                parsedOptions.forEachIndexed { i, opt ->
                    sb.append("    ").append(indexToLetter(i)).append(") ").append(optionDesc(opt)).append('\n')
                }
                if (mode == CdzPromptMode.SCRIPT) {
                    val lastLetter = indexToLetter(parsedOptions.lastIndex)
                    val hint = when (task.type) {
                        "answer/multiple" -> "массив из верных букв (диапазон a..$lastLetter)"
                        "answer/order" -> "массив всех букв a..$lastLetter в правильном порядке"
                        else -> "одна верная буква из диапазона a..$lastLetter"
                    }
                    sb.append("  Тип answer: $hint\n")
                }
            }
            else -> {
                if (mode == CdzPromptMode.SCRIPT) {
                    val hint = when (task.type) {
                        "answer/number" -> "одно число (int/float)"
                        "answer/number/interval" -> "строка интервала (например \"[x; y)\")"
                        else -> "строка с ответом"
                    }
                    sb.append("  Тип answer (ввод): $hint\n")
                }
            }
        }
        sb.append('\n')
    }

    return sb.toString().trim()
}

/**
 * Разбирает сгенерированный нейросетью JSON-скрипт и переводит ответы в нативный формат API МЭШ.
 */
internal fun parseAiScriptResponse(rawScript: String, tasks: List<CdzTask>): CdzAiParseResult {
    val jsonText = extractJsonPayload(rawScript)
    if (jsonText.isNullOrBlank()) {
        return CdzAiParseResult(
            answersByTaskId = emptyMap(),
            totalInScript = 0,
            warnings = emptyList(),
            error = "В тексте не найден валидный JSON. Проверьте формат ответа нейросети.",
        )
    }

    val entries = parseScriptEntries(jsonText)
    if (entries == null) {
        return CdzAiParseResult(
            answersByTaskId = emptyMap(),
            totalInScript = 0,
            warnings = emptyList(),
            error = "Не удалось прочитать JSON-структуру. Ожидается {\"answers\": [{\"task\": 1, \"answer\": ...}]}.",
        )
    }

    val result = LinkedHashMap<Long, JSONObject>()
    val warnings = mutableListOf<String>()

    entries.forEach { (taskNum, rawValue) ->
        if (taskNum !in 1..tasks.size) {
            warnings += "Задание $taskNum: такого номера нет в тесте"
            return@forEach
        }
        val task = tasks[taskNum - 1]
        if (rawValue == null || rawValue == JSONObject.NULL) {
            warnings += "Задание $taskNum: пустой ответ"
            return@forEach
        }
        val (built, errorMsg) = convertTaskAnswer(taskNum, task, rawValue)
        if (built != null && hasAnswer(built)) {
            result[task.id] = built
        } else {
            warnings += errorMsg ?: "Задание $taskNum: не удалось распознать ответ"
        }
    }

    if (result.isEmpty() && warnings.isEmpty()) {
        return CdzAiParseResult(
            answersByTaskId = emptyMap(),
            totalInScript = 0,
            warnings = emptyList(),
            error = "В скрипте не найдено ни одного ответа.",
        )
    }

    return CdzAiParseResult(
        answersByTaskId = result,
        totalInScript = entries.size,
        warnings = warnings,
    )
}

private fun parseScriptEntries(jsonText: String): List<Pair<Int, Any?>>? {
    val trimmed = jsonText.trim()
    val items = mutableListOf<Pair<Int, Any?>>()

    if (trimmed.startsWith("[")) {
        val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val num = extractTaskNumber(obj) ?: (i + 1)
            val ans = obj.opt("answer") ?: obj.opt("value") ?: obj.opt("ans")
            items += num to ans
        }
        return items
    }

    if (trimmed.startsWith("{")) {
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val arr = obj.optJSONArray("answers")
            ?: obj.optJSONArray("tasks")
            ?: obj.optJSONArray("solutions")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val entry = arr.optJSONObject(i) ?: continue
                val num = extractTaskNumber(entry) ?: (i + 1)
                val ans = entry.opt("answer") ?: entry.opt("value") ?: entry.opt("ans")
                items += num to ans
            }
            return items
        }

        // Вариант карты {"1": ..., "2": ...}
        val keys = obj.keys()
        var foundNumericKey = false
        while (keys.hasNext()) {
            val key = keys.next()
            val num = key.trim().toIntOrNull()
            if (num != null) {
                foundNumericKey = true
                items += num to obj.opt(key)
            }
        }
        if (foundNumericKey) {
            return items.sortedBy { it.first }
        }
    }

    return null
}

private fun extractTaskNumber(obj: JSONObject): Int? {
    val raw = obj.opt("task") ?: obj.opt("number") ?: obj.opt("num") ?: obj.opt("index")
    return when (raw) {
        is Number -> raw.toInt()
        is String -> raw.trim().toIntOrNull()
        else -> null
    }
}

private fun extractJsonPayload(raw: String): String? {
    val fenced = Regex("```(?:json|javascript|typescript|ts|js)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
        .findAll(raw)
        .map { it.groupValues[1].trim() }
        .firstOrNull { it.startsWith("{") || it.startsWith("[") }
    if (fenced != null) return fenced

    val startObj = raw.indexOf('{')
    val startArr = raw.indexOf('[')
    val start = when {
        startObj >= 0 && startArr >= 0 -> minOf(startObj, startArr)
        startObj >= 0 -> startObj
        startArr >= 0 -> startArr
        else -> return null
    }
    val openChar = raw[start]
    val closeChar = if (openChar == '{') '}' else ']'

    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until raw.length) {
        val ch = raw[i]
        if (escaped) {
            escaped = false
            continue
        }
        if (ch == '\\' && inString) {
            escaped = true
            continue
        }
        if (ch == '"') {
            inString = !inString
            continue
        }
        if (!inString) {
            if (ch == openChar) depth++
            else if (ch == closeChar) {
                depth--
                if (depth == 0) {
                    return raw.substring(start, i + 1)
                }
            }
        }
    }
    return null
}

private fun convertTaskAnswer(
    taskNum: Int,
    task: CdzTask,
    raw: Any,
): Pair<JSONObject?, String?> {
    val options = parseOptions(task.answer)
    return when {
        task.type == "answer/single" -> {
            val picked = when (raw) {
                is JSONArray -> if (raw.length() > 0) raw.opt(0) else null
                else -> raw
            }
            val opt = resolveOption(picked, options)
                ?: return null to "Задание $taskNum: вариант '$picked' не найден"
            JSONObject()
                .put("@answer_type", task.type)
                .put("id", opt.id) to null
        }
        task.type == "answer/multiple" -> {
            val arr = toItemList(raw)
            val ids = arr.mapNotNull { resolveOption(it, options)?.id }.distinct()
            if (ids.isEmpty()) {
                return null to "Задание $taskNum: ни один из вариантов не распознан"
            }
            JSONObject()
                .put("@answer_type", task.type)
                .put("ids", JSONArray(ids)) to null
        }
        task.type == "answer/free" -> {
            val text = rawToString(raw).trim()
            if (text.isBlank()) return null to "Задание $taskNum: пустой текстовый ответ"
            JSONObject()
                .put("@answer_type", task.type)
                .put("string", text)
                .put("files", JSONArray()) to null
        }
        task.type == "answer/number" -> {
            val parsedNum = parseFlexibleNumber(rawToString(raw))
                ?: return null to "Задание $taskNum: '${rawToString(raw).trim()}' не является числом"
            val outNum: Any = if (parsedNum % 1.0 == 0.0) parsedNum.toLong() else parsedNum
            JSONObject()
                .put("@answer_type", task.type)
                .put("number", JSONArray().put(outNum)) to null
        }
        task.type == "answer/number/interval" -> {
            val text = rawToString(raw).trim()
            if (text.isBlank()) return null to "Задание $taskNum: пустой интервал"
            JSONObject()
                .put("@answer_type", task.type)
                .put("number", text) to null
        }
        task.type == "answer/string" -> {
            val text = when (raw) {
                is JSONArray -> (0 until raw.length()).firstNotNullOfOrNull {
                    raw.opt(it)?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() }
                }
                else -> rawToString(raw).trim().takeIf { it.isNotEmpty() }
            } ?: return null to "Задание $taskNum: пустой строковый ответ"
            JSONObject()
                .put("@answer_type", task.type)
                .put("string", JSONArray().put(text))
                .put("caseSensitive", false) to null
        }
        task.type == "answer/string/multiple" -> {
            val strings = when (raw) {
                is JSONArray -> (0 until raw.length()).mapNotNull {
                    raw.opt(it)?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() }
                }
                else -> listOfNotNull(rawToString(raw).trim().takeIf { it.isNotEmpty() })
            }
            if (strings.isEmpty()) return null to "Задание $taskNum: пустой строковый ответ"
            val answersArr = JSONArray()
            strings.forEachIndexed { idx, s ->
                answersArr.put(
                    JSONObject()
                        .put("id", java.util.UUID.randomUUID().toString())
                        .put("strings", JSONArray().put(s))
                        .put("num", idx)
                        .put("group", 0)
                )
            }
            JSONObject()
                .put("@answer_type", task.type)
                .put("answers", answersArr)
                .put("case_sensitive", false)
                .put("with_order", false) to null
        }
        task.type == "answer/order" -> {
            val items = toItemList(raw)
            val resolved = items.mapNotNull { resolveOption(it, options)?.id }.distinct().toMutableList()
            if (resolved.isEmpty()) {
                return null to "Задание $taskNum: не удалось распознать порядок элементов"
            }
            // Если модель пропустила хвост, сохраняем оставшиеся элементы в исходном порядке
            options.forEach { opt ->
                if (opt.id !in resolved) resolved += opt.id
            }
            JSONObject()
                .put("@answer_type", task.type)
                .put("ids_order", JSONArray(resolved)) to null
        }
        task.type == "answer/match" ||
            task.type == "answer/match/timeline" ||
            task.type == "answer/match/rebus" -> {
            val left = options.filter { it.source }
            val right = options.filterNot { it.source }
            val obj = toMatchObject(raw, left)
                ?: return null to "Задание $taskNum: для сопоставления ожидается JSON-объект {\"a\": \"1\"}"
            val pairs = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val leftKey = keys.next()
                val rightVal = obj.opt(leftKey)
                val leftOpt = resolveOption(leftKey, left) ?: continue
                val rightOpt = resolveOption(rightVal, right) ?: continue
                pairs[leftOpt.id] = rightOpt.id
            }
            if (pairs.isEmpty()) {
                return null to "Задание $taskNum: не удалось сопоставить ни одну пару"
            }
            matchAnswer(pairs).put("@answer_type", task.type) to null
        }
        task.type == "answer/groups" -> {
            val groups = options.filter { it.isGroup }
            val items = options.filterNot { it.isGroup }
            val obj = raw as? JSONObject
                ?: return null to "Задание $taskNum: для групп ожидается JSON-объект {\"G1\": [\"a\"]}"
            val out = JSONArray()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val gKey = keys.next()
                val groupOpt = resolveGroup(gKey, groups) ?: continue
                val assigned = toItemList(obj.opt(gKey))
                    .mapNotNull { resolveOption(it, items)?.id }
                    .distinct()
                if (assigned.isNotEmpty()) {
                    out.put(
                        JSONObject()
                            .put("group_id", groupOpt.id)
                            .put("options_ids", JSONArray(assigned))
                    )
                }
            }
            if (out.length() == 0) {
                return null to "Задание $taskNum: не распознано ни одной группы"
            }
            JSONObject()
                .put("@answer_type", task.type)
                .put("groups", out) to null
        }
        isInlineChoice(task.type) -> {
            val gaps = parseInlineChoices(task.answer)
            if (gaps.isEmpty()) return null to "Задание $taskNum: пропуски не найдены"
            val selections = mutableListOf<CdzInlineSelection>()
            when (raw) {
                is JSONObject -> {
                    val keys = raw.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val gapIdx = k.trim().toIntOrNull()?.minus(1)
                        val gap = if (gapIdx != null && gapIdx in gaps.indices) gaps[gapIdx]
                        else gaps.firstOrNull { it.positionId == k }
                        if (gap != null) {
                            val opt = resolveOption(raw.opt(k), gap.options) ?: continue
                            selections += CdzInlineSelection(gap.textId, gap.positionId, opt.id)
                        }
                    }
                }
                is JSONArray -> {
                    gaps.forEachIndexed { idx, gap ->
                        if (idx < raw.length()) {
                            val opt = resolveOption(raw.opt(idx), gap.options)
                            if (opt != null) {
                                selections += CdzInlineSelection(gap.textId, gap.positionId, opt.id)
                            }
                        }
                    }
                }
                else -> return null to "Задание $taskNum: для пропусков ожидается объект {\"1\": \"a\"} или массив"
            }
            if (selections.isEmpty()) {
                return null to "Задание $taskNum: не удалось сопоставить ответы к пропускам"
            }
            inlineAnswer(task.type, selections) to null
        }
        isGapTextInput(task.type) -> {
            val gaps = parseGapTextInputs(task.answer)
            if (gaps.isEmpty()) return null to "Задание $taskNum: пропуски для ввода не найдены"
            val entries = mutableListOf<Triple<String, String, String>>()
            when (raw) {
                is JSONObject -> {
                    val keys = raw.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val gapIdx = k.trim().toIntOrNull()?.minus(1)
                        val gap = if (gapIdx != null && gapIdx in gaps.indices) gaps[gapIdx]
                        else gaps.firstOrNull { it.positionId == k }
                        if (gap != null) {
                            val text = rawToString(raw.opt(k)).trim()
                            if (text.isNotEmpty()) {
                                entries += Triple(gap.textId, gap.positionId, text)
                            }
                        }
                    }
                }
                is JSONArray -> {
                    gaps.forEachIndexed { idx, gap ->
                        if (idx < raw.length()) {
                            val text = rawToString(raw.opt(idx)).trim()
                            if (text.isNotEmpty()) {
                                entries += Triple(gap.textId, gap.positionId, text)
                            }
                        }
                    }
                }
                else -> return null to "Задание $taskNum: для пропусков ввода ожидается объект {\"1\": \"текст\"} или массив"
            }
            if (entries.isEmpty()) {
                return null to "Задание $taskNum: ни один пропуск не заполнен"
            }
            gapTextInputAnswer(entries) to null
        }
        task.type == "answer/order/multiple" -> {
            val groups = parseOrderMultiple(task.answer)
            if (groups.isEmpty()) return null to "Задание $taskNum: цепочки не найдены"
            val obj = raw as? JSONObject
                ?: return null to "Задание $taskNum: ожидается объект {\"G1\": [\"a\", ...]}"
            val grouped = LinkedHashMap<String, List<String>>()
            groups.forEachIndexed { idx, group ->
                val rawList = obj.opt("G${idx + 1}") ?: obj.opt("${idx + 1}") ?: obj.opt(group.groupId)
                val items = toItemList(rawList)
                val resolved = items.mapNotNull { resolveOption(it, group.options)?.id }.distinct().toMutableList()
                if (resolved.isNotEmpty()) {
                    group.options.forEach { opt ->
                        if (opt.id !in resolved) resolved += opt.id
                    }
                    grouped[group.groupId] = resolved
                }
            }
            if (grouped.isEmpty()) {
                return null to "Задание $taskNum: не распознано ни одной цепочки"
            }
            orderMultipleAnswer(grouped) to null
        }
        task.type == "answer/table" -> {
            val table = parseTable(task.answer)
                ?: return null to "Задание $taskNum: таблица не найдена"
            val entries = extractCellEntries(raw)
            val example = tableExampleCoord(table)
            if (entries.isEmpty()) {
                return null to "Задание $taskNum: для таблицы ожидается объект {\"строка,столбец\": \"ответ\"}, например {\"$example\": \"ответ\"} (координаты от 0)"
            }
            val direct = tableValuesFromEntries(table, entries, shift = 0)
            val shifted = tableValuesFromEntries(table, entries, shift = 1)
            val hasZero = entries.any { it.row == 0 || it.column == 0 }
            val values = when {
                hasZero && direct.isNotEmpty() -> direct
                shifted.size > direct.size -> shifted
                direct.isNotEmpty() -> direct
                shifted.isNotEmpty() -> shifted
                else -> direct
            }
            if (values.isEmpty()) {
                return null to "Задание $taskNum: ни одна ячейка таблицы не заполнена (получено значений: ${entries.size}; нужны координаты ячеек [ввод ...] в формате \"строка,столбец\", например \"$example\")"
            }
            tableAnswer(task.type, values) to null
        }
        task.type == "answer/grid" -> {
            val grid = parseGrid(task.answer)
                ?: return null to "Задание $taskNum: сетка не найдена"
            val entries = extractCellEntries(raw)
            val example = gridExampleKey(grid)
            if (entries.isEmpty()) {
                return null to "Задание $taskNum: для сетки ожидается объект {\"строка,столбец\": \"буква или текст\"}, например {\"$example\": \"a\"}"
            }
            val direct = gridValuesFromEntries(grid, entries, GridCoordMode.DIRECT)
            val zeroBased = gridValuesFromEntries(grid, entries, GridCoordMode.ZERO_BASED_INDEX)
            val ordinal = gridValuesFromEntries(grid, entries, GridCoordMode.ONE_BASED_INDEX)
            val hasZero = entries.any { it.row == 0 || it.column == 0 }
            val values = when {
                hasZero && zeroBased.isNotEmpty() -> zeroBased
                direct.isNotEmpty() && direct.size >= zeroBased.size && direct.size >= ordinal.size -> direct
                ordinal.isNotEmpty() && ordinal.size > zeroBased.size -> ordinal
                zeroBased.isNotEmpty() -> zeroBased
                ordinal.isNotEmpty() -> ordinal
                else -> direct
            }
            if (values.isEmpty()) {
                return null to "Задание $taskNum: ни одна ячейка сетки не заполнена (получено значений: ${entries.size}; нужны координаты ячеек [выбор ...]/[ввод ...] в формате \"строка,столбец\", например \"$example\")"
            }
            gridAnswer(task.type, values, grid) to null
        }
        else -> null to "Задание $taskNum: тип '${task.type}' пока не поддерживается автозаполнением"
    }
}

private fun toItemList(raw: Any?): List<Any?> = when (raw) {
    null, JSONObject.NULL -> emptyList()
    is JSONArray -> (0 until raw.length()).map { raw.opt(it) }
    is JSONObject -> {
        val out = mutableListOf<Any?>()
        val keys = raw.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = raw.opt(k)
            if (v == true || v.toString().equals("true", ignoreCase = true)) out += k
        }
        out
    }
    is String -> {
        val t = raw.trim()
        when {
            t.isEmpty() -> emptyList()
            t.startsWith("[") -> runCatching { JSONArray(t) }.getOrNull()?.let { arr ->
                (0 until arr.length()).map { arr.opt(it) }
            } ?: listOf(t)
            t.contains(';') || t.contains('\n') -> t.split(Regex("[;\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
            t.contains(',') -> t.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            t.length in 2..6 && t.all { it in 'a'..'z' || it in 'A'..'Z' || it in 'а'..'я' || it in 'А'..'Я' } ->
                t.map { it.toString() }
            else -> listOf(t)
        }
    }
    else -> listOf(raw)
}

private fun toMatchObject(raw: Any?, leftOptions: List<CdzOption>): JSONObject? {
    when (raw) {
        is JSONObject -> return raw
        is JSONArray -> {
            val obj = JSONObject()
            for (i in 0 until raw.length()) {
                val item = raw.opt(i)
                when (item) {
                    is JSONArray -> if (item.length() >= 2) {
                        obj.put(item.opt(0)?.toString().orEmpty(), item.opt(1))
                    }
                    is JSONObject -> {
                        val l = item.opt("left") ?: item.opt("source") ?: item.opt("key")
                        val r = item.opt("right") ?: item.opt("target") ?: item.opt("value")
                        if (l != null && r != null) {
                            obj.put(l.toString(), r)
                        } else {
                            val ks = item.keys()
                            while (ks.hasNext()) {
                                val k = ks.next()
                                obj.put(k, item.opt(k))
                            }
                        }
                    }
                    else -> {
                        val s = item?.toString()?.trim().orEmpty()
                        val m = Regex("""^([A-Za-zА-Яа-я0-9]+)\s*(?:->|→|[-:=])\s*(.+)$""").find(s)
                        if (m != null) {
                            obj.put(m.groupValues[1].trim(), m.groupValues[2].trim())
                        } else if (i in leftOptions.indices && s.isNotBlank()) {
                            obj.put(leftOptions[i].id, s)
                        }
                    }
                }
            }
            return obj.takeIf { it.length() > 0 }
        }
        is String -> {
            val t = raw.trim()
            if (t.isBlank()) return null
            if (t.startsWith("{")) return runCatching { JSONObject(t) }.getOrNull()
            if (t.startsWith("[")) return runCatching { JSONArray(t) }.getOrNull()?.let { toMatchObject(it, leftOptions) }
            val obj = JSONObject()
            t.split(Regex("[,;\n]+")).forEach { part ->
                val m = Regex("""^([A-Za-zА-Яа-я0-9]+)\s*(?:->|→|[-:=])\s*(.+)$""").find(part.trim())
                if (m != null) obj.put(m.groupValues[1].trim(), m.groupValues[2].trim())
            }
            return obj.takeIf { it.length() > 0 }
        }
        else -> return null
    }
}

private fun parseFlexibleNumber(raw: String): Double? {
    var text = raw.trim()
        .replace('−', '-')
        .replace('–', '-')
        .replace('\u00A0', ' ')
        .replace(',', '.')
    if (text.isBlank()) return null
    text = text.replace(Regex("""^[A-Za-zА-Яа-я]+\s*=\s*"""), "").trim()
    val frac = Regex("""^(-?\d+(?:\.\d+)?)\s*/\s*(\d+(?:\.\d+)?)$""").find(text)
    if (frac != null) {
        val num = frac.groupValues[1].toDoubleOrNull()
        val den = frac.groupValues[2].toDoubleOrNull()
        if (num != null && den != null && den != 0.0) return num / den
    }
    val compact = text.replace(" ", "")
    compact.toDoubleOrNull()?.let { return it }
    val numMatch = Regex("""-?\d+(?:\.\d+)?""").find(compact)
    return numMatch?.value?.toDoubleOrNull()
}

private fun rawToString(raw: Any?): String = when (raw) {
    null, JSONObject.NULL -> ""
    is Number -> {
        val d = raw.toDouble()
        if (d % 1.0 == 0.0) raw.toLong().toString() else raw.toString()
    }
    is JSONArray -> (0 until raw.length()).joinToString("; ") { rawToString(raw.opt(it)) }
    else -> raw.toString()
}

private fun normalizeOptionText(value: String): String =
    value.trim()
        .replace('\u00A0', ' ')
        .replace('−', '-')
        .replace('–', '-')
        .replace(Regex("""\s+"""), " ")

private fun resolveOption(raw: Any?, options: List<CdzOption>): CdzOption? {
    if (raw == null || raw == JSONObject.NULL || options.isEmpty()) return null
    val rawText = if (raw is Number) {
        val d = raw.toDouble()
        if (d % 1.0 == 0.0) raw.toLong().toString() else raw.toString()
    } else {
        raw.toString()
    }
    val token = normalizeOptionText(rawText)
    if (token.isBlank()) return null

    // Точный ID
    options.firstOrNull { it.id == token }?.let { return it }

    // Сначала проверяем совпадение по тексту варианта (чтобы число "2" в вариантах "2", "5", "10" выбрало "2", а не 2-й элемент)
    options.firstOrNull { normalizeOptionText(it.label()).equals(token, ignoreCase = true) }?.let { return it }
    options.firstOrNull { normalizeOptionText(it.description).equals(token, ignoreCase = true) }?.let { return it }

    // Буква ("a", "b", "a)", "а", "б") или ведущий маркер ("a) текст", "1. текст")
    val cleanToken = token.trimEnd(')', '.', ':').trim().lowercase()
    letterToIndex(cleanToken)?.let { idx ->
        if (idx in options.indices) return options[idx]
    }
    val prefixMatch = Regex("""^([A-Za-zА-Яа-я]|\d+)[).:]\s*(.+)$""").find(token)
    if (prefixMatch != null) {
        val marker = prefixMatch.groupValues[1].lowercase()
        val body = normalizeOptionText(prefixMatch.groupValues[2])
        options.firstOrNull { normalizeOptionText(it.label()).equals(body, ignoreCase = true) }?.let { return it }
        letterToIndex(marker)?.let { idx -> if (idx in options.indices) return options[idx] }
        marker.toIntOrNull()?.let { n -> if (n - 1 in options.indices) return options[n - 1] }
    }

    // 1-based число или буква без префикса
    if (raw is Number) {
        val idx = raw.toInt() - 1
        if (idx in options.indices) return options[idx]
    }
    cleanToken.toIntOrNull()?.let { n ->
        val idx = n - 1
        if (idx in options.indices) return options[idx]
    }

    return null
}

private fun resolveGroup(raw: String, groups: List<CdzOption>): CdzOption? {
    val t = raw.trim()
    if (t.isBlank() || groups.isEmpty()) return null
    groups.firstOrNull { it.id == t }?.let { return it }
    val clean = t.lowercase().removePrefix("g").trimEnd(')', '.', ':').trim()
    clean.toIntOrNull()?.let { num ->
        val idx = num - 1
        if (idx in groups.indices) return groups[idx]
    }
    letterToIndex(clean)?.let { idx ->
        if (idx in groups.indices) return groups[idx]
    }
    return groups.firstOrNull { it.label().trim().equals(t, ignoreCase = true) }
}

private const val COORD_ROW_LABEL = """(?:row|r|строка|стр)"""
private const val COORD_COL_LABEL = """(?:column|col|c|столбец|столб|стлб|ст)"""

private fun parseCoordKey(key: String): Pair<Int, Int>? {
    val raw = key.trim().trim('(', ')', '[', ']', '{', '}').trim()
    if (raw.isEmpty()) return null
    if (Regex("""-\s*\d""").containsMatchIn(raw)) return null

    val rowFirst = Regex(
        """^(?:(?:cell|ячейка|table|таблица)\s*[#№]?\s*)?$COORD_ROW_LABEL\s*[:=]?\s*[#№]?\s*(\d+)\s*[,;:_\-\s]?\s*$COORD_COL_LABEL\s*[:=]?\s*[#№]?\s*(\d+)$""",
        RegexOption.IGNORE_CASE
    ).find(raw)
    if (rowFirst != null) {
        val r = rowFirst.groupValues[1].toIntOrNull()
        val c = rowFirst.groupValues[2].toIntOrNull()
        if (r != null && c != null) return r to c
    }

    val colFirst = Regex(
        """^$COORD_COL_LABEL\s*[:=]?\s*[#№]?\s*(\d+)\s*[,;:_\-\s]?\s*$COORD_ROW_LABEL\s*[:=]?\s*[#№]?\s*(\d+)$""",
        RegexOption.IGNORE_CASE
    ).find(raw)
    if (colFirst != null) {
        val c = colFirst.groupValues[1].toIntOrNull()
        val r = colFirst.groupValues[2].toIntOrNull()
        if (r != null && c != null) return r to c
    }

    val parts = raw.split(Regex("""[\s,;:xX/|_\-]+""")).filter { it.isNotEmpty() }
    if (parts.size != 2) return null
    val r = parts[0].toIntOrNull() ?: return null
    val c = parts[1].toIntOrNull() ?: return null
    return r to c
}

private fun parseRowIndexKey(key: String): Int? {
    val raw = key.trim().trim('[', ']', '(', ')')
    raw.toIntOrNull()?.let { return it.takeIf { v -> v >= 0 } }
    return Regex(
        """^$COORD_ROW_LABEL\s*[:=]?\s*[#№]?\s*(\d+)$""",
        RegexOption.IGNORE_CASE
    ).find(raw)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it >= 0 }
}

private fun parseColumnIndexKey(key: String): Int? {
    val raw = key.trim().trim('[', ']', '(', ')')
    raw.toIntOrNull()?.let { return it.takeIf { v -> v >= 0 } }
    return Regex(
        """^$COORD_COL_LABEL\s*[:=]?\s*[#№]?\s*(\d+)$""",
        RegexOption.IGNORE_CASE
    ).find(raw)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it >= 0 }
}

private fun jsonKeys(obj: JSONObject): List<String> {
    val out = mutableListOf<String>()
    val iterator = obj.keys()
    while (iterator.hasNext()) out += iterator.next()
    return out
}

private fun objValueIgnoreCase(obj: JSONObject, names: Set<String>): Any? {
    for (key in jsonKeys(obj)) {
        if (key.trim().lowercase() !in names) continue
        if (!obj.has(key) || obj.isNull(key)) continue
        val value = obj.opt(key)
        if (value != null && value !== JSONObject.NULL) return value
    }
    return null
}

private fun indexFromValue(value: Any?): Int? = when (value) {
    is Number -> value.toInt()
    is String -> value.trim().toIntOrNull()
    else -> null
}

private val ROW_FIELD_NAMES = setOf(
    "row", "r", "строка", "стр", "rowindex", "row_index", "номер_строки"
)
private val COL_FIELD_NAMES = setOf(
    "column", "col", "c", "столбец", "столб", "стлб", "ст",
    "columnindex", "column_index", "col_index", "номер_столбца"
)
private val CELL_WRAPPER_KEYS = setOf("cells", "rows", "table", "values", "grid", "data", "answers")
private val CELL_TEXT_FIELD_NAMES = setOf("value", "answer", "text", "content", "val", "string")

private data class RawCellEntry(
    val row: Int,
    val column: Int,
    val value: Any?,
)

/**
 * Приводит ответ ИИ для таблицы/сетки к списку ячеек.
 *
 * Поддерживает плоские ключи (`"0,1"`, `"r0c1"`, `"строка 1 столбец 2"`),
 * вложенные объекты (`{"0":{"1":"x"}}`, `{"r1":{"c2":"x"}}`), массивы
 * объектов `{row, column, value/answer/option}` и обёртки `{"cells": ...}`.
 */
private fun extractCellEntries(raw: Any?): List<RawCellEntry> {
    val out = mutableListOf<RawCellEntry>()
    when (raw) {
        null, JSONObject.NULL -> Unit
        is JSONObject -> {
            val keys = jsonKeys(raw)
            if (keys.size == 1) {
                val only = keys.first()
                val lower = only.trim().lowercase()
                if (lower in CELL_WRAPPER_KEYS) {
                    val inner = raw.opt(only)
                    if (inner is JSONObject || inner is JSONArray) {
                        return extractCellEntries(inner)
                    }
                }
                parseCoordKey(only)?.let { coord ->
                    return listOf(RawCellEntry(coord.first, coord.second, raw.opt(only)))
                }
            }

            val objectRow = indexFromValue(objValueIgnoreCase(raw, ROW_FIELD_NAMES))
            val objectCol = indexFromValue(objValueIgnoreCase(raw, COL_FIELD_NAMES))
            if (objectRow != null && objectCol != null) {
                return listOf(RawCellEntry(objectRow, objectCol, raw))
            }

            for (key in keys) {
                val value = raw.opt(key)
                val coord = parseCoordKey(key)
                if (coord != null) {
                    out += RawCellEntry(coord.first, coord.second, value)
                    continue
                }
                val rowIdx = parseRowIndexKey(key)
                if (rowIdx != null && value is JSONObject) {
                    for (colKey in jsonKeys(value)) {
                        val colIdx = parseColumnIndexKey(colKey) ?: continue
                        out += RawCellEntry(rowIdx, colIdx, value.opt(colKey))
                    }
                    continue
                }
                val lower = key.trim().lowercase()
                if (lower in CELL_WRAPPER_KEYS && (value is JSONObject || value is JSONArray)) {
                    out += extractCellEntries(value)
                }
            }
        }
        is JSONArray -> {
            for (index in 0 until raw.length()) {
                when (val item = raw.opt(index)) {
                    is JSONObject -> {
                        val row = indexFromValue(objValueIgnoreCase(item, ROW_FIELD_NAMES))
                        val col = indexFromValue(objValueIgnoreCase(item, COL_FIELD_NAMES))
                        if (row != null && col != null) {
                            out += RawCellEntry(row, col, item)
                        } else {
                            out += extractCellEntries(item)
                        }
                    }
                    is JSONArray -> {
                        if (item.length() >= 3) {
                            val row = indexFromValue(item.opt(0))
                            val col = indexFromValue(item.opt(1))
                            if (row != null && col != null) {
                                out += RawCellEntry(row, col, item.opt(2))
                            }
                        }
                    }
                }
            }
        }
    }
    return out
}

private fun tableCellText(raw: Any?): String = when (raw) {
    null, JSONObject.NULL -> ""
    is JSONObject -> {
        val value = objValueIgnoreCase(raw, CELL_TEXT_FIELD_NAMES)
        if (value != null) {
            tableCellText(value)
        } else {
            // Служебный объект ячейки с row/column без текста — не выводим JSON как ответ.
            val nestedKeys = jsonKeys(raw)
            val single = nestedKeys.singleOrNull()
            if (single != null && nestedKeys.size == 1 &&
                single.trim().lowercase() !in ROW_FIELD_NAMES &&
                single.trim().lowercase() !in COL_FIELD_NAMES
            ) {
                tableCellText(raw.opt(single))
            } else {
                ""
            }
        }
    }
    is JSONArray -> (0 until raw.length())
        .map { tableCellText(raw.opt(it)) }
        .filter { it.isNotBlank() }
        .joinToString("; ")
    else -> rawToString(raw)
}.trim().takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()

private fun tableValuesFromEntries(
    table: CdzTable,
    entries: List<RawCellEntry>,
    shift: Int,
): LinkedHashMap<Pair<Int, Int>, String> {
    val values = LinkedHashMap<Pair<Int, Int>, String>()
    for (entry in entries) {
        val row = entry.row - shift
        val column = entry.column - shift
        if (row < 0 || column < 0) continue
        if (!table.isInput(row, column)) continue
        val text = tableCellText(entry.value).trim()
        if (text.isNotEmpty()) values[row to column] = text
    }
    return values
}

private fun tableExampleCoord(table: CdzTable): String {
    val first = table.inputCells.minWithOrNull(
        compareBy<Pair<Int, Int>>({ it.first }, { it.second })
    )
    return first?.let { "${it.first},${it.second}" } ?: "0,0"
}

private enum class GridCoordMode {
    DIRECT,
    ZERO_BASED_INDEX,
    ONE_BASED_INDEX,
}

private fun gridCoordFor(
    grid: CdzGrid,
    entry: RawCellEntry,
    mode: GridCoordMode,
): Pair<Int, Int>? {
    return when (mode) {
        GridCoordMode.DIRECT -> entry.row to entry.column
        GridCoordMode.ZERO_BASED_INDEX -> {
            val row = grid.rows.getOrNull(entry.row) ?: return null
            val column = grid.columns.getOrNull(entry.column) ?: return null
            row to column
        }
        GridCoordMode.ONE_BASED_INDEX -> {
            if (entry.row < 1 || entry.column < 1) return null
            val row = grid.rows.getOrNull(entry.row - 1) ?: return null
            val column = grid.columns.getOrNull(entry.column - 1) ?: return null
            row to column
        }
    }
}

private val GRID_OPTION_KEYS = listOf(
    "option_ids", "options_ids", "ids", "option_id",
    "option", "options", "letter", "letters", "selected",
    "value", "answer", "text", "string", "id"
)

private fun gridOptionCandidates(raw: Any?): List<Any?> {
    if (raw == null || raw === JSONObject.NULL) return emptyList()
    return when (raw) {
        is JSONObject -> {
            val out = mutableListOf<Any?>()
            for (key in GRID_OPTION_KEYS) {
                val value = objValueIgnoreCase(raw, setOf(key))
                if (value != null) out += value
            }
            out += raw
            out
        }
        is JSONArray -> {
            val out = mutableListOf<Any?>()
            out += raw
            for (index in 0 until raw.length()) {
                val item = raw.opt(index)
                if (item is JSONObject) out.addAll(gridOptionCandidates(item))
            }
            out
        }
        else -> listOf(raw)
    }
}

private fun resolveGridCellValue(cell: CdzGridCell, raw: Any?): CdzGridValue? {
    if (raw == null || raw === JSONObject.NULL) return null
    if (cell.options.isNotEmpty()) {
        var picked = emptyList<String>()
        for (candidate in gridOptionCandidates(raw)) {
            val direct = resolveOption(candidate, cell.options)
            if (direct != null) {
                picked = listOf(direct.id)
                break
            }
            picked = toItemList(candidate)
                .mapNotNull { resolveOption(it, cell.options)?.id }
                .distinct()
            if (picked.isNotEmpty()) break
        }
        if (picked.isEmpty()) return null
        val limited = if (cell.multiple) picked else picked.take(1)
        return CdzGridValue(optionIds = limited)
    }
    val text = tableCellText(raw).trim()
    if (text.isEmpty()) return null
    return CdzGridValue(manual = text)
}

private fun gridValuesFromEntries(
    grid: CdzGrid,
    entries: List<RawCellEntry>,
    mode: GridCoordMode,
): LinkedHashMap<Pair<Int, Int>, CdzGridValue> {
    val values = LinkedHashMap<Pair<Int, Int>, CdzGridValue>()
    for (entry in entries) {
        val coord = gridCoordFor(grid, entry, mode) ?: continue
        val cell = grid.cell(coord.first, coord.second) ?: continue
        if (!cell.input) continue
        val value = resolveGridCellValue(cell, entry.value) ?: continue
        values[coord] = value
    }
    return values
}

private fun gridExampleKey(grid: CdzGrid): String {
    val input = grid.cells.values.firstOrNull { it.input } ?: return "1,1"
    return "${input.row},${input.column}"
}

private fun indexToLetter(index: Int): String {
    if (index < 26) return ('a' + index).toString()
    val first = ('a' + (index / 26) - 1)
    val second = ('a' + (index % 26))
    return "$first$second"
}

private fun letterToIndex(token: String): Int? {
    // Поддержка русской раскладки, если модель случайно написала а, б, в...
    val ruMap = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
    if (token.length == 1) {
        val ch = token[0]
        if (ch in 'a'..'z') return ch - 'a'
        val ruIdx = ruMap.indexOf(ch)
        if (ruIdx >= 0) return ruIdx
    }
    if (token.length == 2 && token[0] in 'a'..'z' && token[1] in 'a'..'z') {
        return (token[0] - 'a' + 1) * 26 + (token[1] - 'a')
    }
    return null
}

private fun optionDesc(opt: CdzOption): String {
    val l = toAsciiMathScripts(opt.label())
    val d = toAsciiMathScripts(opt.description)
    return when {
        l.isNotBlank() -> l
        d.isNotBlank() -> "[Фото: $d]"
        opt.imageUrl.isNotBlank() -> "[Фото]"
        else -> "(пусто)"
    }
}

private val unicodeSuperscriptToAscii = mapOf(
    '⁰' to '0', '¹' to '1', '²' to '2', '³' to '3', '⁴' to '4',
    '⁵' to '5', '⁶' to '6', '⁷' to '7', '⁸' to '8', '⁹' to '9',
    '⁺' to '+', '⁻' to '-', '⁼' to '=', '⁽' to '(', '⁾' to ')',
    'ᵃ' to 'a', 'ᵇ' to 'b', 'ᶜ' to 'c', 'ᵈ' to 'd', 'ᵉ' to 'e',
    'ᶠ' to 'f', 'ᵍ' to 'g', 'ʰ' to 'h', 'ⁱ' to 'i', 'ʲ' to 'j',
    'ᵏ' to 'k', 'ˡ' to 'l', 'ᵐ' to 'm', 'ⁿ' to 'n', 'ᵒ' to 'o',
    'ᵖ' to 'p', 'ʳ' to 'r', 'ˢ' to 's', 'ᵗ' to 't', 'ᵘ' to 'u',
    'ᵛ' to 'v', 'ʷ' to 'w', 'ˣ' to 'x', 'ʸ' to 'y', 'ᶻ' to 'z',
)

private val unicodeSubscriptToAscii = mapOf(
    '₀' to '0', '₁' to '1', '₂' to '2', '₃' to '3', '₄' to '4',
    '₅' to '5', '₆' to '6', '₇' to '7', '₈' to '8', '₉' to '9',
    '₊' to '+', '₋' to '-', '₌' to '=', '₍' to '(', '₎' to ')',
    'ₐ' to 'a', 'ₑ' to 'e', 'ₕ' to 'h', 'ᵢ' to 'i', 'ⱼ' to 'j',
    'ₖ' to 'k', 'ₗ' to 'l', 'ₘ' to 'm', 'ₙ' to 'n', 'ₒ' to 'o',
    'ₚ' to 'p', 'ᵣ' to 'r', 'ₛ' to 's', 'ₜ' to 't', 'ᵤ' to 'u',
    'ᵥ' to 'v', 'ₓ' to 'x',
)

private fun toAsciiMathScripts(text: String): String {
    if (text.isEmpty()) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        when {
            ch in unicodeSuperscriptToAscii -> {
                val group = StringBuilder()
                while (i < text.length && text[i] in unicodeSuperscriptToAscii) {
                    group.append(unicodeSuperscriptToAscii[text[i]])
                    i++
                }
                out.append('^')
                if (group.length == 1) out.append(group) else out.append('{').append(group).append('}')
            }
            ch in unicodeSubscriptToAscii -> {
                val group = StringBuilder()
                while (i < text.length && text[i] in unicodeSubscriptToAscii) {
                    group.append(unicodeSubscriptToAscii[text[i]])
                    i++
                }
                out.append('_')
                if (group.length == 1) out.append(group) else out.append('{').append(group).append('}')
            }
            else -> {
                out.append(ch)
                i++
            }
        }
    }
    return out.toString()
}

private fun shortTypeHint(type: String): String = when (type) {
    "answer/single" -> "один выбор"
    "answer/multiple" -> "несколько вариантов"
    "answer/number" -> "число"
    "answer/number/interval" -> "числовой интервал"
    "answer/string" -> "краткий текст"
    "answer/string/multiple" -> "текстовые ответы"
    "answer/free" -> "развёрнутый ответ"
    "answer/order" -> "порядок"
    "answer/order/multiple" -> "порядок (несколько цепочек)"
    "answer/match" -> "соответствие"
    "answer/groups" -> "распределение по группам"
    "answer/inline/choice/single", "answer/gap/match/text" -> "пропуски в тексте"
    "answer/text/line_highlighting/match" -> "выделение в тексте"
    "answer/gap/text/input" -> "ввод в пропуски текста"
    "answer/table" -> "таблица"
    "answer/grid" -> "сетка"
    else -> type
}

private fun extractQuestionText(task: CdzTask): String {
    val parts = mutableListOf<String>()
    val inlineMarkers = when {
        isInlineChoice(task.type) -> parseInlineChoices(task.answer).map {
            CdzGapInput(positionId = it.positionId, textId = it.textId, position = it.position)
        }
        isGapTextInput(task.type) -> parseGapTextInputs(task.answer)
        else -> emptyList()
    }
    val markersByText = inlineMarkers.groupBy { it.textId }
    val globalGapNumbers = LinkedHashMap<String, Int>()
    inlineMarkers.forEachIndexed { idx, c -> globalGapNumbers[c.positionId] = idx + 1 }

    // Определяем fallback индекс, если text_id у пропусков не совпадает ни с одним блоком
    var fallbackInlineIndex = -1
    if (inlineMarkers.isNotEmpty()) {
        val hasDirectMatch = (0 until task.question.length()).any { idx ->
            val b = task.question.optJSONObject(idx) ?: return@any false
            !markersByText[b.optString("text_id")].isNullOrEmpty()
        }
        if (!hasDirectMatch) {
            fallbackInlineIndex = (0 until task.question.length()).firstOrNull { idx ->
                task.question.optJSONObject(idx)?.optString("text")?.isNotBlank() == true
            } ?: -1
        }
    }

    for (bIdx in 0 until task.question.length()) {
        val block = task.question.optJSONObject(bIdx) ?: continue
        val blockMarkers = markersByText[block.optString("text_id")].orEmpty()
            .ifEmpty { if (bIdx == fallbackInlineIndex) inlineMarkers else emptyList() }
        extractBlockTextParts(block, blockMarkers, globalGapNumbers, parts)
    }
    return parts.joinToString("\n")
}

private fun collectBlockImages(
    block: JSONObject,
    taskNumber: Int,
    addImage: (Int, String, String) -> Unit,
) {
    if (cdzAtomicMediaType(block) == "image") {
        val imgUrl = block.optString("relative_url").ifBlank { block.optString("preview_url") }
        val desc = block.optString("description").trim().ifBlank { "Фото к заданию $taskNumber" }
        addImage(taskNumber, imgUrl, "Задание $taskNumber: $desc")
    }
}

private fun extractBlockTextParts(
    block: JSONObject,
    blockChoices: List<CdzGapInput>,
    gapNumbers: Map<String, Int>,
    out: MutableList<String>,
) {
    val type = block.optString("type").trim()
    val atomic = block.optString("atomic_type").trim()
    if (type == "content/atomic" || cdzAtomicMediaType(block).isNotBlank()) {
        if (cdzAtomicMediaType(block) == "video") {
            val desc = block.optString("description").trim()
            if (desc.isNotBlank()) out += "[Видео: $desc]"
        }
        return
    }
    if (type.startsWith("content/math") || atomic == "math") {
        val math = parseMathContent(block.optString("content").ifBlank { block.optString("text") }, asciiScripts = true)
        if (math.isNotBlank()) out += math
        return
    }
    if (type == "content/table" || block.has("table")) {
        block.optJSONObject("table")?.let { tbl ->
            val formatted = formatTableForPrompt(tbl)
            if (formatted.isNotBlank()) out += formatted
        }
        return
    }

    val rawText = block.optString("text")
    if (rawText.isNotBlank()) {
        val formatted = if (blockChoices.isNotEmpty()) {
            injectGapMarkers(rawText, blockChoices, gapNumbers).trim()
        } else {
            rawText.trim()
        }
        if (formatted.isNotBlank()) out += formatted
    }

    // Вложенные части в block.content (как в CdzQuestion.kt)
    val contentArr = block.optJSONArray("content")
    if (contentArr != null) {
        for (pIdx in 0 until contentArr.length()) {
            val part = contentArr.optJSONObject(pIdx) ?: continue
            extractBlockTextParts(part, emptyList(), gapNumbers, out)
        }
    } else if (rawText.isBlank()) {
        val strContent = block.optString("content").trim()
        if (strContent.isNotBlank() && !strContent.startsWith("[")) {
            out += strContent
        }
    }
}

private fun injectGapMarkers(
    text: String,
    choices: List<CdzGapInput>,
    gapNumbers: Map<String, Int>,
): String {
    val sorted = choices.sortedBy { it.position }
    val out = StringBuilder(text.length + sorted.size * 12)
    var cursor = 0
    sorted.forEach { choice ->
        val pos = choice.position.coerceIn(cursor, text.length)
        if (pos > cursor) {
            out.append(text, cursor, pos)
        }
        val num = gapNumbers[choice.positionId] ?: 1
        out.append(" [Пропуск ").append(num).append("] ")
        cursor = pos
    }
    if (cursor < text.length) {
        out.append(text, cursor, text.length)
    }
    return out.toString()
}

private fun formatTableForPrompt(table: JSONObject): String {
    val cells = table.optJSONObject("cells") ?: return ""
    var rows = table.optInt("rows", 0)
    var cols = table.optInt("columns", 0)
    val rowKeys = cells.keys()
    while (rowKeys.hasNext()) {
        val rk = rowKeys.next()
        val r = rk.toIntOrNull() ?: continue
        rows = maxOf(rows, r + 1)
        val rowObj = cells.optJSONObject(rk) ?: continue
        val colKeys = rowObj.keys()
        while (colKeys.hasNext()) {
            val c = colKeys.next().toIntOrNull() ?: continue
            cols = maxOf(cols, c + 1)
        }
    }
    if (rows <= 0 || cols <= 0) return ""
    val lines = mutableListOf<String>()
    for (r in 0 until rows) {
        val rowObj = cells.optJSONObject(r.toString())
        val rowVals = (0 until cols).map { c ->
            extractTableCellText(rowObj?.opt(c.toString()))
        }
        if (rowVals.any { it.isNotBlank() }) {
            lines += "| " + rowVals.joinToString(" | ") + " |"
        }
    }
    return lines.joinToString("\n")
}

private fun extractTableCellText(value: Any?): String = when (value) {
    null, JSONObject.NULL -> ""
    is JSONArray -> (0 until value.length())
        .mapNotNull { idx -> extractTableCellText(value.opt(idx)).takeIf { it.isNotBlank() } }
        .joinToString(" ")
    is JSONObject -> {
        val t = value.optString("type").trim()
        val a = value.optString("atomic_type").trim()
        if (t.startsWith("content/math") || a == "math") {
            parseMathContent(value.optString("content").ifBlank { value.optString("text") }, asciiScripts = true)
        } else {
            val contentArr = value.optJSONArray("content")
            if (contentArr != null && contentArr.length() > 0) {
                extractTableCellText(contentArr).ifBlank { extractTableCellText(value.opt("text")) }
            } else {
                extractTableCellText(value.opt("text"))
            }
        }
    }
    else -> value.toString()
}.replace(Regex("""\s+"""), " ").trim()
