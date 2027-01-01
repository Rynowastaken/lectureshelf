package com.ryno.classrecorder

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.ryno.classrecorder.core.PortalBrowserOAuth
import com.ryno.classrecorder.core.PortalDashboardProbe
import com.ryno.classrecorder.core.PortalDashboardScript
import com.ryno.classrecorder.core.PortalPeriodShape
import com.ryno.classrecorder.core.PortalScheduleEndpoint
import com.ryno.classrecorder.core.PortalTimetableIssue
import com.ryno.classrecorder.core.PortalTimetableValidation
import com.ryno.classrecorder.ui.AppearancePreferences
import com.ryno.classrecorder.ui.DshThemeMode
import com.ryno.classrecorder.ui.components.DshBackdrop
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshPrimaryButton
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.GlassIconButton
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.components.StatusDot
import com.ryno.classrecorder.ui.components.rememberSafeSideInsets
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.StatusTone
import com.ryno.classrecorder.ui.theme.tabular
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import java.util.UUID

private enum class DashboardImportStatus { Waiting, Checking, Exhausted }

class PortalScheduleSyncActivity : ComponentActivity() {
    private lateinit var endpoint: PortalScheduleEndpoint
    private var webView: WebView? = null
    private var accessHost: String? = null
    private var visibleHost by mutableStateOf("")
    private var message by mutableStateOf<String?>(null)
    private var loadProgress by mutableIntStateOf(0)
    private var isLoading by mutableStateOf(true)
    private var isReadingTimetable by mutableStateOf(false)
    private var timetableIssue by mutableStateOf<PortalTimetableIssue?>(null)
    private var dashboardMode by mutableStateOf(false)
    private var navigationGeneration = 0L
    private var foreground = false
    private var committedPage: String? = null
    private var pageFailed = false
    private var browserBusy by mutableStateOf(false)
    private var browserSession: PortalBrowserOAuth.Session? = null
    private var browserJob: Job? = null
    private var browserResult: String? = null
    private val browserOAuthAvailable: Boolean
        get() = packageName == "com.ryno.classrecorder" && PortalBrowserOAuth.supports(endpoint)
    private var delivered = false
    private var onApiPage by mutableStateOf(true)
    private var dashboardStatus by mutableStateOf(DashboardImportStatus.Waiting)
    private val probe = PortalDashboardProbe()
    private val probeHandler = Handler(Looper.getMainLooper())

    private data class ProbeRun(
        val view: WebView,
        val url: String,
        val generation: Long,
        val ticket: PortalDashboardProbe.Ticket,
        val key: String
    )
    private var running: ProbeRun? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = PortalScheduleEndpoint.parse(intent.getStringExtra(SOURCE_URL).orEmpty())
        if (source == null) {
            finish()
            return
        }
        endpoint = source
        accessHost = savedInstanceState?.getString(ACCESS_HOST)
        dashboardMode = savedInstanceState?.getBoolean(DASHBOARD_MODE) ?: false
        onApiPage = savedInstanceState?.getBoolean(API_PAGE, !dashboardMode) ?: !dashboardMode
        if (dashboardMode) {
            probe.open(savedInstanceState?.let {
                PortalDashboardProbe.Budget(it.getInt(PROBE_ATTEMPTS), it.getLong(PROBE_DEADLINE), it.getLong(PROBE_NEXT_AT))
            })
        }
        timetableIssue = savedInstanceState?.getString(TIMETABLE_ISSUE)?.let { name ->
            PortalTimetableIssue.entries.firstOrNull { it.name == name }
        }
        visibleHost = savedInstanceState?.getString(VISIBLE_HOST)?.takeIf { it.isNotBlank() } ?: source.host
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        WebView.setWebContentsDebuggingEnabled(false)

