package ru.mesh.expressive.feature.cdz

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CdzAiScriptRunnerTest {

    private fun tableTask(): CdzTask {
        val answer = JSONObject()
            .put("type", "answer/table")
            .put(
                "options",
                JSONArray().put(
                    JSONObject().put(
                        "content",
                        JSONArray().put(
                            JSONObject().put(
                                "table",
                                JSONObject()
                                    .put("rows", 2)
                                    .put("columns", 2)
                                    .put("columnHeaders", true)
                                    .put("rowHeaders", true)
                                    .put(
                                        "cells",
                                        JSONObject()
                                            .put("0", JSONObject().put("0", "").put("1", "A"))
                                            .put("1", JSONObject().put("0", "B").put("1", ""))
                                    )
                            )
                        )
                    )
                )
            )
            .put("cell_types", JSONObject().put("1", JSONObject().put("1", "INPUT")))
        return CdzTask(
            id = 1L,
            group = 1,
            order = 1,
            type = "answer/table",
            question = JSONArray(),
            answer = answer,
            serverAnswer = null,
        )
    }

    private fun gridTask(): CdzTask {
        val answer = JSONObject()
            .put("type", "answer/grid")
            .put(
                "cells",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("row", 1)
                            .put("column", 1)
                            .put("type", "cell/attachment")
                            .put("text", "Заголовок")
                    )
                    .put(
                        JSONObject()
                            .put("row", 2)
                            .put("column", 1)
                            .put("type", "cell/input")
                            .put("input_type", "cell-input/single-select")
                            .put(
                                "options",
                                JSONArray()
                                    .put(JSONObject().put("id", "id-a").put("text", "Альфа"))
                                    .put(JSONObject().put("id", "id-b").put("text", "Бета"))
                            )
                    )
                    .put(
                        JSONObject()
                            .put("row", 1)
                            .put("column", 2)
                            .put("type", "cell/input")
                            .put("input_type", "cell-input/manual-input")
                    )
            )
        return CdzTask(
            id = 2L,
            group = 1,
            order = 2,
            type = "answer/grid",
            question = JSONArray(),
            answer = answer,
            serverAnswer = null,
        )
    }

    @Test
    fun `table accepts russian labeled one based coordinates`() {
        val script = """
            {"answers":[{"task":1,"answer":{"строка 2 столбец 2":"42"}}]}
        """.trimIndent()

        val parsed = parseAiScriptResponse(script, listOf(tableTask()))

        val answer = parsed.answersByTaskId[1L]
        assertNotNull(answer)
        assertEquals(mapOf((1 to 1) to "42"), parseTableValues(answer))
        assertTrue(parsed.warnings.isEmpty())
    }

    @Test
    fun `table accepts r1c2 style and nested objects`() {
        val r1c2 = parseAiScriptResponse(
            """{"answers":[{"task":1,"answer":{"r1c1":"7"}}]}""",
            listOf(tableTask()),
        )
        assertEquals(mapOf((1 to 1) to "7"), parseTableValues(r1c2.answersByTaskId[1L]))

        val nested = parseAiScriptResponse(
            """{"answers":[{"task":1,"answer":{"cells":{"1":{"1":"8"}}}}]}""",
            listOf(tableTask()),
        )
        assertEquals(mapOf((1 to 1) to "8"), parseTableValues(nested.answersByTaskId[1L]))
    }

    @Test
    fun `table accepts array of cell objects and explains expected coordinates`() {
        val array = parseAiScriptResponse(
            """{"answers":[{"task":1,"answer":[{"row":1,"column":1,"value":"9"}]}]}""",
            listOf(tableTask()),
        )
        assertEquals(mapOf((1 to 1) to "9"), parseTableValues(array.answersByTaskId[1L]))

        val wrong = parseAiScriptResponse(
            """{"answers":[{"task":1,"answer":{"0,0":"header"}}]}""",
            listOf(tableTask()),
        )
        assertTrue(wrong.answersByTaskId.isEmpty())
        assertTrue(wrong.warnings.single().contains("1,1"))
        assertTrue(wrong.warnings.single().contains("строка,столбец"))
    }

    @Test
    fun `grid accepts coordinates and option letters`() {
        val script = """
            {"answers":[{"task":1,"answer":{"2,1":"b","1,2":"ответ"}}]}
        """.trimIndent()

        val parsed = parseAiScriptResponse(script, listOf(gridTask()))

        val answer = parsed.answersByTaskId[2L]
        assertNotNull(answer)
        val values = parseGridValues(answer)
        assertEquals(listOf("id-b"), values[2 to 1]?.optionIds)
        assertEquals("ответ", values[1 to 2]?.manual)
        assertTrue(parsed.warnings.isEmpty())
    }

    @Test
    fun `grid accepts zero based coordinates and labeled keys`() {
        val zeroBased = parseAiScriptResponse(
            """{"answers":[{"task":1,"answer":{"1,0":"Бета"}}]}""",
            listOf(gridTask()),
        )
        val zeroValues = parseGridValues(zeroBased.answersByTaskId[2L])
        assertEquals(listOf("id-b"), zeroValues[2 to 1]?.optionIds)

        val labeled = parseAiScriptResponse(
            """{"answers":[{"task":1,"answer":{"строка 2, столбец 1":{"letters":["b"]}}}]}""",
            listOf(gridTask()),
        )
        val labeledValues = parseGridValues(labeled.answersByTaskId[2L])
        assertEquals(listOf("id-b"), labeledValues[2 to 1]?.optionIds)
    }
}
