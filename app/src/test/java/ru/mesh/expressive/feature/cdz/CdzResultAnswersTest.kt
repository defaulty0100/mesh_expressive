package ru.mesh.expressive.feature.cdz

import com.google.gson.GsonBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.mesh.expressive.data.remote.CdzAttemptResultResponse

class CdzResultAnswersTest {

    @Test
    fun `text answers return every visible string and number variant`() {
        val answer = JSONObject()
            .put("string", JSONArray().put("10").put("10.0"))
            .put("number", JSONArray().put("10"))

        assertEquals(listOf("10", "10.0"), textAnswers(answer))
    }

    @Test
    fun `gap answers follow text positions instead of server order`() {
        val positions = JSONArray()
            .put(JSONObject().put("position_id", "p1").put("text_id", "t1").put("position", 1))
            .put(JSONObject().put("position_id", "p2").put("text_id", "t1").put("position", 2))
        val payload = JSONObject().put(
            "text_input_answer",
            JSONArray()
                .put(JSONObject().put("position_id", "p2").put("input_strings", JSONArray().put("second")))
                .put(JSONObject().put("position_id", "p1").put("input_strings", JSONArray().put("first")))
        )

        val gaps = gapAnswers(payload, positions)

        assertEquals(listOf("first", "second"), gaps.map { it.values.single() })
        assertEquals(listOf(1, 2), gaps.map { it.position })
    }

    @Test
    fun `image gap selection maps position ids to visible numbers`() {
        val answer = JSONObject().put(
            "image_gaps_positions",
            JSONArray()
                .put(JSONObject().put("position_id", "a"))
                .put(JSONObject().put("position_id", "b"))
                .put(JSONObject().put("position_id", "c"))
        )
        val positions = imageGapPositions(answer)
        val payload = JSONObject().put("position_ids", JSONArray().put("c").put("a"))

        assertEquals(listOf(1, 3), imageGapSelection(payload, positions))
    }

    @Test
    fun `correct answer is hidden when the server hides it`() {
        val answer = JSONObject()
        val feedback = JSONObject()
            .put("hideCorrectAnswer", true)
            .put("correct_answer", JSONObject().put("ids", JSONArray().put("a")))

        assertNull(visibleCorrectAnswer(answer, feedback))
    }

    @Test
    fun `correct answer ignores empty stubs and returns real payload`() {
        val answer = JSONObject().put(
            "right_answer",
            JSONObject().put("ids", JSONArray().put("a").put("b"))
        )
        val feedback = JSONObject().put(
            "correct_answer",
            JSONObject().put("ids", JSONArray())
        )

        val correct = visibleCorrectAnswer(answer, feedback)

        assertEquals("""{"ids":["a","b"]}""", correct?.toString())
    }

    @Test
    fun `correct answer can be stored in answer right_answer`() {
        val answer = JSONObject().put(
            "right_answer",
            JSONObject().put("ids_order", JSONArray().put("b").put("a"))
        )

        val correct = visibleCorrectAnswer(answer, null)

        assertTrue(correct != null)
        assertEquals(2, correct?.optJSONArray("ids_order")?.length())
    }

    @Test
    fun `visible answer accepts options ids and image positions`() {
        assertTrue(hasVisibleAnswer(JSONObject().put("options_ids", JSONArray().put("a"))))
        assertTrue(hasVisibleAnswer(JSONObject().put("position_ids", JSONArray().put("a"))))
        assertFalse(hasVisibleAnswer(JSONObject().put("ids", JSONArray())))
        assertFalse(hasVisibleAnswer(JSONObject().put("id", JSONObject.NULL)))
    }

    @Test
    fun `unknown answer fallback only exposes text values`() {
        val payload = JSONObject()
            .put("@answer_type", "answer/custom")
            .put("id", "secret-id")
            .put("value", "answer")
            .put("nested", JSONObject().put("text", "nested answer"))

        assertEquals(listOf("answer", "nested answer"), resultTextValues(payload))
    }

