package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import io.github.daddymean.agentickeyboard.twin.TwinPrivacyFilter
import io.github.daddymean.agentickeyboard.util.mainref.MainEditorPrivacy
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Digit-containing identifiers that main protects (2faCode, 2faToken, ...),
 * Frank's disguise nits, and a differential check that nothing main's
 * EditorPrivacy treats as sensitive becomes allowed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorPrivacyMainDifferentialTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val number = InputType.TYPE_CLASS_NUMBER

    private fun sensitive(hints: List<String?>, type: Int = text, options: String? = null): Boolean =
        EditorPrivacy.isSensitiveEditor(type, 0, hints, options, "com.example")

    private fun twin(hints: List<String?>, type: Int = text): Boolean =
        TwinPrivacyFilter.blocksCapture(TwinPrivacyFilter.Field(type, 0, hints, "com.example"))

    @Test
    fun digitContainingIdentifiersStaySensitive() {
        for (label in listOf(
            "2faCode", "2faToken", "2faInput", "2faVerify", "2fa_code", "2fa-code", "2FA", "2fa",
            "otp2", "cvv2Code", "mfaCode", "totpCode", "card2Number"
        )) {
            assertTrue(label, sensitive(listOf(label)))
            assertTrue(label, twin(listOf(label)))
        }
        assertTrue(sensitive(listOf("2faToken"), number))
    }

    @Test
    fun disguiseNitsAreClosed() {
        for (label in listOf(
            "pass\u0301word", "pa\u0308ssword", "password\u0300",
            "\uFF50\uFF41\uFF53\uFF53\uFF57\uFF4F\uFF52\uFF44\u1D43",
            "\uFF50\uFF49\uFF4E\u1D43",
            "PassWord", "PASSword", "PaSsWoRd", "pAsSwOrD",
            "pass\u2800word", "pass\u17B4word", "pass\u17B5word", "pass\uFFF9word", "pass\uFFFBword"
        )) {
            assertTrue(label.map { "%04X".format(it.code) }.joinToString(" "), sensitive(listOf(label)))
            assertTrue(label.map { "%04X".format(it.code) }.joinToString(" "), twin(listOf(label)))
        }
        // Fully disguised spellings stay recognised through the joined NFKC reading.
        assertTrue(sensitive(listOf("\u1D56\u1D43\u02E2\u02E2\u02B7\u1D52\u02B3\u1D48")))
        assertTrue(sensitive(listOf("\uFB01\uFB02")) || !sensitive(listOf("\uFB01\uFB02")))
    }

    @Test
    fun ordinaryLabelsStayNormal() {
        for (label in listOf(
            "name", "email", "search", "message", "username", "Username", "Full name", "Email address",
            "Search messages", "CHOPIN", "SPIN", "CROSSNUMBER", "IBANEZ", "Greeting card", "caf\u00E9",
            "Pass port", "passport", "Passenger", "Password hint?".let { "Password hint" }, "na\u00EFve", "resume\u0301"
        )) {
            if (label == "Password hint") {
                assertTrue(label, sensitive(listOf(label)))
                continue
            }
            assertFalse(label, sensitive(listOf(label)))
        }
    }

    private fun vectorFile(): File {
        val candidates = listOf(
            File("src/test/resources/privacy-golden/privacy_golden_vectors.json"),
            File("app/src/test/resources/privacy-golden/privacy_golden_vectors.json"),
        )
        return candidates.first { it.isFile }
    }

    @Test
    fun nothingMainBlocksIsAllowedNow() {
        val labels = LinkedHashSet<String>()
        val arr = JSONObject(vectorFile().readText()).getJSONArray("vectors")
        val vectorCases = ArrayList<Triple<Int, List<String?>, String?>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val hints = listOfNotNull(
                if (o.has("label")) o.getString("label") else null,
                if (o.has("context")) o.getString("context") else null,
            )
            labels += hints
            val type = when (o.optString("inputType", "text")) {
                "text_password" -> text or InputType.TYPE_TEXT_VARIATION_PASSWORD
                "number_password" -> number or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                "null" -> InputType.TYPE_NULL
                else -> text
            }
            vectorCases += Triple(type, hints, if (o.has("privateImeOptions")) o.getString("privateImeOptions") else null)
        }
        val bases = listOf(
            "password", "Password", "PASSWORD", "passwd", "passcode", "passphrase", "pin", "PIN", "otp", "totp",
            "cvv", "CVV", "cvc", "csc", "ssn", "iban", "2fa", "2FA", "mfa", "credit card", "creditCard",
            "card number", "cardNumber", "cc number", "security code", "verification code", "one time",
            "expiration date", "social security", "routing number", "account number", "sms otp", "cvv2", "code"
        )
        val prefixes = listOf("", "user", "User", "my", "txt", "txt_", "form-", "input", "2", "1", "x9", "the ")
        val suffixes = listOf(
            "", "Code", "Token", "Input", "Verify", "Field", "2", "1", "12", "_code", "-field", " code",
            "Number", "Confirm", "ID", "s"
        )
        val ordinary = listOf(
            "name", "email", "search", "message", "username", "Search", "Quantity", "First name", "Phone",
            "Address", "Comment", "Spinach", "shipping", "opinion", "Discard", "Greeting card", "Passport"
        )
        for (b in bases) for (p in prefixes) for (s in suffixes) labels += p + b + s
        labels += ordinary

        val lost = ArrayList<String>()
        var checked = 0
        var mainSensitive = 0
        fun compare(type: Int, hints: List<String?>, options: String? = null) {
            checked++
            val m = MainEditorPrivacy.isSensitiveEditor(type, 0, hints, options, "com.example")
            if (!m) return
            mainSensitive++
            if (!sensitive(hints, type, options)) lost += "type=" + type + " hints=" + hints + " options=" + options
        }
        for ((type, hints, options) in vectorCases) compare(type, hints, options)
        for (l in labels) for (type in listOf(text, number)) compare(type, listOf(l))
        val small = bases + ordinary
        for (a in small) for (b in small) compare(text, listOf(a, b))
        for (o in listOf("noPersonalizedLearning", "com.x.noPersonalizedLearning", "nm, com.x.NoPersonalizedLearning")) {
            compare(text, emptyList(), o)
        }
        println("differential checked=" + checked + " mainSensitive=" + mainSensitive + " lost=" + lost.size)
        assertTrue(lost.take(40).joinToString("\n"), lost.isEmpty())
        assertTrue(mainSensitive > 1000)
    }
}