        setContent {
            val (themeMode, accentId) = remember { AppearancePreferences.load(this) }
            val systemDark = isSystemInDarkTheme()
            val isDark = when (themeMode) {
                DshThemeMode.LIGHT -> false
                DshThemeMode.DARK -> true
                DshThemeMode.SYSTEM -> systemDark
            }
            val showingIdentityProvider = visibleHost != endpoint.host && visibleHost != accessHost

            BackHandler(enabled = showingIdentityProvider) { backToSignIn() }

            ClassRecorderTheme(themeMode = themeMode, accentId = accentId) {
                PortalSyncScreen(
                    endpoint = endpoint,
                    visibleHost = visibleHost,
                    showingIdentityProvider = showingIdentityProvider,
                    isLoading = isLoading,
                    loadProgress = loadProgress,
                    isReadingTimetable = isReadingTimetable,
                    isDark = isDark,
                    message = message,
                    timetableIssue = timetableIssue,
                    dashboardMode = dashboardMode,
                    dashboardStatus = dashboardStatus,
                    onApiPage = onApiPage,
                    onBackToAccess = ::backToSignIn,
                    onOpenDashboard = ::openDashboard,
                    onReload = ::reloadPortal,
                    onClearSession = ::clearSessionAndReload,
                    onClose = ::finish,
                    browserAvailable = browserOAuthAvailable,
                    browserBusy = browserBusy,
                    onBrowserSignIn = ::startBrowserSignIn,
                    onCancelBrowser = ::cancelBrowserSignIn,
                    webViewFactory = { createWebView(savedInstanceState?.getBundle(WEB_STATE), isDark) }
                )
            }
        }
    }

    private fun reloadPortal() = loadPortal(dashboard = false)

    private fun openDashboard() = loadPortal(dashboard = true)

    private fun backToSignIn() = loadPortal(dashboardMode)

    private fun loadPortal(dashboard: Boolean) {
        cancelBrowserSignIn()
        invalidateNavigation()
        if (dashboard) probe.open() else probe.close()
        accessHost = null
        message = null
        timetableIssue = null
        dashboardMode = dashboard
        dashboardStatus = DashboardImportStatus.Waiting
        onApiPage = !dashboard
        pageFailed = false
        isReadingTimetable = !dashboard
        isLoading = true
        loadProgress = 12
        webView?.loadUrl(if (dashboard) endpoint.dashboardUrl else endpoint.url)
    }

    private fun cancelBrowserSignIn() {
        browserJob?.cancel()
        browserJob = null
        browserSession?.let(PortalBrowserOAuth::clear)
        browserSession = null
        browserResult = null
        if (browserBusy) message = null
        browserBusy = false
    }

    private fun startBrowserSignIn() {
        if (browserBusy || !browserOAuthAvailable) return
        invalidateNavigation()
        browserBusy = true
        webView?.stopLoading()
        isLoading = false
        isReadingTimetable = false
        timetableIssue = null
        message = "Opening secure browser sign-in…"
        browserJob = lifecycleScope.launch {
            try {
                val session = withContext(Dispatchers.IO) {
                    PortalBrowserOAuth.prepare(endpoint, SystemClock.elapsedRealtime())
                }
                browserSession = session
                PortalBrowserOAuth.activate(session)
                message = "Sign in with your browser, then return here."
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(session.authorizationUrl)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                cancelBrowserSignIn()
                message = "Browser sign-in is unavailable. Sign in here or try again."
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action != BROWSER_CALLBACK) return
        val active = browserSession ?: return
        val uri = intent.dataString ?: return
        val result = PortalBrowserOAuth.claimCallback(uri, active, SystemClock.elapsedRealtime()) ?: return
        browserSession = null
        if (result.denied || result.code == null) {
            cancelBrowserSignIn()
            message = "Browser sign-in cancelled. Your timetable is unchanged."
            return
        }
        message = "Completing browser sign-in…"
        browserJob = lifecycleScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    PortalBrowserOAuth.fetchTimetable(endpoint, active, result.code)
                }
                browserBusy = false
                val issue = classifyTimetable(raw)
                if (issue != null) {
                    timetableIssue = issue
                    message = null
                } else if (foreground) {
                    deliver(raw)
                } else {
                    browserResult = raw
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavailable: PortalBrowserOAuth.PortalUnavailable) {
                cancelBrowserSignIn()
                message = if (unavailable.status == 429)
                    "Signed in, but NUTC ePortal is busy. Try again shortly. Your timetable is unchanged."
                else "Signed in, but NUTC ePortal is unavailable. Your timetable is unchanged."
            } catch (_: Exception) {
                cancelBrowserSignIn()
                message = "Couldn't finish browser sign-in. Your timetable is unchanged."
            }
        }
    }

    private fun clearSessionAndReload() {
        invalidateNavigation()
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            flush()
        }
        WebStorage.getInstance().deleteAllData()
        webView?.clearCache(true)
        reloadPortal()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(state: Bundle?, isDark: Boolean) = WebView(this).apply {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            settings.isAlgorithmicDarkeningAllowed = isDark
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                loadProgress = newProgress
                if (newProgress >= 100) isLoading = false
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) {
                    val scheme = request.url.scheme?.lowercase(Locale.ROOT)
                    return scheme != "https" && scheme != "about"
                }
                // Google forbids embedded sign-in. A user-selected Google link
                // starts a new standard browser OAuth flow, never forwards a WebView state.
                if (accessHost != null && browserOAuthAvailable &&
                    PortalBrowserOAuth.googleAuthorization(request.url.toString())) {
                    startBrowserSignIn()
                    return true
                }
                // Invalidate before any redirect can race an asynchronous API result.
                invalidateNavigation()
                if (allowedHost(request.url.toString()) != null) {
                    isLoading = true
                    pageFailed = false
                    return false
                }
                pageFailed = true
                isLoading = false
                isReadingTimetable = false
                message = endpoint.signInMethods
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                invalidateNavigation()
                pageFailed = false
                onApiPage = endpoint.isTimetablePage(url)
                val host = allowedHost(url)
                if (host == null) {
                    pageFailed = true
                    view.stopLoading()
                    isLoading = false
                    isReadingTimetable = false
                    message = "NUTC ePortal opened an unexpected address. Try signing in again."
                    return
                }
                visibleHost = host
                message = null
                timetableIssue = null
                isLoading = true
                isReadingTimetable = endpoint.isTimetablePage(url)
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                handler.cancel()
                invalidateNavigation()
                pageFailed = true
                isLoading = false
                isReadingTimetable = false
                message = "Couldn't verify a secure connection to $visibleHost. Sign-in was blocked for your safety."
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                if (request.isForMainFrame && errorResponse.statusCode >= 500) {
                    invalidateNavigation()
                    pageFailed = true
                    isLoading = false
                    isReadingTimetable = false
                    message = if (errorResponse.statusCode == 530)
                        "Couldn't reach NUTC ePortal. Your timetable is unchanged."
                    else "NUTC ePortal returned error ${errorResponse.statusCode}. Try again."
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    invalidateNavigation()
                    pageFailed = true
                    isLoading = false
                    isReadingTimetable = false
                    message = "Couldn't load $visibleHost. Check your connection and try again."
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view !== webView || view.url != url || pageFailed || allowedHost(url) == null) return
                isLoading = false
                loadProgress = 100
                if (committedPage != url) invalidateNavigation()
                committedPage = url
                visibleHost = allowedHost(url) ?: return
                onApiPage = endpoint.isTimetablePage(url)
                activateCommittedPage()
            }

            // Single-page portal routes can change without onPageStarted. Cancel
            // the old page's probe and re-arm only for the newly validated page.
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (view !== webView || url != view.url || committedPage == null || committedPage == url) return
                val wasReady = !isLoading && !pageFailed
                invalidateNavigation()
                val host = allowedHost(url) ?: return
                visibleHost = host
                onApiPage = endpoint.isTimetablePage(url)
                if (wasReady) {
                    committedPage = url
                    activateCommittedPage()
                }
            }
        }
        webView = this
        if (state == null || restoreState(state) == null) loadUrl(if (dashboardMode) endpoint.dashboardUrl else endpoint.url)
    }

    private fun allowedHost(url: String): String? {
        if (endpoint.isPortalPage(url)) return endpoint.host
        if (accessHost != null) endpoint.identityHost(url)?.let { return it }
        val host = PortalScheduleEndpoint.accessHost(url) ?: return null
        if (accessHost == null) accessHost = host
        return host.takeIf { it == accessHost }
    }

    private fun isCurrentPage(view: WebView, url: String, generation: Long): Boolean =
        foreground && !browserBusy && !isFinishing && !isDestroyed && !delivered && !pageFailed &&
            webView === view && committedPage == url && view.url == url &&
            navigationGeneration == generation && endpoint.isPortalPage(url)

    private fun invalidateNavigation() {
        navigationGeneration++
        committedPage = null
        probe.updatePageReady(false)
        cancelProbe()
    }

    /** Cancellation never launches another navigation or transfers session state. */
    private fun cancelProbe() {
        probeHandler.removeCallbacksAndMessages(null)
        running?.let(::abortScript)
        running = null
        if (dashboardStatus == DashboardImportStatus.Checking) dashboardStatus = DashboardImportStatus.Waiting
    }

    private fun abortScript(run: ProbeRun) {
        if (!isDestroyed && webView === run.view && endpoint.isPortalPage(run.view.url.orEmpty())) {
            run.view.evaluateJavascript(PortalDashboardScript.abort(endpoint, run.key), null)
        }
    }

    private fun activateCommittedPage() {
        val view = webView ?: return
        val url = committedPage ?: return
        if (!isCurrentPage(view, url, navigationGeneration)) return
        if (endpoint.isTimetablePage(url)) {
            probe.updatePageReady(false)
            if (timetableIssue == null) {
                isReadingTimetable = true
                readTimetable(view, url)
            }
        } else {
            isReadingTimetable = false
            probe.updatePageReady(dashboardMode)
            scheduleDashboardProbe()
        }
    }

    private fun scheduleDashboardProbe() {
        if (running != null) return
        val view = webView ?: return
        val url = committedPage ?: return
        val generation = navigationGeneration
        if (!dashboardMode || !isCurrentPage(view, url, generation) || endpoint.isTimetablePage(url)) return
        val now = SystemClock.elapsedRealtime()
        dashboardStatus = if (probe.exhausted(now)) DashboardImportStatus.Exhausted else DashboardImportStatus.Waiting
        val delay = probe.nextDelay(now) ?: return
        probeHandler.removeCallbacksAndMessages(null)
        probeHandler.postDelayed({
            if (!isCurrentPage(view, url, generation)) return@postDelayed
            val ticket = probe.begin(SystemClock.elapsedRealtime())
            if (ticket == null) {
                scheduleDashboardProbe()
                return@postDelayed
            }
            val run = ProbeRun(view, url, generation, ticket, "__lecture_" + UUID.randomUUID().toString())
            running = run
            dashboardStatus = DashboardImportStatus.Checking
            val timeout = (ticket.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
            // Native watchdog is independent of JavaScript timers or callbacks.
            probeHandler.postDelayed({ completeProbe(run, null) }, timeout)
            view.evaluateJavascript(PortalDashboardScript.start(endpoint, run.key, timeout)) { launched ->
                if (!owns(run)) return@evaluateJavascript
                if (launched == "true") pollProbe(run)
                else completeProbe(run, null)
            }
        }, delay)
    }

    private fun owns(run: ProbeRun): Boolean =
        running === run && probe.owns(run.ticket) && isCurrentPage(run.view, run.url, run.generation)

    private fun pollProbe(run: ProbeRun) {
        if (!owns(run)) return
        if (SystemClock.elapsedRealtime() >= run.ticket.expiresAt) {
            completeProbe(run, null)
            return
        }
        run.view.evaluateJavascript(PortalDashboardScript.read(endpoint, run.key)) { value ->
            if (!owns(run)) return@evaluateJavascript
            if (value == null || value == "null") {
                probeHandler.postDelayed({ pollProbe(run) }, 400)
            } else {
                completeProbe(run, decodedText(value))
            }
        }
    }

    private fun completeProbe(run: ProbeRun, raw: String?) {
        if (!owns(run)) return
        val valid = raw != null && classifyTimetable(raw) == null
        val outcome = probe.complete(run.ticket, valid, SystemClock.elapsedRealtime())
        cancelProbe()
        when (outcome) {
            PortalDashboardProbe.Completion.Import -> {
                if (raw != null) deliver(raw)
            }
            PortalDashboardProbe.Completion.Retry -> scheduleDashboardProbe()
            PortalDashboardProbe.Completion.Ignored -> Unit
        }
    }

    private fun decodedText(value: String?): String? =
        value?.let { runCatching { JSONTokener(it).nextValue() as? String }.getOrNull() }

    private fun classifyTimetable(raw: String?): PortalTimetableIssue? {
        val json = raw?.takeIf { it.length <= PortalDashboardScript.MAX_BODY_BYTES }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val code = json?.optString("code")
        val periods = json?.optJSONArray("periods")
        val fresh = json != null && (!json.has("stale") || json.opt("stale") == false)
        val shaped = if (fresh && periods != null && periods.length() in 1..512) {
            (0 until periods.length()).mapNotNull { i ->
                periods.optJSONObject(i)?.let { row ->
                    PortalPeriodShape(
                        row.opt("slot"), row.opt("time"), row.optJSONArray("days")?.let { days ->
                            (0 until days.length().coerceAtMost(8)).map { day ->
                                when (val cell = days.opt(day)) {
                                    JSONObject.NULL -> null
                                    is JSONObject -> cell.keys().asSequence().associateWith { key ->
                                        cell.opt(key).takeUnless { it == JSONObject.NULL }
                                    }
                                    else -> cell
                                }
                            }
                        }
                    )
                }
            }.takeIf { it.size == periods.length() }
        } else null
        return PortalTimetableIssue.fromResponse(code, PortalTimetableValidation.validPeriods(shaped))
    }

    private fun readTimetable(view: WebView, url: String) {
        val origin = JSONObject.quote(endpoint.origin)
        val path = JSONObject.quote(PortalScheduleEndpoint.TIMETABLE_PATH)
        val generation = navigationGeneration
        view.evaluateJavascript("""
            (() => {
                if (location.origin !== $origin || location.pathname !== $path) return null;
                const text = document.body?.innerText;
                return typeof text === 'string' && text.length <= 131072 ? text : null;
            })()
        """.trimIndent()) { value ->
            if (!isCurrentPage(view, url, generation) || !endpoint.isTimetablePage(url)) return@evaluateJavascript
            val result = decodedText(value)
            val issue = classifyTimetable(result)
            if (issue != null || result == null) {
                isReadingTimetable = false
                timetableIssue = issue ?: PortalTimetableIssue.INVALID_RESPONSE
                message = null
                return@evaluateJavascript
            }
            deliver(result)
        }
    }

    private fun deliver(raw: String) {
        if (!foreground || delivered || isFinishing || isDestroyed) return
        delivered = true
        probe.close()
        cancelProbe()
        CookieManager.getInstance().flush()
        setResult(RESULT_OK, Intent().putExtra(SOURCE_URL, endpoint.url).putExtra(SCHEDULE_JSON, raw))
        finish()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        probe.updateForeground(true)
        browserResult?.let { raw -> browserResult = null; deliver(raw); return }
        if (browserSession?.let { SystemClock.elapsedRealtime() >= it.expiresAt } == true) {
            cancelBrowserSignIn()
            message = "Browser sign-in expired. Try again."
        }
        activateCommittedPage()
    }

    override fun onPause() {
        foreground = false
        navigationGeneration++
        probe.updateForeground(false)
        cancelProbe()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ACCESS_HOST, accessHost)
        outState.putString(VISIBLE_HOST, visibleHost)
        outState.putBoolean(DASHBOARD_MODE, dashboardMode)
        outState.putBoolean(API_PAGE, onApiPage)
        val budget = probe.budget()
        outState.putInt(PROBE_ATTEMPTS, budget.attempts)
        outState.putLong(PROBE_DEADLINE, budget.deadline)
        outState.putLong(PROBE_NEXT_AT, budget.nextAt)
        outState.putString(TIMETABLE_ISSUE, timetableIssue?.name)
        webView?.let { view -> outState.putBundle(WEB_STATE, Bundle().also { view.saveState(it) }) }
    }

    override fun onDestroy() {
        foreground = false
        cancelBrowserSignIn()
        probe.close()
        invalidateNavigation()
        webView?.let { view ->
            view.stopLoading()
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        internal const val BROWSER_CALLBACK = "com.ryno.classrecorder.BROWSER_CALLBACK"
        internal const val SOURCE_URL = "source_url"
        internal const val SCHEDULE_JSON = "schedule_json"
        private const val WEB_STATE = "web_state"
        private const val ACCESS_HOST = "access_host"
        private const val VISIBLE_HOST = "visible_host"
        private const val DASHBOARD_MODE = "dashboard_mode"
        private const val TIMETABLE_ISSUE = "timetable_issue"
        private const val API_PAGE = "api_page"
        private const val PROBE_ATTEMPTS = "probe_attempts"
        private const val PROBE_DEADLINE = "probe_deadline"
        private const val PROBE_NEXT_AT = "probe_next_at"
    }
}

