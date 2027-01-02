package io.github.daddymean.agentickeyboard.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DiagnosticsPrivacyTest {

    private val allowedPermissions = setOf(
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.RECORD_AUDIO",
        "android.permission.SYSTEM_ALERT_WINDOW"
    )

    private val forbiddenSnippets = listOf(
        "java.net",
        "javax.net",
        "okhttp",
        "OkHttp",
        "retrofit",
        "Retrofit",
        "GeminiManager",
        "HttpURLConnection",
        "WorkManager",
        "Firebase",
        "Crashlytics",
        "Sentry"
    )

    @Test
    fun manifestAddsNoPermissionsAndKeepsTheScreenPrivate() {
        val manifest = parse("AndroidManifest.xml")
        val permissions = manifest.getElementsByTagName("uses-permission").let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
                // A tools:node="remove" entry deletes a permission a library tries to merge; it declares nothing.
                .filter { it.getAttributeNS(TOOLS_NS, "node") != "remove" }
                .map { it.getAttributeNS(ANDROID_NS, "name") }.toSet()
        }
        assertEquals(allowedPermissions, permissions)

        val activities = manifest.getElementsByTagName("activity")
        val crash = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(ANDROID_NS, "name") == ".CrashBatteryActivity" }
        assertEquals("false", crash.getAttributeNS(ANDROID_NS, "exported"))
    }

    @Test
    fun diagnosticsCodeHasNoNetworkOrTelemetry() {
        val roots = listOf(
            fileFrom("java/io/github/daddymean/agentickeyboard/diagnostics"),
            fileFrom("java/io/github/daddymean/agentickeyboard/CrashBatteryActivity.kt")
        )
        val files = roots.flatMap { root ->
            if (root.isDirectory) root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
            else listOf(root)
        }
        assertTrue("expected diagnostics sources", files.isNotEmpty())
        files.forEach { file ->
            val text = file.readText()
            forbiddenSnippets.forEach { snippet ->
                assertFalse("${file.name} mentions $snippet", text.contains(snippet))
            }
        }
    }

    private fun parse(pathInMain: String) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
    }.newDocumentBuilder().parse(fileFrom(pathInMain))

    private fun fileFrom(pathInMain: String): File {
        return listOf(File("src/main/$pathInMain"), File("app/src/main/$pathInMain"))
            .firstOrNull { it.exists() }
            ?: throw AssertionError("cannot find src/main/$pathInMain from ${File(".").absolutePath}")
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val TOOLS_NS = "http://schemas.android.com/tools"
    }
}
