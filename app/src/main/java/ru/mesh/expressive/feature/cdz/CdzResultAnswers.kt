package ru.mesh.expressive.feature.cdz

import org.json.JSONArray
import org.json.JSONObject

/**
 * Чистый разбор ответов для экрана результата ЦДЗ.
 *
 * Сервер хранит ответ ученика и (если раскрывает) правильный ответ в разных
 * форматах для каждого типа задания. Эти функции возвращают только реальные
 * данные: пустые заглушки `{"ids":[]}` и `{"id":null}` отбрасываются, чтобы
 * экран не показывал выдуманный ответ.
 */

/**
 * Безопасное чтение строкового значения из org.json.
 *
 * Android-реализация `optString()` превращает `JSONObject.NULL` в строку
 * `"null"`, из-за чего заглушки вида `{"number":null}` / `{"string":null}`
 * попадали в экран результата как «Правильный ответ: null».
 */
internal fun visibleJsonString(value: Any?): String? {
    if (value == null || value === JSONObject.NULL) return null
    val raw = when (value) {
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> return null
    }.trim()
    if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return null
    return raw
}

internal fun JSONObject.visibleString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return visibleJsonString(opt(key))
}

internal fun JSONArray.visibleString(index: Int): String? {
    if (index < 0 || index >= length() || isNull(index)) return null
    return visibleJsonString(opt(index))
}

/** Все значения `answer/number`, `answer/string` и `answer/free`. */
fun textAnswers(answer: JSONObject?): List<String> {
    if (answer == null) return emptyList()
    val result = linkedSetOf<String>()
    answer.optJSONArray("string")?.let { array ->
        for (index in 0 until array.length()) {
            array.visibleString(index)?.let(result::add)
        }
    }
    answer.optJSONArray("number")?.let { array ->
        for (index in 0 until array.length()) {
            array.visibleString(index)?.let(result::add)
        }
    }
    if (result.isEmpty()) {
        answer.visibleString("number")?.let(result::add)
        answer.visibleString("string")?.let(result::add)
    }
    return result.toList()
}

data class CdzGapPosition(
    val id: String,
    val textId: String,
    val position: Int,
)

data class CdzGapAnswer(
    val index: Int,
    val values: List<String>,
    val positionId: String = "",
    val textId: String = "",
    val position: Int = -1,
)

fun gapPositions(positions: JSONArray?): List<CdzGapPosition> {
    if (positions == null) return emptyList()
    return (0 until positions.length()).mapNotNull { index ->
        val position = positions.optJSONObject(index) ?: return@mapNotNull null
        val id = position.visibleString("position_id").orEmpty()
        if (id.isBlank()) {
            null
        } else {
            CdzGapPosition(
                id = id,
                textId = position.visibleString("text_id").orEmpty(),
                position = position.optInt("position", -1),
            )
        }
    }
}

fun gapPositions(answer: JSONObject?): List<CdzGapPosition> =
    gapPositions(answer?.optJSONArray("text_position"))

/**
 * Ответы `answer/gap/text/input` в порядке пропусков из `answer.text_position`.
 *
 * `text_input_answer[]` приходит в произвольном порядке, поэтому показывать его
 * как есть нельзя: иначе ответы ученика и правильные ответы перепутаны.
 */
fun gapAnswers(answer: JSONObject?, positions: JSONArray?): List<CdzGapAnswer> {
    val items = answer?.optJSONArray("text_input_answer") ?: return emptyList()
    val ordered = gapPositions(positions)
    val order = ordered.withIndex().associate { (index, position) -> position.id to index }

    val grouped = linkedMapOf<String, LinkedHashSet<String>>()
    val extra = linkedMapOf<String, LinkedHashSet<String>>()
    for (index in 0 until items.length()) {
        val item = items.optJSONObject(index) ?: continue
        val positionId = item.visibleString("position_id").orEmpty()
        val strings = item.optJSONArray("input_strings") ?: continue
        val key = positionId.ifBlank { "item-$index" }
        val target = if (order.isEmpty() || order.containsKey(positionId)) grouped else extra
        for (stringIndex in 0 until strings.length()) {
            val value = strings.visibleString(stringIndex) ?: continue
            target.getOrPut(key) { linkedSetOf() }.add(value)
        }
    }

    if (order.isEmpty()) {
        return grouped.values.mapIndexed { index, values ->
            CdzGapAnswer(index = index, values = values.toList())
        }
    }

    val result = mutableListOf<CdzGapAnswer>()
    order.forEach { (positionId, index) ->
        val position = ordered[index]
        result += CdzGapAnswer(
            index = index,
            values = grouped[positionId]?.toList().orEmpty(),
            positionId = positionId,
            textId = position.textId,
            position = position.position,
        )
    }
    var nextIndex = order.size
    extra.values.forEach { values ->
        result += CdzGapAnswer(index = nextIndex++, values = values.toList())
    }
    return result
}