    @Test
    fun `json null number and string are treated as missing answers`() {
        val scalarNulls = JSONObject()
            .put("number", JSONObject.NULL)
            .put("string", JSONObject.NULL)
        val arrayNulls = JSONObject()
            .put("number", JSONArray().put(JSONObject.NULL))
            .put("string", JSONArray().put(JSONObject.NULL))

        assertEquals(emptyList<String>(), textAnswers(scalarNulls))
        assertEquals(emptyList<String>(), textAnswers(arrayNulls))
        assertFalse(hasVisibleAnswer(scalarNulls))
        assertFalse(hasVisibleAnswer(arrayNulls))
        assertFalse(hasAnswer(JSONObject().put("@answer_type", "answer/number").put("number", JSONObject.NULL)))
        assertFalse(hasAnswer(JSONObject().put("@answer_type", "answer/string").put("string", JSONObject.NULL)))
        assertEquals("", textAnswer(scalarNulls))
        assertNull(
            visibleCorrectAnswer(JSONObject().put("right_answer", scalarNulls), null)
        )
    }

    @Test
    fun `mixed arrays keep real values and skip json null`() {
        val answer = JSONObject()
            .put("number", JSONArray().put("48").put(JSONObject.NULL))
            .put("string", JSONArray().put(JSONObject.NULL).put("ответ"))

        assertEquals(listOf("ответ", "48"), textAnswers(answer))
        assertTrue(hasVisibleAnswer(answer))
        assertEquals("ответ", textAnswer(answer))
    }

    @Test
    fun `grid and table cells with json null stubs are not visible answers`() {
        val grid = JSONObject().put(
            "cells",
            JSONArray().put(
                JSONObject()
                    .put("row", 1)
                    .put("column", 1)
                    .put("option_id", JSONObject.NULL)
                    .put("answer", JSONObject.NULL)
            )
        )
        val table = JSONObject().put(
            "cells",
            JSONObject().put("0", JSONObject().put("0", JSONArray().put(JSONObject.NULL)))
        )

        assertFalse(hasAnswer(grid))
        assertFalse(hasVisibleAnswer(grid))
        assertFalse(hasAnswer(table))
        assertFalse(hasVisibleAnswer(table))
    }

    @Test
    fun `renderable answer requires payload that will actually draw something`() {
        val answer = JSONObject()
            .put("type", "answer/single")
            .put(
                "options",
                JSONArray().put(
                    JSONObject().put("id", "opt-1").put("text", "Вариант 1")
                )
            )

        assertTrue(hasRenderableAnswer(answer, JSONObject().put("id", "opt-1")))
        assertFalse(hasRenderableAnswer(answer, JSONObject().put("id", JSONObject.NULL)))
        assertFalse(hasRenderableAnswer(answer, JSONObject().put("id", "unknown")))
        assertFalse(
            hasRenderableAnswer(
                JSONObject().put("type", "answer/number"),
                JSONObject().put("number", JSONObject.NULL)
            )
        )
        assertFalse(hasRenderableAnswer(answer, JSONObject().put("@answer_type", "answer/string").put("string", JSONObject.NULL)))
        assertTrue(
            hasRenderableAnswer(
                JSONObject().put("type", "answer/number"),
                JSONObject().put("number", "48")
            )
        )
    }

    @Test
    fun `cdz attempt result dto deserializes null user_answer without JsonObject crash`() {
        val json = """
            {
              "attempt_info": {
                "got_score": 8,
                "max_score": 10
              },
              "results": [
                {
                  "test_group_num": 1,
                  "challenge_tasks": [
                    {
                      "id": 1001,
                      "task_order": 1,
                      "answer": null,
                      "user_answer": null,
                      "answer_feedback": null,
                      "score": 0,
                      "max_score": 1,
                      "status": "WRONG"
                    }
                  ]
                }
              ],
              "groups_context_info": null
            }
        """.trimIndent()

        val dto = GsonBuilder().setLenient().create()
            .fromJson(json, CdzAttemptResultResponse::class.java)
        val task = dto.results!!.single().tasks!!.single()
        assertEquals(1001L, task.id)
        assertTrue(task.userAnswer?.isJsonNull == true)
        assertNull(task.userAnswer?.takeIf { it.isJsonObject }?.asJsonObject)
        assertNull(task.answer?.takeIf { it.isJsonObject }?.asJsonObject)
        assertNull(task.feedback?.takeIf { it.isJsonObject }?.asJsonObject)
    }
}
