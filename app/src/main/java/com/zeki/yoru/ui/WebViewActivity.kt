package com.zeki.yoru.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.HistoryMetadata
import com.zeki.yoru.core.HistoryStorage
import com.zeki.yoru.core.HttpClient
import com.zeki.yoru.core.ImmersiveMode
import com.zeki.yoru.core.ServerResolver
import com.zeki.yoru.core.ThemeId
import com.zeki.yoru.core.WebDataSaver
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivityWebviewBinding
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

class WebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebviewBinding
    private var pageUrl: String = ""
    private var historyRecorded: Boolean = false
    private var requestHeaders: Map<String, String> = emptyMap()
    private var userAgent: String = HttpClient.DEFAULT_UA
    private var dataSaverActive: Boolean = false
    private var historyStorage: HistoryStorage? = null
    private var historyMetadata: HistoryMetadata? = null

    private val handler = Handler(Looper.getMainLooper())
    private val documentHosts = CopyOnWriteArraySet<String>()
    private val blockedRequests = AtomicInteger(0)

    @Volatile
    private var pageHost: String? = null

    private var topBarVisible = true
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownTime = 0L
    private var touchSlop = 0
    private var appliedPaletteId: ThemeId? = null

    private val hideTopBarRunnable = Runnable { hideTopBar() }
    private val hideNoticeRunnable = Runnable {
        if (::binding.isInitialized) {
            binding.webNotice.visibility = View.GONE
            binding.webNotice.alpha = 1f
        }
    }
    private val themeListener = AppSettings.ThemeChangeListener { applyThemeColors() }

    override fun onCreate(savedInstanceState: Bundle?) {
        YoruTheme.prepare(this)
        super.onCreate(savedInstanceState)
        binding = ActivityWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ImmersiveMode.enter(this)

        dataSaverActive = AppSettings.isDataSaverActive(this)
        historyStorage = HistoryStorage(this)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        pageUrl = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        requestHeaders = loadHeaders(intent)
        userAgent = requestHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: HttpClient.DEFAULT_UA

        WebDataSaver.hostKey(Uri.parse(pageUrl).host)?.let { host ->
            pageHost = host
            documentHosts.add(host)
        }

        val mediaUrl = intent.getStringExtra(EXTRA_MEDIA_URL).orEmpty()
        val episodeUrl = intent.getStringExtra(EXTRA_EPISODE_URL).orEmpty()
        if (mediaUrl.isNotBlank() && episodeUrl.isNotBlank()) {
            historyMetadata = HistoryMetadata(
                mediaUrl = mediaUrl,
                mediaTitle = intent.getStringExtra(EXTRA_MEDIA_TITLE).orEmpty(),
                coverUrl = intent.getStringExtra(EXTRA_COVER_URL)?.takeIf { it.isNotBlank() },
                sourceId = intent.getStringExtra(EXTRA_SOURCE_ID).orEmpty(),
                sourceName = intent.getStringExtra(EXTRA_SOURCE_NAME).orEmpty(),
                baseUrl = intent.getStringExtra(EXTRA_BASE_URL).orEmpty(),
                searchPathTemplate = intent.getStringExtra(EXTRA_SEARCH_TEMPLATE).orEmpty(),
                episodeUrl = episodeUrl,
                episodeTitle = intent.getStringExtra(EXTRA_EPISODE_TITLE).orEmpty(),
            )
        }

        val title = intent.getStringExtra(EXTRA_TITLE)?.trim().orEmpty()
        binding.webTitle.text = title.ifBlank { hostOf(pageUrl) ?: getString(R.string.web_player) }
        binding.webNotice.text = getString(
            if (dataSaverActive) R.string.web_notice_quality_saver
            else R.string.web_notice_quality,
        )

        binding.backButton.setOnClickListener {
            if (fullscreenView != null) exitFullscreen() else finish()
        }
        binding.topBar.setOnTouchListener { _, _ ->
            if (topBarVisible) scheduleTopBarHide()
            false
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenView != null -> exitFullscreen()
                    binding.webView.canGoBack() -> {
                        binding.webView.goBack()
                        showTopBar(autoHide = true)
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        applyThemeColors()
        configureWebView()
        configureGestures()

        if (pageUrl.isBlank()) {
            showTopBar(autoHide = false)
            showError()
        } else {
            showTopBar(autoHide = true)
            showNoticeTemporarily()
            loadPage(pageUrl)
        }
    }

    override fun onStart() {
        super.onStart()
        AppSettings.addThemeListener(themeListener)
        applyThemeColors()
        ImmersiveMode.enter(this)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(hideTopBarRunnable)
        handler.removeCallbacks(hideNoticeRunnable)
        if (::binding.isInitialized) binding.webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            binding.webView.onResume()
            if (fullscreenView == null) showTopBar(autoHide = true)
        }
        ImmersiveMode.enter(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ImmersiveMode.enter(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ImmersiveMode.enter(this)
    }

    override fun onStop() {
        AppSettings.removeThemeListener(themeListener)
        // Registro al salir de la WebView efímera, nunca con timers.
        if (!historyRecorded) {
            historyMetadata?.let { metadata ->
                runCatching {
                    historyStorage?.recordWebView(metadata)
                    historyRecorded = true
                }
            }
        }
        ImmersiveMode.exit(this)
        super.onStop()
    }

    override fun onDestroy() {
        ImmersiveMode.exit(this)
        handler.removeCallbacksAndMessages(null)
        runCatching { fullscreenCallback?.onCustomViewHidden() }
        fullscreenCallback = null
        fullscreenView = null
        if (::binding.isInitialized) {
            binding.fullscreenContainer.removeAllViews()
            binding.webView.apply {
                setOnTouchListener(null)
                stopLoading()
                loadUrl("about:blank")
                webChromeClient = null
                webViewClient = WebViewClient()
                settings.javaScriptEnabled = false
                clearHistory()
                clearCache(true)
                removeAllViews()
                (parent as? ViewGroup)?.removeView(this)
                destroy()
            }
        }
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        binding.webView.setBackgroundColor(YoruTheme.palette(this).background)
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
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (isFinishing || isDestroyed || !::binding.isInitialized) return
                binding.webProgress.progress = newProgress
                binding.webProgress.alpha = 1f
                binding.webProgress.visibility = if (newProgress in 1..99) {
                    View.VISIBLE
                } else {
                    View.INVISIBLE
                }
            }

            override fun onShowCustomView(
                view: View?,
                callback: WebChromeClient.CustomViewCallback?,
            ) {
                if (view == null || isFinishing || isDestroyed || !::binding.isInitialized) return
                if (fullscreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                hideTopBar()
                handler.removeCallbacks(hideNoticeRunnable)
                binding.webNotice.visibility = View.GONE
                binding.webNotice.alpha = 1f
                binding.fullscreenContainer.removeAllViews()
                binding.fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                binding.fullscreenContainer.alpha = 1f
                binding.fullscreenContainer.visibility = View.VISIBLE
            }

            override fun onHideCustomView() {
                if (isFinishing || isDestroyed || !::binding.isInitialized) return
                exitFullscreen()
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (isFinishing || isDestroyed || !::binding.isInitialized) return
                WebDataSaver.hostKey(url?.let { Uri.parse(it).host })?.let { host ->
                    pageHost = host
                    documentHosts.add(host)
                }
                binding.webError.visibility = View.GONE
                binding.webProgress.progress = 0
                binding.webProgress.alpha = 1f
                binding.webProgress.visibility = View.VISIBLE
                showTopBar(autoHide = true)
                showNoticeTemporarily()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isFinishing || isDestroyed || !::binding.isInitialized) return
                binding.webProgress.visibility = View.INVISIBLE
                binding.webError.visibility = View.GONE
                showTopBar(autoHide = true)
                showNoticeTemporarily()
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (isFinishing || isDestroyed || !::binding.isInitialized) return
                if (request == null || request.isForMainFrame) {
                    Log.w(
                        TAG,
                        "Error WebView: ${error?.description} " +
                            "url=${ServerResolver.safeUrlForLog(request?.url?.toString().orEmpty())}",
                    )
                    showError()
                    showTopBar(autoHide = false)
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

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val req = request ?: return null
                val uri = req.url ?: return null
                val hostKey = WebDataSaver.hostKey(uri.host)
                val dest = WebDataSaver.headerValue(req, "Sec-Fetch-Dest")
                if (!hostKey.isNullOrBlank() &&
                    (req.isForMainFrame || dest == "document" || dest == "iframe")
                ) {
                    documentHosts.add(hostKey)
                    if (req.isForMainFrame) pageHost = hostKey
                }
                if (WebDataSaver.shouldBlock(req, dataSaverActive, pageHost, documentHosts)) {
                    val count = blockedRequests.incrementAndGet()
                    if (count <= 8 || count % 30 == 0) {
                        Log.d(
                            TAG,
                            "DataSaver bloqueó $count peticiones; última=${uri.host}${uri.path.orEmpty()}",
                        )
                    }
                    return WebDataSaver.emptyResponse()
                }
                return null
            }
        }
    }

    private fun configureGestures() {
        binding.webView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = event.x
                    touchDownY = event.y
                    touchDownTime = SystemClock.uptimeMillis()
                    if (topBarVisible) scheduleTopBarHide()
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - touchDownX
                    val dy = event.y - touchDownY
                    val elapsed = SystemClock.uptimeMillis() - touchDownTime
                    val slop = touchSlop.toFloat()
                    if (elapsed < TAP_TIMEOUT_MS && dx * dx + dy * dy <= slop * slop) {
                        if (fullscreenView == null) toggleTopBar()
                    }
                }
            }
            false
        }
    }

    private fun showTopBar(autoHide: Boolean) {
        if (fullscreenView != null || isFinishing || isDestroyed || !::binding.isInitialized) return
        topBarVisible = true
        binding.topBar.alpha = 1f
        binding.topBar.visibility = View.VISIBLE
        if (autoHide) {
            scheduleTopBarHide()
        } else {
            handler.removeCallbacks(hideTopBarRunnable)
        }
    }

    private fun scheduleTopBarHide() {
        handler.removeCallbacks(hideTopBarRunnable)
        if (fullscreenView == null && topBarVisible) {
            handler.postDelayed(hideTopBarRunnable, AUTO_HIDE_DELAY_MS)
        }
    }

    private fun hideTopBar() {
        handler.removeCallbacks(hideTopBarRunnable)
        if (!topBarVisible || isFinishing || isDestroyed || !::binding.isInitialized) return
        topBarVisible = false
        binding.topBar.visibility = View.INVISIBLE
        binding.topBar.alpha = 1f
    }

    private fun toggleTopBar() {
        if (topBarVisible) hideTopBar() else showTopBar(autoHide = true)
    }

    private fun showNoticeTemporarily() {
        if (fullscreenView != null || isFinishing || isDestroyed || !::binding.isInitialized) return
        handler.removeCallbacks(hideNoticeRunnable)
        binding.webNotice.alpha = 1f
        binding.webNotice.visibility = View.VISIBLE
        handler.postDelayed(hideNoticeRunnable, NOTICE_DURATION_MS)
    }

    private fun exitFullscreen() {
        if (!::binding.isInitialized) return
        val callback = fullscreenCallback
        fullscreenView = null
        fullscreenCallback = null
        binding.fullscreenContainer.removeAllViews()
        binding.fullscreenContainer.visibility = View.GONE
        binding.fullscreenContainer.alpha = 1f
        callback?.onCustomViewHidden()
        showTopBar(autoHide = true)
    }

    private fun applyThemeColors() {
        if (!::binding.isInitialized) return
        val palette = YoruTheme.palette(this)
        if (appliedPaletteId == palette.themeId) return
        appliedPaletteId = palette.themeId
        binding.root.setBackgroundColor(palette.background)
        binding.webView.setBackgroundColor(palette.background)
        binding.topBar.setBackgroundColor(palette.overlay)

        val navTint = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_pressed),
                intArrayOf(),
            ),
            intArrayOf(palette.disabledText, palette.accent, palette.textPrimary),
        )
        val titleText = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(),
            ),
            intArrayOf(palette.disabledText, palette.textPrimary),
        )
        val secondaryText = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(),
            ),
            intArrayOf(palette.disabledText, palette.textSecondary),
        )
        val errorText = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(),
            ),
            intArrayOf(palette.disabledText, palette.error),
        )
        val progressTint = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(),
            ),
            intArrayOf(palette.disabledText, palette.accent),
        )
        binding.webTitle.setTextColor(titleText)
        binding.backButton.imageTintList = navTint
        binding.webProgress.progressTintList = progressTint
        binding.webNotice.setTextColor(secondaryText)
        binding.webError.setTextColor(errorText)
        YoruTheme.applySystemBars(this, palette.background)
    }

    private fun loadPage(url: String) {
        val headers = LinkedHashMap<String, String>(requestHeaders)
        val hasReferer = headers.keys.any { it.equals("Referer", ignoreCase = true) }
        if (!hasReferer) {
            intent.getStringExtra(EXTRA_REFERER)?.takeIf { it.isNotBlank() }
                ?.let { headers["Referer"] = it }
        }
        val hasUserAgent = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
        if (!hasUserAgent) headers["User-Agent"] = userAgent
        binding.webView.loadUrl(url, headers)
    }

    private fun loadHeaders(intent: Intent): Map<String, String> {
        val encoded = ServerResolver.decodeHeaders(
            intent.getStringArrayListExtra(EXTRA_HEADERS),
        )
        if (encoded.isNotEmpty()) return encoded
        val legacy = LinkedHashMap<String, String>()
        intent.getStringExtra(EXTRA_REFERER)?.takeIf { it.isNotBlank() }
            ?.let { legacy["Referer"] = it }
        intent.getStringExtra(EXTRA_USER_AGENT)?.takeIf { it.isNotBlank() }
            ?.let { legacy["User-Agent"] = it }
        return legacy
    }

    private fun showError() {
        if (isFinishing || isDestroyed || !::binding.isInitialized) return
        binding.webProgress.visibility = View.INVISIBLE
        binding.webProgress.alpha = 1f
        binding.webError.text = getString(R.string.web_player_error)
        binding.webError.alpha = 1f
        binding.webError.visibility = View.VISIBLE
    }

    private fun hostOf(url: String): String? = runCatching {
        Uri.parse(url).host?.takeIf { it.isNotBlank() }
    }.getOrNull()

    companion object {
        private const val TAG = "WebViewActivity"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_URL = "url"
        private const val EXTRA_HEADERS = "headers"
        private const val EXTRA_REFERER = "referer"
        private const val EXTRA_USER_AGENT = "userAgent"
        private const val EXTRA_MEDIA_URL = "mediaUrl"
        private const val EXTRA_MEDIA_TITLE = "mediaTitle"
        private const val EXTRA_EPISODE_URL = "episodeUrl"
        private const val EXTRA_EPISODE_TITLE = "episodeTitle"
        private const val EXTRA_COVER_URL = "coverUrl"
        private const val EXTRA_SOURCE_ID = "sourceId"
        private const val EXTRA_SOURCE_NAME = "sourceName"
        private const val EXTRA_BASE_URL = "baseUrl"
        private const val EXTRA_SEARCH_TEMPLATE = "searchPathTemplate"
        private const val AUTO_HIDE_DELAY_MS = 3_500L
        private const val NOTICE_DURATION_MS = 6_500L
        private const val TAP_TIMEOUT_MS = 300L

        fun newIntent(
            context: Context,
            url: String,
            headers: Map<String, String> = emptyMap(),
            title: String? = null,
            mediaUrl: String = "",
            mediaTitle: String = "",
            coverUrl: String? = null,
            episodeUrl: String = "",
            episodeTitle: String = "",
            sourceId: String = "",
            sourceName: String = "",
            baseUrl: String = "",
            searchPathTemplate: String = "",
        ): Intent = Intent(context, WebViewActivity::class.java).apply {
            if (!title.isNullOrBlank()) putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_URL, url)
            putExtra(EXTRA_MEDIA_URL, mediaUrl)
            putExtra(EXTRA_MEDIA_TITLE, mediaTitle)
            putExtra(EXTRA_EPISODE_URL, episodeUrl)
            putExtra(EXTRA_EPISODE_TITLE, episodeTitle)
            if (!coverUrl.isNullOrBlank()) putExtra(EXTRA_COVER_URL, coverUrl)
            putExtra(EXTRA_SOURCE_ID, sourceId)
            putExtra(EXTRA_SOURCE_NAME, sourceName)
            putExtra(EXTRA_BASE_URL, baseUrl)
            putExtra(EXTRA_SEARCH_TEMPLATE, searchPathTemplate)
            putStringArrayListExtra(
                EXTRA_HEADERS,
                ServerResolver.encodeHeaders(headers),
            )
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