data class CdzImagePosition(
    val id: String,
    val number: Int,
)

fun imageGapPositions(answer: JSONObject): List<CdzImagePosition> {
    val positions = answer.optJSONArray("image_gaps_positions") ?: return emptyList()
    return (0 until positions.length()).mapNotNull { index ->
        val position = positions.optJSONObject(index) ?: return@mapNotNull null
        val id = position.visibleString("position_id").orEmpty()
        if (id.isBlank()) null else CdzImagePosition(id = id, number = index + 1)
    }
}

fun imageGapSelection(
    answer: JSONObject?,
    positions: List<CdzImagePosition>,
): List<Int> {
    val ids = answer?.optJSONArray("position_ids") ?: return emptyList()
    val byId = positions.associate { it.id to it.number }
    return (0 until ids.length())
        .mapNotNull { index -> byId[ids.visibleString(index) ?: return@mapNotNull null] }
        .distinct()
        .sorted()
}

/**
 * Правильный ответ из фидбека или из `answer`.
 *
 * `hideCorrectAnswer` уважается. Возвращается только объект с реальными
 * данными: заглушки `{"id":null}` и `{"ids":[]}` не считаются ответом.
 */
fun visibleCorrectAnswer(answer: JSONObject, feedback: JSONObject?): JSONObject? {
    if (feedback?.optBoolean("hideCorrectAnswer", false) == true ||
        feedback?.optBoolean("hide_correct_answer", false) == true
    ) {
        return null
    }
    val candidates = listOf(
        feedback?.optJSONObject("correct_answer"),
        feedback?.optJSONObject("correctAnswer"),
        feedback?.optJSONObject("right_answer"),
        feedback?.optJSONObject("answer"),
        answer.optJSONObject("reference_right_answer"),
        answer.optJSONObject("right_answer"),
        answer.optJSONObject("correct_answer"),
        answer.optJSONObject("correctAnswer"),
    )
    return candidates.firstOrNull { hasVisibleAnswer(it) }
}

/** Строковые значения для неизвестного типа ответа. */
fun resultTextValues(answer: JSONObject?): List<String> {
    if (answer == null) return emptyList()
    val result = linkedSetOf<String>()

    fun walk(value: Any?, emit: Boolean) {
        when (value) {
            is String -> if (emit) {
                value.trim()
                    .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                    ?.let(result::add)
            }
            is Number -> if (emit) result.add(value.toString())
            is JSONArray -> for (index in 0 until value.length()) {
                walk(value.opt(index), emit)
            }
            is JSONObject -> value.keys().forEach { key ->
                if (key == "id" || key.endsWith("_id") || key.endsWith("_ids") ||
                    key == "ids" || key == "ids_order" || key == "@answer_type"
                ) {
                    return@forEach
                }
                walk(value.opt(key), emit || key in resultTextKeys)
            }
        }
    }

    walk(answer, emit = false)
    return result.sorted()
}

private val resultTextKeys = setOf("text", "string", "number", "value", "answer", "description", "caption")

/**
 * Будет ли [payload] что-то рисовать в `ResultAnswerPayload`.
 *
 * Одного `hasVisibleAnswer` мало: например, `{"ids":["unknown"]}` проходит
 * проверку, но ни один вариант не находится в `answer.options` и блок
 * «Ваш ответ»/«Правильный ответ» остаётся пустым.
 */
