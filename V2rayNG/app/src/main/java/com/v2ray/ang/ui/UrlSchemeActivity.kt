package com.v2ray.ang.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.main.MainActivity
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLDecoder

/**
 * Handles share intents and one-tap links:
 *   tim3ray://install-sub?url=<encoded sub url>&connect=1#Name
 *   tim3ray://install-config?url=<encoded vless://... link>&connect=1
 * (v2rayng:// links keep working.)
 *
 * TIM3Ray change: the import finishes before MainActivity opens, and with connect=1
 * the imported server is selected and the VPN starts straight away.
 */
class UrlSchemeActivity : BaseComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            when (intent.action) {
                Intent.ACTION_SEND -> {
                    if ("text/plain" == intent.type) {
                        importAndOpen(intent.getStringExtra(Intent.EXTRA_TEXT), null, autoConnect = false)
                    } else {
                        openMain(autoConnect = false)
                    }
                }

                Intent.ACTION_VIEW -> {
                    val uri: Uri? = intent.data
                    when (uri?.host) {
                        "install-config", "install-sub" -> {
                            val connect = uri.getQueryParameter("connect")
                                .let { it == "1" || it.equals("true", ignoreCase = true) }
                            importAndOpen(uri.getQueryParameter("url"), uri.fragment, connect)
                        }

                        else -> {
                            toastError(R.string.toast_failure)
                            openMain(autoConnect = false)
                        }
                    }
                }

                else -> openMain(autoConnect = false)
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Error processing URL scheme", e)
            openMain(autoConnect = false)
        }
    }

    @Composable
    override fun ScreenContent() {
    }

    private fun openMain(autoConnect: Boolean) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_AUTO_CONNECT, autoConnect)
        )
        finish()
    }

    private fun importAndOpen(uriString: String?, fragment: String?, autoConnect: Boolean) {
        if (uriString.isNullOrEmpty()) {
            openMain(autoConnect = false)
            return
        }

        var decodedUrl = URLDecoder.decode(uriString, "UTF-8")
        val uri = Uri.parse(decodedUrl)
        if (uri != null && uri.fragment.isNullOrEmpty() && !fragment.isNullOrEmpty()) {
            decodedUrl += "#${fragment}"
        }
        // Don't log the full link: it carries the user's credentials.
        LogUtil.i(AppConfig.TAG, "UrlScheme: importing link (autoConnect=$autoConnect)")

        lifecycleScope.launch(Dispatchers.IO) {
            val (count, countSub) = try {
                AngConfigManager.importBatchConfig(decodedUrl, "", false)
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "UrlScheme: import failed", e)
                0 to 0
            }
            val selected = if (autoConnect) selectImportedServer(decodedUrl, count, countSub) else false

            withContext(Dispatchers.Main) {
                if (count + countSub > 0) {
                    toast(R.string.import_subscription_success)
                } else {
                    toast(R.string.import_subscription_failure)
                }
                // Connect if we picked a server, or if the link was already imported before
                // (importBatchConfig returns 0 for a duplicate subscription) and one is selected.
                openMain(autoConnect = autoConnect && (selected || !MmkvManager.getSelectServer().isNullOrEmpty()))
            }
        }
    }

    /** Selects the first server that this link brought in. Returns true when a server was selected. */
    private fun selectImportedServer(link: String, count: Int, countSub: Int): Boolean {
        val firstGuid = if (countSub > 0 || count <= 0) {
            val linkNoFragment = link.substringBefore('#')
            MmkvManager.decodeSubscriptions()
                .firstOrNull { it.subscription.url.substringBefore('#') == linkNoFragment }
                ?.let { MmkvManager.decodeServerList(it.guid).firstOrNull() }
        } else {
            MmkvManager.decodeServerList("").firstOrNull()
        }
        if (firstGuid.isNullOrEmpty()) return false
        MmkvManager.setSelectServer(firstGuid)
        return true
    }
}
