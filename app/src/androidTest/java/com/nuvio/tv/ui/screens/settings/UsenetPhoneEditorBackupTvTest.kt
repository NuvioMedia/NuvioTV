package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.nuvio.tv.MainActivity
import com.nuvio.tv.R
import com.nuvio.tv.core.usenet.*
import com.nuvio.tv.ui.theme.NuvioTheme
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsenetPhoneEditorBackupTvTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val device get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var model: UsenetSourcesViewModel
    private fun label(id: Int) = device.targetContext.getString(id)
    private fun node(id: Int) = compose.onNodeWithText(label(id))

    private fun waitFor(id: Int) {
        compose.waitUntil(30_000) { compose.onAllNodesWithText(label(id)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun press(id: Int, alreadyFocused: Boolean = false) {
        waitFor(id)
        val choice = node(id)
        if (!alreadyFocused) choice.performSemanticsAction(SemanticsActions.RequestFocus)
        choice.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
    }

    private fun typePassphrase(id: Int, phrase: String) {
        compose.onNodeWithTag(label(id)).performTextInput(phrase)
    }

    private fun openEditor(): Editor {
        compose.activityRule.scenario.onActivity { activity ->
            model = ViewModelProvider(activity)[UsenetSourcesViewModel::class.java]
            activity.setContent {
                NuvioTheme {
                    Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background)
                        .padding(horizontal = 54.dp, vertical = 24.dp)) {
                        UsenetSettingsContent(remember { FocusRequester() }, sourcesViewModel = model)
                    }
                }
            }
        }
        compose.waitUntil(30_000) { model.uiState.value.loaded }
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(label(R.string.usenet_phone_setup)))
        press(R.string.usenet_phone_setup)
        repeat(30) {
            SystemClock.sleep(350)
            val bitmap = device.uiAutomation.takeScreenshot() ?: return@repeat
            val code = try { decodeQr(bitmap) } finally { bitmap.recycle() }
            if (code != null) {
                val url = Uri.parse(code)
                val token = url.fragment?.let { Uri.parse("?$it").getQueryParameter("t") }
                check(url.scheme == "http" && url.path == "/" && url.port in 8100..8109 && url.query == null &&
                    token != null && token.matches(Regex("[0-9a-f]{32}"))) { "Expected paired editor link with a fragment-only token" }
                val editor = Editor(url.port, token)
                if (InstrumentationRegistry.getArguments().getString("phoneBrowser") == "true") editor.connectBrowser()
                return editor
            }
        }
        error("Unable to read the paired editor QR")
    }

    private fun decodeQr(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))
        return runCatching { QRCodeReader().decode(image, mapOf(DecodeHintType.TRY_HARDER to true)).text }.getOrNull()
    }

    private fun captureModal(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capturePhoneModals") != "true") return
        if (compose.onAllNodesWithText(label(R.string.usenet_phone_editor_qr_hint)).fetchSemanticsNodes().isNotEmpty()) {
            error("Refusing to capture the paired editor QR")
        }
        val bitmap = requireNotNull(device.uiAutomation.takeScreenshot())
        try {
            check(decodeQr(bitmap) == null) { "Refusing to save a QR capture" }
            val folder = File(requireNotNull(device.targetContext.getExternalFilesDir(null)), "tv-captures")
            folder.mkdirs()
            File(folder, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private class Editor(private val port: Int, private val token: String) {
        private var browser = false

        fun connectBrowser() {
            broker("/connect", "$port\n$token".encodeToByteArray())
            browser = true
        }

        private fun broker(path: String, payload: ByteArray? = null): ByteArray =
            http(18141, path, payload, 200, null, null)

        fun call(path: String, expect: Int = 200, requestId: String? = null, post: ByteArray? = null): ByteArray {
            return http(port, path, post, expect, requestId, token)
        }

        private fun http(port: Int, path: String, post: ByteArray?, expect: Int, requestId: String?, auth: String?): ByteArray {
            // Never print or attach the authenticated link or response body to failures.
            val conn = URL("http://127.0.0.1:$port$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
            return try {
                conn.connectTimeout = 8_000
                conn.readTimeout = if (auth == null) 35_000 else 8_000
                auth?.let { conn.setRequestProperty("x-setup-token", it) }
                requestId?.let { conn.setRequestProperty("x-backup-request", it) }
                if (post != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    if (post.isNotEmpty()) conn.setRequestProperty("Content-Type", "application/octet-stream")
                    conn.setFixedLengthStreamingMode(post.size)
                    conn.outputStream.use { it.write(post) }
                }
                val status = conn.responseCode
                check(status == expect) { "Unexpected editor HTTP status: $status (expected $expect)" }
                if (status >= 400) byteArrayOf() else conn.inputStream.use { it.readBytes() }
            } finally { conn.disconnect() }
        }

        fun request(operation: String, payload: ByteArray = byteArrayOf()): String {
            if (browser) {
                broker(if (operation == "import") "/upload" else "/$operation", payload)
                // The broker drives the phone UI; the request ID stays in that browser.
                return ""
            }
            return JSONObject(call("/api/backup/$operation", 202, post = payload).decodeToString())
                .getString("requestId")
        }

        fun assertWaiting(id: String) {
            if (!browser) {
                check(status(id) == "waiting")
                call("/api/backup/download", expect = 404, requestId = id)
            }
        }

        private fun status(id: String): String =
            JSONObject(call("/api/backup/status", requestId = id).decodeToString()).getString("status")

        fun waitStatus(id: String, expected: String) {
            if (browser) {
                broker("/$expected")
                return
            }
            repeat(100) {
                if (status(id) == expected) return
                SystemClock.sleep(150)
            }
            error("Editor did not reach expected state: $expected")
        }

        fun download(id: String): ByteArray {
            if (browser) return broker("/download")
            waitStatus(id, "ready")
            val file = call("/api/backup/download", requestId = id)
            call("/api/backup/download", expect = 404, requestId = id)
            return file
        }

        fun assertAvailable() { check(call("/api/sources").isNotEmpty()) }
    }

    @Test fun pairedPhoneBackupUsesOriginalSessionAndRequiresTvApproval() {
        val editor = openEditor()
        editor.assertAvailable()
        val phrase = "sample editor passphrase"
        val providers = listOf(UsenetProvider(name = "Sample server", host = "news.example.invalid",
            username = "sample-login", password = "sample-password"))
        val indexers = listOf(UsenetIndexer(name = "Sample indexer", apiUrl = "https://index.example.invalid",
            apiKey = "sample-index-key"))
        val search = UsenetSourceConfiguration(providers = providers, indexers = indexers, minResolution = 1080)
        val tuning = UsenetConfiguration(profile = "throughput", readAhead = 128, allowPrivateNetwork = true)
        val imported = phrase.toCharArray().let { key ->
            try { UsenetBackup.export(tuning, search, key) } finally { key.fill('\u0000') }
        }

        val canceled = editor.request("export/settings")
        editor.assertWaiting(canceled)
        waitFor(R.string.usenet_backup_editor_tv_allow)
        captureModal("TV-Paired-Export-Approval")
        press(R.string.action_cancel, alreadyFocused = true)
        editor.waitStatus(canceled, "canceled")
        editor.assertAvailable()

        val fullImport = editor.request("import", imported)
        waitFor(R.string.usenet_backup_unlock)
        typePassphrase(R.string.usenet_backup_passphrase, "wrong passphrase")
        press(R.string.usenet_backup_unlock)
        waitFor(R.string.usenet_backup_passphrase_failed)
        editor.assertWaiting(fullImport)
        typePassphrase(R.string.usenet_backup_passphrase, phrase)
        press(R.string.usenet_backup_unlock)
        waitFor(R.string.usenet_backup_settings_only)
        node(R.string.usenet_backup_settings_only).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        press(R.string.usenet_backup_include_credentials, alreadyFocused = true)
        waitFor(R.string.usenet_backup_import_title)
        captureModal("TV-Paired-Import-Review")
        node(R.string.action_cancel).assertIsFocused()
        press(R.string.action_import)
        editor.waitStatus(fullImport, "imported")
        compose.waitUntil(20_000) { model.uiState.value.configuration.providers == providers }
        check(model.uiState.value.configuration.indexers == indexers)
        check(model.uiState.value.configuration.minResolution == 1080)
        check(!UsenetSettings.read(device.targetContext).allowPrivateNetwork)
        editor.assertAvailable()

        val plainExport = editor.request("export/settings")
        press(R.string.usenet_backup_editor_tv_allow)
        val plain = editor.download(plainExport)
        check(!UsenetBackup.isEncrypted(plain))
        for (secret in listOf("sample-login", "sample-password", "sample-index-key", "example.invalid")) {
            check(!plain.decodeToString().contains(secret))
        }

        val fullExport = editor.request("export/credentials")
        waitFor(R.string.usenet_backup_editor_tv_prepare)
        captureModal("TV-Paired-Protect")
        typePassphrase(R.string.usenet_backup_passphrase, phrase)
        typePassphrase(R.string.usenet_backup_passphrase_confirm, phrase)
        press(R.string.usenet_backup_editor_tv_prepare)
        val protected = editor.download(fullExport)
        val plan = phrase.toCharArray().let { key ->
            try { UsenetBackup.prepare(protected, key, UsenetConfiguration(), UsenetSourceConfiguration()) }
            finally { key.fill('\u0000') }
        }
        check(plan.sources.providers == providers && plan.sources.indexers == indexers)
        check(plan.playback.readAhead == 128 && !plan.playback.allowPrivateNetwork)

        val settingsScopeFile = phrase.toCharArray().let { key ->
            try {
                UsenetBackup.export(tuning.copy(allowPrivateNetwork = false), search.copy(
                    providers = emptyList(), indexers = emptyList(), minResolution = 720
                ), key)
            } finally { key.fill('\u0000') }
        }
        val settingsImport = editor.request("import", settingsScopeFile)
        waitFor(R.string.usenet_backup_unlock)
        typePassphrase(R.string.usenet_backup_passphrase, phrase)
        press(R.string.usenet_backup_unlock)
        press(R.string.usenet_backup_settings_only, alreadyFocused = true)
        waitFor(R.string.usenet_backup_import_keep_sources)
        press(R.string.action_import)
        editor.waitStatus(settingsImport, "imported")
        compose.waitUntil(20_000) { model.uiState.value.configuration.minResolution == 720 }
        check(model.uiState.value.configuration.providers == providers)
        check(model.uiState.value.configuration.indexers == indexers)
        editor.assertAvailable()
    }
}
