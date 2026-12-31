package id.raihanevermore.musefarm

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.padding
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

private const val ORIGIN = "https://appassets.androidplatform.net"
private val fields = listOf("id", "title", "account", "at", "status", "note")

/** Stok konten di HP ini. Bentuknya sama dengan `Card` di Windows. */
internal fun SharedPreferences.cards(): List<JSONObject> = all.mapNotNull { (key, value) ->
    if (!key.startsWith("card-") || value !is String) null else runCatching { JSONObject(value) }.getOrNull()
}

internal fun SharedPreferences.saveCard(source: JSONObject) {
    val card = JSONObject()
    fields.forEach { card.put(it, source.optString(it).take(2000)) }
    val id = card.getString("id")
    require(id.matches(Regex("[A-Za-z0-9-]{1,40}")) && card.getString("title").isNotBlank()) { "Isian tidak sah." }
    edit().putString("card-$id", card.toString()).apply()
}

internal fun SharedPreferences.removeCard(id: String) = edit().remove("card-$id").apply()

/** Jawaban untuk halaman Beranda: isi stok dan keadaan akun. */
private fun answer(context: Context, prefs: SharedPreferences, message: String): String = try {
    val request = JSONObject(message)
    when (request.getString("op")) {
        "save" -> prefs.saveCard(request.getJSONObject("card"))
        "remove" -> prefs.removeCard(request.getString("id"))
        "copy" -> (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("MuseFarm", request.getString("text")))
    }
    val accounts = prefs.getStringSet("ids", emptySet()).orEmpty().map { prefs.account(it) }.sortedWith(compareBy(nameOrder) { it.name }).map {
        JSONObject().put("id", it.id).put("name", it.name).put("login", it.login).put("percent", it.percent ?: JSONObject.NULL)
    }
    JSONObject().put("cards", JSONArray(prefs.cards())).put("accounts", JSONArray(accounts)).toString()
} catch (e: Exception) {
    JSONObject().put("error", e.message ?: "Gagal.").toString()
}

/** Beranda, stok + ACC, kalender, dan kantor. Halamannya dibawa di dalam APK. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun BoardScreen(prefs: SharedPreferences, modifier: Modifier = Modifier) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        Text("Perbarui Android System WebView untuk membuka Beranda.", modifier.padding(20.dp))
        return
    }
    val light = MaterialTheme.colorScheme.background.luminance() > .5f
    AndroidView({ context ->
        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            setBackgroundColor(0)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    assets.shouldInterceptRequest(request.url)

                // Halaman ini tidak boleh berpindah ke mana pun.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            }
            WebViewCompat.addWebMessageListener(this, "MuseFarmBoard", setOf(ORIGIN)) { _, message, _, mainFrame, reply ->
                if (mainFrame) reply.postMessage(answer(context, prefs, message.data.orEmpty()))
            }
        }
    }, modifier, onRelease = { it.destroy() }, update = {
        val url = "$ORIGIN/assets/board/index.html" + if (light) "#terang" else ""
        if (it.tag != url) {
            it.tag = url
            // Parameter waktu memaksa muat ulang saat tema berganti.
            it.loadUrl(Uri.parse(url).buildUpon().encodedQuery("t=${System.currentTimeMillis()}").build().toString())
        }
    })
}
