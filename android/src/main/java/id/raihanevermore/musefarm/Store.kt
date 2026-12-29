package id.raihanevermore.musefarm

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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
    AndroidView({ context ->
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    // Pembelian dan tautan luar dibuka di browser HP.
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
            loadUrl("https://$STORE_HOST/")
        }
    }, modifier.fillMaxSize(), onRelease = { it.destroy() })
}

@Composable
internal fun OpenStoreButton() {
    val context = androidx.compose.ui.platform.LocalContext.current
    OutlinedButton({
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://$STORE_HOST/")))
        } catch (_: ActivityNotFoundException) {
        }
    }, Modifier.fillMaxWidth()) { Text("Beli atau buka pembelianmu di browser") }
}
