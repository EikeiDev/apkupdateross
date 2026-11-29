package com.apkupdateross.ui.activity

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.apkupdateross.R
import com.apkupdateross.util.FourPdaAuthCoordinator
import com.apkupdateross.util.clearFourPdaAuthCookiesInWebView
import com.apkupdateross.util.extractFourPdaMemberId
import com.apkupdateross.util.hasValidFourPdaSession
import com.apkupdateross.util.isAllowedFourPdaLoginNavigation
import com.apkupdateross.util.isCloudflareChallengePage
import com.apkupdateross.util.mergeCookieHeaders
import com.apkupdateross.util.normalizeFourPdaLink
import org.koin.android.ext.android.inject

class FourPdaLoginActivity : Activity() {
    private val coordinator: FourPdaAuthCoordinator by inject()

    private var browser: WebView? = null
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var linkInput: EditText
    private var requestId: Long = -1L
    private var initialUrl: String = AUTH_URL
    private var sessionExpired: Boolean = false
    private var completed: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId = intent.getLongExtra(EXTRA_REQUEST_ID, -1L)
        initialUrl = normalizeFourPdaLink(intent.getStringExtra(EXTRA_INITIAL_URL)) ?: AUTH_URL
        sessionExpired = intent.getBooleanExtra(EXTRA_SESSION_EXPIRED, false)

