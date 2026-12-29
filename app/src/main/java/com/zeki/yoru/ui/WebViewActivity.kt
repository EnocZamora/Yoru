package com.zeki.yoru.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.zeki.yoru.R
import com.zeki.yoru.core.HttpClient
import com.zeki.yoru.databinding.ActivityWebviewBinding

class WebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebviewBinding
    private var pageUrl: String = ""
    private var referer: String? = null
    private var userAgent: String = HttpClient.DEFAULT_UA

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pageUrl = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        referer = intent.getStringExtra(EXTRA_REFERER)
        userAgent = intent.getStringExtra(EXTRA_USER_AGENT)
            ?.takeIf { it.isNotBlank() }
            ?: HttpClient.DEFAULT_UA
        val title = intent.getStringExtra(EXTRA_TITLE)?.trim().orEmpty()
        binding.webTitle.text = title.ifBlank { hostOf(pageUrl) ?: getString(R.string.web_player) }

        binding.backButton.setOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        configureWebView()

        if (pageUrl.isBlank()) {
            showError()
        } else {
            loadPage(pageUrl)
        }
    }

    override fun onPause() {
        super.onPause()
        if (::binding.isInitialized) binding.webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) binding.webView.onResume()
    }

    override fun onDestroy() {
        if (::binding.isInitialized) {
            binding.webView.apply {
                stopLoading()
                loadUrl("about:blank")
                webChromeClient = null
                webViewClient = WebViewClient()
                settings.javaScriptEnabled = false
                clearHistory()
                clearCache(true)
                removeAllViews()
                destroy()
            }
        }
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        binding.webView.setBackgroundColor(getColor(R.color.yoru_bg))
        val settings = binding.webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.userAgentString = userAgent
        settings.builtInZoomControls = false
        settings.displayZoomControls = false

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.webProgress.progress = newProgress
                if (newProgress in 1..99) {
                    binding.webProgress.fadeIn(120L)
                } else if (newProgress >= 100) {
                    binding.webProgress.fadeOut(120L)
                }
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                binding.webError.fadeOut()
                binding.webProgress.progress = 0
                binding.webProgress.fadeIn(120L)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.webProgress.fadeOut(120L)
                binding.webError.fadeOut()
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request == null || request.isForMainFrame) {
                    Log.w(TAG, "Error WebView: ${error?.description} url=${request?.url}")
                    showError()
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val target = request?.url?.toString().orEmpty()
                val scheme = request?.url?.scheme?.lowercase()
                return when (scheme) {
                    "http", "https" -> false
                    else -> true
                }.also { blocked ->
                    if (blocked && target.isNotBlank()) {
                        Log.d(TAG, "Esquema bloqueado en WebView: $target")
                    }
                }
            }
        }
    }

    private fun loadPage(url: String) {
        val headers = mutableMapOf<String, String>()
        referer?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }
        headers["User-Agent"] = userAgent
        binding.webView.loadUrl(url, headers)
    }

    private fun showError() {
        binding.webProgress.fadeOut(120L)
        binding.webError.text = getString(R.string.web_player_error)
        binding.webError.fadeIn()
    }

    private fun hostOf(url: String): String? = runCatching {
        android.net.Uri.parse(url).host?.takeIf { it.isNotBlank() }
    }.getOrNull()

    companion object {
        private const val TAG = "WebViewActivity"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_URL = "url"
        private const val EXTRA_REFERER = "referer"
        private const val EXTRA_USER_AGENT = "userAgent"

        fun newIntent(
            context: Context,
            url: String,
            headers: Map<String, String> = emptyMap(),
            title: String? = null,
        ): Intent = Intent(context, WebViewActivity::class.java).apply {
            if (!title.isNullOrBlank()) putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_URL, url)
            headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                ?.value
                ?.takeIf { it.isNotBlank() }
                ?.let { putExtra(EXTRA_REFERER, it) }
            headers.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
                ?.takeIf { it.isNotBlank() }
                ?.let { putExtra(EXTRA_USER_AGENT, it) }
        }
    }
}