fun hasRenderableAnswer(answer: JSONObject, payload: JSONObject?): Boolean {
    if (payload == null || !hasVisibleAnswer(payload)) return false
    val type = answerType(answer).ifBlank { payload.visibleString("@answer_type").orEmpty() }
    val options = parseOptions(answer)
    val optionById = options.associateBy { it.id }

    fun optionVisible(option: CdzOption?): Boolean {
        if (option == null) return false
        return option.label().isNotBlank() ||
            option.imageUrl.isNotBlank() ||
            option.video != null ||
            option.audio != null
    }

    fun idArray(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.visibleString(it) }
    }

    return when (type) {
        "answer/single", "answer/multiple" -> {
            val ids = buildList {
                addAll(idArray(payload.optJSONArray("ids")))
                addAll(idArray(payload.optJSONArray("options_ids")))
                payload.visibleString("id")?.let(::add)
            }.distinct()
            ids.any { optionVisible(optionById[it]) }
        }

        "answer/order" -> idArray(payload.optJSONArray("ids_order"))
            .any { optionVisible(optionById[it]) }

        "answer/order/multiple" -> {
            val groupOptions = parseOrderMultiple(answer).associateBy { it.groupId }
            val grouped = payload.optJSONArray("grouped_options") ?: JSONArray()
            var visible = false
            for (index in 0 until grouped.length()) {
                if (visible) break
                val group = grouped.optJSONObject(index) ?: continue
                val groupId = group.visibleString("order_group_id").orEmpty()
                val ids = idArray(group.optJSONArray("ids_order"))
                visible = ids.any { id ->
                    optionVisible(
                        groupOptions[groupId]?.options?.firstOrNull { it.id == id } ?: optionById[id]
                    )
                }
            }
            visible
        }

        "answer/match" -> parseMatch(payload).entries.any { (source, target) ->
            optionVisible(optionById[source]) || optionVisible(optionById[target])
        }

        "answer/groups" -> {
            val grouped = payload.optJSONArray("groups") ?: JSONArray()
            var visible = false
            for (index in 0 until grouped.length()) {
                if (visible) break
                val group = grouped.optJSONObject(index) ?: continue
                val groupId = group.visibleString("order_group_id")
                    ?: group.visibleString("group_id").orEmpty()
                val ids = idArray(group.optJSONArray("options_ids") ?: group.optJSONArray("ids"))
                val groupVisible = optionById[groupId]
                    ?.takeIf { it.isGroup }
                    ?.let(::optionVisible) == true
                visible = groupVisible || ids.any { optionVisible(optionById[it]) }
            }
            visible
        }

        "answer/table" -> parseTableValues(payload).isNotEmpty()

        "answer/grid" -> parseGridValues(payload).isNotEmpty()

        "answer/inline/choice/single", "answer/gap/match/text",
        "answer/text/line_highlighting/match" -> {
            val choices = parseInlineChoices(answer)
            val selected = inlineSelections(payload)
            choices.any { choice ->
                val optionId = selected[choice.positionId] ?: return@any false
                val option = choice.options.firstOrNull { it.id == optionId } ?: optionById[optionId]
                optionVisible(option)
            }
        }

        "answer/gap/text/input" -> gapAnswers(payload, answer.optJSONArray("text_position"))
            .any { it.values.isNotEmpty() }

        "answer/gap/match/background/image/selection" -> {
            val positions = imageGapPositions(answer)
            imageGapSelection(payload, positions).isNotEmpty()
        }

        "answer/string/multiple" -> {
            val answers = payload.optJSONArray("answers") ?: JSONArray()
            var visible = false
            for (index in 0 until answers.length()) {
                if (visible) break
                val item = answers.optJSONObject(index) ?: continue
                visible = idArray(item.optJSONArray("strings")).isNotEmpty()
            }
            visible
        }

        "answer/number", "answer/number/interval", "answer/string", "answer/free" ->
            textAnswers(payload).isNotEmpty()

        else -> resultTextValues(payload).isNotEmpty()
    }
}