@Composable
private fun PortalSyncScreen(
    endpoint: PortalScheduleEndpoint,
    visibleHost: String,
    showingIdentityProvider: Boolean,
    isLoading: Boolean,
    loadProgress: Int,
    isReadingTimetable: Boolean,
    isDark: Boolean,
    message: String?,
    timetableIssue: PortalTimetableIssue?,
    dashboardMode: Boolean,
    dashboardStatus: DashboardImportStatus,
    onApiPage: Boolean,
    onBackToAccess: () -> Unit,
    onOpenDashboard: () -> Unit,
    onReload: () -> Unit,
    onClearSession: () -> Unit,
    onClose: () -> Unit,
    browserAvailable: Boolean,
    browserBusy: Boolean,
    onBrowserSignIn: () -> Unit,
    onCancelBrowser: () -> Unit,
    webViewFactory: () -> WebView
) {
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val reduced = ClassRecorderTheme.reducedMotion

    val dashboardNotice = if (dashboardMode && visibleHost == endpoint.host && timetableIssue == null && !onApiPage) {
        when (dashboardStatus) {
            DashboardImportStatus.Waiting -> "Sign in to NUTC ePortal. Your timetable will import automatically when ready."
            DashboardImportStatus.Checking -> "Checking for your timetable…"
            DashboardImportStatus.Exhausted -> "After signing in, tap Retry import to load your timetable."
        }
    } else null
    val noticeText = message ?: dashboardNotice
    val statusTone = when {
        message != null || timetableIssue != null || dashboardMode && dashboardStatus == DashboardImportStatus.Exhausted -> StatusTone.Warn
        isReadingTimetable || isLoading || dashboardMode && dashboardStatus == DashboardImportStatus.Checking -> StatusTone.Busy
        else -> StatusTone.Ok
    }

    val headerTitle = when {
        isReadingTimetable -> "Importing timetable…"
        showingIdentityProvider -> visibleHost
        else -> "NUTC ePortal"
    }

    val headerSubtitle = when {
        isReadingTimetable -> endpoint.host
        showingIdentityProvider -> "Back to sign-in options"
        else -> visibleHost
    }

    val progressAlpha by animateFloatAsState(
        targetValue = if (isLoading && loadProgress in 1..99) 1f else 0f,
        animationSpec = DshMotion.quickTween(reduced),
        label = "webProgressAlpha"
    )

    DshBackdrop(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val (startInset, endInset) = rememberSafeSideInsets(maxWidth)
            val horizontalStart = AppSpace.floatInset + startInset
            val horizontalEnd = AppSpace.floatInset + endInset

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                // Floating Mist Glass Chrome header matching MainActivity / AppPage
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = horizontalStart,
                            end = horizontalEnd,
                            top = 6.dp,
                            bottom = 6.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (showingIdentityProvider) {
                        GlassIconButton(
                            icon = DshIcons.ArrowBack,
                            contentDescription = "Back to sign-in options",
                            onClick = onBackToAccess,
                            tier = GlassTier.Chrome
                        )
                    } else {
                        GlassIconButton(
                            icon = DshIcons.Close,
                            contentDescription = "Close NUTC ePortal sign-in",
                            onClick = onClose,
                            tier = GlassTier.Chrome
                        )
                    }

                    GlassSurface(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 46.dp),
                        tier = GlassTier.Chrome,
                        stadium = true,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            StatusDot(tone = statusTone, size = 8.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = headerTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = headerSubtitle,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = dsh.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    GlassIconButton(
                        icon = DshIcons.DeleteOutline,
                        contentDescription = "Clear sign-in session",
                        onClick = onClearSession,
                        tier = GlassTier.Chrome
                    )

                    if (showingIdentityProvider) {
                        GlassIconButton(
                            icon = DshIcons.Close,
                            contentDescription = "Close NUTC ePortal sign-in",
                            onClick = onClose,
                            tier = GlassTier.Chrome
                        )
                    } else {
                        GlassIconButton(
                            icon = DshIcons.Refresh,
                            contentDescription = "Reload NUTC ePortal",
                            onClick = onReload,
                            tier = GlassTier.Chrome
                        )
                    }
                }

                // Contextual error / guidance banner
                AnimatedVisibility(
                    visible = noticeText != null && timetableIssue == null,
                    enter = expandVertically(DshMotion.collapseTween(reduced)) + fadeIn(DshMotion.quickTween(reduced)),
                    exit = shrinkVertically(DshMotion.collapseTween(reduced)) + fadeOut(DshMotion.quickTween(reduced))
                ) {
                    noticeText?.let { notice ->
                        GlassSurface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = horizontalStart,
                                    end = horizontalEnd,
                                    top = 4.dp,
                                    bottom = 4.dp
                                )
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            tier = GlassTier.Card,
                            shape = AppShape.radiusLg,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                StatusDot(tone = StatusTone.Warn, size = 8.dp)
                                Text(
                                    text = notice,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!browserBusy) DshSecondaryButton(
                                    label = if (dashboardMode && message == null) "Retry import" else "Retry",
                                    onClick = onReload,
                                    minHeight = 48.dp
                                )
                            }
                        }
                    }
                }

                if (browserAvailable && !isReadingTimetable) {
                    DshSecondaryButton(
                        label = if (browserBusy) "Cancel browser sign-in" else "Sign in with browser",
                        icon = if (browserBusy) DshIcons.Close else DshIcons.Link,
                        onClick = if (browserBusy) onCancelBrowser else onBrowserSignIn,
                        modifier = Modifier.fillMaxWidth().padding(
                            start = horizontalStart, end = horizontalEnd, top = 4.dp, bottom = 4.dp
                        )
                    )
                }

                // Rounded, hairline-framed WebView container
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(
                            start = horizontalStart,
                            end = horizontalEnd,
                            top = 4.dp,
                            bottom = 8.dp
                        )
                        .clip(AppShape.radiusXl)
                        .border(
                            width = 0.5.dp,
                            color = scheme.outlineVariant.copy(alpha = 0.5f),
                            shape = AppShape.radiusXl
                        )
                ) {
                    AndroidView(
                        factory = { webViewFactory() },
                        update = { view ->
                            // Timetable JSON is an API response, never UI. Keep the WebView
                            // mounted (cookies/history survive) but hide it in the recovery state.
                            view.visibility = if (browserBusy || onApiPage || timetableIssue != null || isReadingTimetable) View.INVISIBLE else View.VISIBLE
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                view.settings.isAlgorithmicDarkeningAllowed = isDark
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Real-time WebView progress bar along top edge of frame
                    if (progressAlpha > 0.01f) {
                        LinearProgressIndicator(
                            progress = { (loadProgress.coerceIn(0, 100)) / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .align(Alignment.TopCenter)
                                .alpha(progressAlpha),
                            color = scheme.primary,
                            trackColor = Color.Transparent
                        )
                    }

                    // Native recovery instead of exposing raw API JSON. Opening the
                    // dashboard uses the same validated origin and WebView session.
                    timetableIssue?.let { issue ->
                        GlassSurface(
                            modifier = Modifier.fillMaxSize(),
                            tier = GlassTier.Sheet,
                            shape = AppShape.radiusXl
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                StatusDot(tone = StatusTone.Warn, size = 12.dp)
                                Spacer(Modifier.height(14.dp))
                                Text(if (issue == PortalTimetableIssue.LOGIN_REQUIRED) "Portal sign-in expired" else "Timetable unavailable",
                                    style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
                                Spacer(Modifier.height(8.dp))
                                Text(if (issue == PortalTimetableIssue.LOGIN_REQUIRED)
                                    "Sign in again to import your timetable. Your current timetable is unchanged."
                                    else "Couldn't read the portal timetable. Check that you're signed in and try again. Your current timetable is unchanged.",
                                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                                Spacer(Modifier.height(20.dp))
                                DshPrimaryButton(label = "Open portal dashboard", onClick = onOpenDashboard, modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(8.dp))
                                DshSecondaryButton(label = "Retry import", onClick = onReload, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }

                    // Calm Mist Glass handoff overlay while extracting timetable JSON
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isReadingTimetable,
                        enter = fadeIn(DshMotion.quickTween(reduced)),
                        exit = fadeOut(DshMotion.quickTween(reduced)),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        GlassSurface(
                            modifier = Modifier.fillMaxSize(),
                            tier = GlassTier.Sheet,
                            shape = AppShape.radiusXl
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(32.dp),
                                    strokeWidth = 3.dp,
                                    color = scheme.primary
                                )
                                Spacer(Modifier.height(16.dp))
                                Text(
                                    text = "Importing timetable…",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = scheme.onSurface
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = endpoint.host,
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = dsh.textTertiary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
