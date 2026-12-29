package id.raihanevermore.musefarm

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import android.content.ActivityNotFoundException
import android.content.Intent
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

internal const val STORE_HOST = "musefarmapp.web.app"

/** Toko tampil dari web supaya isinya bisa berubah tanpa memperbarui aplikasi. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun Store(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    AndroidView({ context ->
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    // Tautan luar, misalnya WhatsApp, dibuka di aplikasinya.
                    if (url.host == STORE_HOST && url.getQueryParameter("browser") == null) return false
                    if (url.scheme == "https") {
                        try {
                            view.context.startActivity(Intent(Intent.ACTION_VIEW, url))
                        } catch (_: ActivityNotFoundException) {
                        }
                    }
                    return true
                }
            }
            // Jembatan hanya tersedia bagi halaman toko sendiri.
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(this, "MuseFarmApp", setOf("https://$STORE_HOST")) {
                        _, message, _, mainFrame, reply ->
                    if (mainFrame) scope.launch {
                        val answer = try {
                            when (message.data) {
                                "login" -> "token:" + Sync.googleIdToken(context)
                                "qris" -> { saveQris(context); "saved:" }
                                else -> "error:Tidak dikenal."
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "error:" + Sync.message(e).ifEmpty { "Dibatalkan." }
                        }
                        reply.postMessage(answer)
                    }
                }
            }
            loadUrl("https://$STORE_HOST/")
        }
    }, modifier.fillMaxSize(), onRelease = { it.destroy() })
}


/** QRIS disimpan ke galeri supaya bisa dipindai dari HP yang sama. */
private suspend fun saveQris(context: Context) = withContext(Dispatchers.IO) {
    check(Build.VERSION.SDK_INT >= 29) { "Ambil screenshot QRIS ini, lalu pindai dari galeri." }
    val connection = URL("https://$STORE_HOST/qris.jpg").openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        check(connection.responseCode == 200) { "QRIS belum bisa diunduh." }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "QRIS-MuseFarm.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        }
        val target = checkNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        connection.inputStream.use { input ->
            checkNotNull(context.contentResolver.openOutputStream(target)).use { input.copyTo(it) }
        }
    } finally {
        connection.disconnect()
    }
}
