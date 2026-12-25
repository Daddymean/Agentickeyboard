package io.github.daddymean.agentickeyboard.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

/**
 * LAB-021 guard: the early exit in QuickAnswers.answer must not change any answer. Compares
 * it with the original logic (QuickAnswersLegacy, copied from main before LAB-021) over every
 * prefix of random drafts built from words, numbers, units, operators, date words and spaces.
 */
class QuickAnswersEquivalenceTest {

    private fun norm(a: Any?): String? = a?.toString()

    @Test
    fun fastPathMatchesOriginal() {
        val today = LocalDate.of(2026, 12, 19)
        val pieces = listOf(
            "hello", "friday", "Friday", "FRIDAY", "monday", "next", "this", "last", "week", "weeks", "day", "days",
            "month", "months", "ago", "in", "5", "3.5", "-2", "12*7=", "(3+4)x2=", "km", "mi", "72f", "20c", "60mph", "lb",
            "5km", "f", "c", "=", "m", "kg", "1,5", "fri", "days.", "week,", "tomorrow", "7=", "%", "3", "Days",
            "thursDAY", "ago", "in", "monday"
        )
        val rnd = Random(11)
        var checked = 0
        var answered = 0
        repeat(20_000) {
            val text = (0 until rnd.nextInt(1, 5)).joinToString(if (rnd.nextInt(10) == 0) "  " else " ") { pieces[rnd.nextInt(pieces.size)] } +
                if (rnd.nextBoolean()) "" else " "
            for (n in 0..text.length) {
                val prefix = text.take(n)
                val expected = QuickAnswersLegacy.answer(prefix, today)
                val actual = QuickAnswers.answer(prefix, today)
                assertEquals("draft [$prefix]", norm(expected), norm(actual))
                checked++
                if (actual != null) answered++
            }
        }
        println("LAB-021 QuickAnswers equivalence: $checked prefixes checked, $answered produced an answer")
    }
}