        configureWindow()
        val webView = try {
            createContent()
        } catch (error: Throwable) {
            Toast.makeText(
                this,
                getString(R.string.fourpda_webview_unavailable, error.message ?: error.javaClass.simpleName),
                Toast.LENGTH_LONG
            ).show()
            if (requestId >= 0L) coordinator.cancel(requestId)
            finish()
            return
        }
        browser = webView
        configureBrowser(webView)
        clearFourPdaAuthCookiesInWebView {
            if (!isFinishing && !isDestroyed) {
                webView.loadUrl(initialUrl)
                webView.requestFocus()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val metrics = resources.displayMetrics
        val isTv = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
            Configuration.UI_MODE_TYPE_TELEVISION
        val widthFraction = if (isTv) 0.88f else 0.96f
        val heightFraction = if (isTv) 0.88f else 0.92f
        window.setLayout(
            (metrics.widthPixels * widthFraction).toInt(),
            (metrics.heightPixels * heightFraction).toInt()
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val wv = browser
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        browser?.let { wv ->
            wv.stopLoading()
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.removeAllViews()
            wv.destroy()
        }
        browser = null
        if (isFinishing && !completed && requestId >= 0L) {
            coordinator.cancel(requestId)
        }
        super.onDestroy()
    }

    private fun configureWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.attributes = window.attributes.apply { dimAmount = 0.68f }
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun createContent(): WebView {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val containerColor = if (night) Color.rgb(16, 21, 18) else Color.rgb(247, 250, 246)
        val inputBgColor = if (night) Color.rgb(27, 35, 31) else Color.rgb(233, 240, 236)
        val accentColor = if (night) Color.rgb(116, 215, 178) else Color.rgb(22, 128, 92)
        val foreground = if (night) Color.rgb(235, 241, 237) else Color.rgb(28, 34, 31)
        val secondary = if (night) Color.rgb(176, 188, 181) else Color.rgb(78, 88, 82)
        val borderColor = if (night) Color.rgb(44, 57, 51) else Color.rgb(200, 212, 206)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(containerColor)
                cornerRadius = dp(18).toFloat()
            }
            clipToOutline = true
        }

        // Top header bar
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(8), dp(8))
        }
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val title = TextView(this).apply {
            text = getString(R.string.fourpda_login_title)
            setTextColor(foreground)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }
        status = TextView(this).apply {
            text = getString(
                if (sessionExpired) R.string.fourpda_session_expired_hint
                else R.string.fourpda_webview_login_hint
            )
            setTextColor(secondary)
            textSize = 13f
            setPadding(0, dp(2), 0, 0)
        }
        labels.addView(title)
        labels.addView(status)
        header.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_refresh)
            setColorFilter(accentColor)
            setBackgroundResource(R.drawable.tv_view_button_background)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = getString(R.string.fourpda_webview_reload)
            isFocusable = true
            setOnClickListener {
                status.text = getString(R.string.fourpda_webview_login_hint)
                browser?.loadUrl(AUTH_URL)
            }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))

        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(foreground)
            setBackgroundResource(R.drawable.tv_view_button_background)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = getString(R.string.apkmirror_verification_close)
            isFocusable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))

        // Email magic-link bar (lets users who use "I can't enter the answer" paste the emailed 4PDA login link)
        val linkRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(2), dp(14), dp(10))
        }
        linkInput = EditText(this).apply {
            hint = getString(R.string.fourpda_email_link_hint)
            setTextColor(foreground)
            setHintTextColor(secondary)
            textSize = 13f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(inputBgColor)
                setStroke(dp(1), borderColor)
                cornerRadius = dp(10).toFloat()
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    openPastedLink(text?.toString())
                    true
                } else {
                    false
                }
            }
        }
        val pasteButton = Button(this).apply {
            text = getString(R.string.fourpda_paste_link_action)
            isAllCaps = false
            setTextColor(accentColor)
            textSize = 13f
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(inputBgColor)
                setStroke(dp(1), borderColor)
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener {
                val typed = linkInput.text?.toString()?.trim().orEmpty()
                if (typed.isNotEmpty()) {
                    openPastedLink(typed)
                } else {
                    val clip = getSystemService(ClipboardManager::class.java)
                        ?.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.coerceToText(this@FourPdaLoginActivity)
                        ?.toString()
                        .orEmpty()
                    if (clip.isBlank()) {
                        status.text = getString(R.string.fourpda_email_link_empty_clipboard)
                    } else {
                        linkInput.setText(clip)
                        openPastedLink(clip)
                    }
                }
            }
        }
        linkRow.addView(linkInput, LinearLayout.LayoutParams(0, dp(38), 1f))
        linkRow.addView(pasteButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
            marginStart = dp(8)
        })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        val webView = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
        }

        root.addView(header)
        root.addView(linkRow)
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(FrameLayout(this).apply { addView(root) })
        return webView
    }

    private fun openPastedLink(raw: String?) {
        val normalized = normalizeFourPdaLink(raw)
        if (normalized == null) {
            status.text = getString(R.string.fourpda_email_link_invalid)
            return
        }
        status.text = getString(R.string.fourpda_webview_opening_link)
        linkInput.setText("")
        browser?.loadUrl(normalized)
        browser?.requestFocus()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureBrowser(webView: WebView) {
        val defaultUserAgent = WebSettings.getDefaultUserAgent(this)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setAcceptThirdPartyCookies(webView, true)
            }
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = defaultUserAgent
            loadsImagesAutomatically = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.settings.safeBrowsingEnabled = true
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress >= 100) View.INVISIBLE else View.VISIBLE
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString().orEmpty()
                if (target.isEmpty()) return true
                // Upgrade cleartext 4PDA links to HTTPS automatically (manifest disables cleartext traffic)
                if (target.startsWith("http://", ignoreCase = true)) {
                    val upgraded = normalizeFourPdaLink(target)
                    if (upgraded != null) {
                        view?.loadUrl(upgraded)
                        return true
                    }
                }
                return !isAllowedFourPdaLoginNavigation(target)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                checkLoginCompleted(url)
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                if (!completed) {
                    completed = true
                    if (requestId >= 0L) coordinator.cancel(requestId)
                    finish()
                }
                return true
            }
        }
    }

    private fun checkLoginCompleted(url: String?) {
        if (completed || isFinishing || isDestroyed) return
        val wv = browser ?: return
        if (isCloudflareChallengePage(url, wv.title)) return

        val cookies = collectCookies(url)
        if (!hasValidFourPdaSession(cookies)) return

        val memberId = extractFourPdaMemberId(cookies).orEmpty()
        if (memberId.isEmpty()) return

        completed = true
        CookieManager.getInstance().flush()
        status.text = getString(R.string.fourpda_login_success)
        coordinator.complete(
            requestId = requestId,
            cookies = cookies,
            memberId = memberId,
            userAgent = wv.settings.userAgentString
        )
        wv.postDelayed({ finish() }, 250)
    }

    private fun collectCookies(url: String?): String {
        val cm = CookieManager.getInstance()
        return mergeCookieHeaders(
            cm.getCookie("https://4pda.to"),
            cm.getCookie("https://4pda.to/forum/"),
            cm.getCookie("https://4pda.ru"),
            url?.let { cm.getCookie(it) },
            browser?.url?.let { cm.getCookie(it) }
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val AUTH_URL = "https://4pda.to/forum/index.php?act=auth"
        private const val EXTRA_REQUEST_ID = "request_id"
        private const val EXTRA_INITIAL_URL = "initial_url"
        private const val EXTRA_SESSION_EXPIRED = "session_expired"

        fun intent(
            context: Context,
            requestId: Long = -1L,
            initialUrl: String = AUTH_URL,
            sessionExpired: Boolean = false
        ): Intent = Intent(context, FourPdaLoginActivity::class.java).apply {
            putExtra(EXTRA_REQUEST_ID, requestId)
            putExtra(EXTRA_INITIAL_URL, initialUrl)
            putExtra(EXTRA_SESSION_EXPIRED, sessionExpired)
        }
    }
}
