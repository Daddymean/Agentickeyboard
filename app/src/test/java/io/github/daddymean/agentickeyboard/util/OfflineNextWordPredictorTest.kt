package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineNextWordPredictorTest {

    @After
    fun resetSingletonState() {
        OfflineNextWordPredictor.shared.clearLearnedBigrams()
        SwipeToTypeEngine.loadDictionary(emptyList())
    }

    @Test
    fun `sentence openers appear at start of input and after sentence punctuation`() {
        val predictor = OfflineNextWordPredictor()
        val atStart = predictor.predictFromContextBeforeCursor("", limit = 4, gate = OfflineNextWordPredictor.PROSE_GATE)
        assertEquals(listOf("I", "The", "We", "It"), atStart)

        val afterPeriod = predictor.predictFromContextBeforeCursor("Done for today. ", limit = 3, gate = OfflineNextWordPredictor.PROSE_GATE)
        assertEquals(listOf("I", "The", "We"), afterPeriod)

        val withPrefix = predictor.predictFromContextBeforeCursor("Sounds great! Th", limit = 3, gate = OfflineNextWordPredictor.PROSE_GATE)
        assertTrue(withPrefix.contains("The"))
        assertTrue(withPrefix.contains("Thanks"))
    }

    @Test
    fun `static bigrams rank expected next words and filter by prefix`() {
        val predictor = OfflineNextWordPredictor()
        val afterThank = predictor.predictFromContextBeforeCursor("thank ", limit = 2, gate = OfflineNextWordPredictor.PROSE_GATE)
        assertEquals("you", afterThank.first())

        val afterLooking = predictor.predictFromContextBeforeCursor("looking f", limit = 3, gate = OfflineNextWordPredictor.PROSE_GATE)
        assertEquals("forward", afterLooking.first())
        assertTrue(afterLooking.contains("for"))

        val capitalizedPrefix = predictor.predictFromContextBeforeCursor("going T", limit = 2, gate = OfflineNextWordPredictor.PROSE_GATE)
        assertEquals("To", capitalizedPrefix.first())
    }

    @Test
    fun `personal bigram observation boosts user transitions and respects bounds and clear`() {
        val predictor = OfflineNextWordPredictor(maxLearnedContexts = 3, maxFollowersPerContext = 2)
        assertTrue(predictor.observePair("project", "roadmap", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertTrue(predictor.observePair("project", "roadmap", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertTrue(predictor.observePair("project", "status", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertTrue(predictor.observePair("project", "ephemeral", gate = OfflineNextWordPredictor.PROSE_GATE))

        val preds = predictor.predictNextWords("project", limit = 3, gate = OfflineNextWordPredictor.PROSE_GATE)
        assertEquals("roadmap", preds.first())
        // Follower cap of 2 keeps the higher-count "roadmap" + latest "ephemeral".
        assertEquals(2, preds.size)

        // LRU context eviction at cap 3.
        assertTrue(predictor.observePair("alpha", "one", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertTrue(predictor.observePair("beta", "two", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertTrue(predictor.observePair("gamma", "three", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertEquals(3, predictor.learnedContextCount())

        predictor.clearLearnedBigrams()
        assertEquals(0, predictor.learnedContextCount())
        assertTrue(predictor.predictNextWords("project", limit = 3, gate = OfflineNextWordPredictor.PROSE_GATE).isEmpty())
    }

    @Test
    fun `sensitive incognito otp terminal and paused gates block learning and prediction`() {
        val predictor = OfflineNextWordPredictor()

        val passwordGate = OfflineNextWordPredictor.EditorGate(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        val incognitoFlagGate = OfflineNextWordPredictor.EditorGate(
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        )
        val privateIncognitoGate = OfflineNextWordPredictor.EditorGate(
            privateImeOptions = "com.google.android.inputmethod.latin.noPersonalizedLearning"
        )
        val otpHintGate = OfflineNextWordPredictor.EditorGate(
            inputType = InputType.TYPE_CLASS_NUMBER,
            hints = listOf("verification_code")
        )
        val cardHintGate = OfflineNextWordPredictor.EditorGate(
            hints = listOf("creditCardNumber")
        )
        val terminalNullGate = OfflineNextWordPredictor.EditorGate(
            inputType = InputType.TYPE_NULL
        )
        val termuxPkgGate = OfflineNextWordPredictor.EditorGate(
            packageName = "com.termux"
        )
        val pausedGate = OfflineNextWordPredictor.EditorGate(
            learningPaused = true
        )

        val sensitiveGates = listOf(
            passwordGate,
            incognitoFlagGate,
            privateIncognitoGate,
            otpHintGate,
            cardHintGate,
            terminalNullGate,
            termuxPkgGate
        )

        for (gate in sensitiveGates) {
            assertFalse(predictor.observePair("secret", "phrase", gate))
            assertTrue(predictor.predictNextWords("thank", gate = gate).isEmpty())
            assertTrue(predictor.predictFromContextBeforeCursor("thank ", gate = gate).isEmpty())
        }

        // Learning paused blocks observePair even in a normal prose editor, while static prediction remains available.
        assertFalse(predictor.observePair("custom", "token", pausedGate))
        assertEquals(0, predictor.learnedContextCount())
        assertEquals("you", predictor.predictNextWords("thank", gate = pausedGate).first())
    }

    @Test
    fun `token hygiene rejects digits secrets urls emails and self-loops`() {
        val predictor = OfflineNextWordPredictor()
        assertFalse(predictor.observePair("code", "482910", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertFalse(predictor.observePair("user@example.com", "hello", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertFalse(predictor.observePair("https://example.com", "page", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertFalse(predictor.observePair("api", "sk_live_secret", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertFalse(predictor.observePair("same", "SAME", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertFalse(predictor.observePair("supercalifragilisticexpialidocious", "word", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertEquals(0, predictor.learnedContextCount())

        // Standard contraction is allowed.
        assertTrue(predictor.observePair("don't", "worry", gate = OfflineNextWordPredictor.PROSE_GATE))
        assertEquals("worry", predictor.predictNextWords("don't", limit = 1, gate = OfflineNextWordPredictor.PROSE_GATE).first())
    }

    @Test
    fun `inflection extraction captures deliberate turning corners and filters collinear points`() {
        val w = SwipeToTypeEngine.keyCenters.getValue('w')
        val e = SwipeToTypeEngine.keyCenters.getValue('e')
        val r = SwipeToTypeEngine.keyCenters.getValue('r')
        val t = SwipeToTypeEngine.keyCenters.getValue('t')
        val b = SwipeToTypeEngine.keyCenters.getValue('b')
        val n = SwipeToTypeEngine.keyCenters.getValue('n')

        // Straight horizontal run w -> e -> r -> t has 0 interior corners.
        val straight = OfflineNextWordPredictor.extractInflectionPoints(listOf(w, e, r, t))
        assertEquals(listOf(w, t), straight)

        // w -> t -> b -> n turns sharply downward at 't' and right at 'b'.
        val bent = OfflineNextWordPredictor.extractInflectionPoints(listOf(w, e, r, t, b, n))
        assertTrue(bent.contains(t))
        assertTrue(bent.contains(b))
    }

    @Test
    fun `contextual glide rescoring disambiguates ambiguous swipe paths with bigram prior and blocks sensitive editors`() {
        SwipeToTypeEngine.loadDictionary(listOf("want", "went", "wait", "west", "the", "and"))
        val w = SwipeToTypeEngine.keyCenters.getValue('w')
        val a = SwipeToTypeEngine.keyCenters.getValue('a')
        val e = SwipeToTypeEngine.keyCenters.getValue('e')
        val n = SwipeToTypeEngine.keyCenters.getValue('n')
        val t = SwipeToTypeEngine.keyCenters.getValue('t')

        // Midpoint between 'a' and 'e' creates an ambiguous w-(a/e)-n-t gesture.
        val midAE = SwipePoint((a.x + e.x) * 0.5f, (a.y + e.y) * 0.5f)
        val ambiguousPath = listOf(w, midAE, n, t)

        val afterI = SwipeToTypeEngine.getBestContextualSwipeWord(
            rawPath = ambiguousPath,
            previousWord = "I",
            gate = OfflineNextWordPredictor.PROSE_GATE
        )
        val afterShe = SwipeToTypeEngine.getBestContextualSwipeWord(
            rawPath = ambiguousPath,
            previousWord = "she",
            gate = OfflineNextWordPredictor.PROSE_GATE
        )
        assertEquals("want", afterI)
        assertEquals("went", afterShe)

        // Sensitive/terminal editor refuses contextual swipe decoding.
        val terminalGate = OfflineNextWordPredictor.EditorGate(packageName = "com.termux")
        assertNull(
            SwipeToTypeEngine.getBestContextualSwipeWord(
                rawPath = ambiguousPath,
                previousWord = "I",
                gate = terminalGate
            )
        )
    }
}
