// 역할: androidx.webkit 네이티브 Multi-Profile(ProfileStore) 기반 계정별 완전 격리 세션과 제한 병렬 조회, 기존 CookieVault 무중단 1회 자동 마이그레이션, Google Silent Refresh 허용 및 실제 뷰포트 렌더링을 통해 다중 계정 제미나이 사용량을 빠르고 안정적으로 수집·관리합니다.
package com.example.gemgemgen.usage.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.gemgemgen.usage.domain.GeminiAccountProfile
import com.example.gemgemgen.usage.domain.GeminiUsageParser
import com.example.gemgemgen.usage.domain.GeminiUsageState
import com.example.gemgemgen.usage.usecase.GeminiUsageFetchResult
import com.example.gemgemgen.usage.usecase.MultiProfileGeminiUsageRemoteDataSource
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 다중 Google 계정(5개 이상)의 독립 세션 격리 및 사용량 페이지 스크래핑 엔진.
 *
 * - Android WebView 네이티브 [ProfileStore] + [WebViewCompat.setProfile]을 우선 사용하여
 *   계정마다 쿠키(`HttpOnly`/`SameSite`/`Expires` 포함)·`localStorage`·`IndexedDB`·캐시를 OS 수준에서 완전 격리합니다.
 * - 기존 [GeminiAccountCookieVault]에 저장되어 있던 쿠키는 네이티브 프로필 최초 진입 시 자동으로 1회 시드(마이그레이션)되어
 *   사용자가 기존 계정을 다시 로그인할 필요 없이 자연스럽게 네이티브 세션으로 전환됩니다.
 * - `accounts.google.com`의 무인 세션 갱신(`CheckCookie`/`RotateCookies`/`PassiveLogin`) 리다이렉트를 차단하지 않고
 *   통과시켜, 정상 세션이 로그인 풀림(`AuthRequired`)으로 오탐되는 문제를 구조적으로 방지합니다.
 * - 실제 모바일 뷰포트(`1080x1920`, `View.VISIBLE`)로 레이아웃하여 비부착 `1x1` WebView의 렌더링 스로틀링을 줄입니다.
 */
class MultiProfileGeminiUsageFetcher(
    context: Context,
    private val nowProvider: () -> Long = System::currentTimeMillis
) : MultiProfileGeminiUsageRemoteDataSource, GeminiAccountLoginSessionHandler {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionMutex = Mutex()
    private val nativeFetchSemaphore = Semaphore(MAX_CONCURRENT_NATIVE_FETCHES)
    private val nativeProfileMutexes = ConcurrentHashMap<String, Mutex>()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cookieVault = GeminiAccountCookieVault(appContext)

    // 네이티브 Multi-Profile 미지원 구형 WebView 환경 전용 폴백 상태
    private var legacySharedWebView: WebView? = null
    private val sanitizedProfilesInSession = HashSet<String>()
    private val activeLoginWebViewIds = HashSet<Int>()
    private val activeLoginProfileNames = HashSet<String>()
    private val loginSessionActive = MutableStateFlow(false)
    private val activeLoginProfilesFlow = MutableStateFlow<Set<String>>(emptySet())

    @Volatile
    private var activeCookieProfileName: String? = null

    @Volatile
    private var pendingSnapshotJob: Job? = null

    private val supportsNativeMultiProfile: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)
    }

    init {
        registerInstance(this)
    }

    override val maxConcurrentFetches: Int
        get() = if (supportsNativeMultiProfile) MAX_CONCURRENT_NATIVE_FETCHES else 1

    private fun nativeProfileMutex(profileName: String): Mutex =
        nativeProfileMutexes.computeIfAbsent(profileName) { Mutex() }

    override suspend fun fetchUsage(profile: GeminiAccountProfile): GeminiUsageFetchResult {
        return if (supportsNativeMultiProfile) {
            fetchUsageWithNativeProfile(profile)
        } else {
            fetchUsageWithLegacyCookieSwap(profile)
        }
    }

    private suspend fun fetchUsageWithNativeProfile(
        profile: GeminiAccountProfile
    ): GeminiUsageFetchResult {
        val profileName = profile.webViewProfileName
        val profileMutex = nativeProfileMutex(profileName)
        while (true) {
            // 동일 계정이 인앱 로그인 WebView에서 열려 있는 동안에만 대기 (타 계정 로그인과는 완전 독립)
            activeLoginProfilesFlow.first { profileName !in it }
            val resultOrRetry = nativeFetchSemaphore.withPermit {
                profileMutex.withLock {
                    if (profileName in activeLoginProfilesFlow.value) {
                        null
                    } else {
                        // 최초 1회 무중단 마이그레이션에 대비해 기존 CookieVault 스냅샷을 IO에서 먼저 읽어 둡니다.
                        val preloadedVaultCookies = withContext(Dispatchers.IO) {
                            cookieVault.loadCookiesForProfile(profileName)
                        }
                        withContext(Dispatchers.Main) {
                            val nativeProfile = ensureNativeProfileReadyOnMain(
                                profileName = profileName,
                                preloadedVaultCookies = preloadedVaultCookies
                            )
                            val webView = createScrapeWebViewOnMain(
                                nativeProfileName = profileName,
                                cookieManager = nativeProfile?.cookieManager ?: CookieManager.getInstance()
                            )
                            try {
                                val scrapeResult = performWebViewScrapeOnMain(webView)
                                // Google Silent Refresh 등으로 갱신된 최신 쿠키를 디스크에 즉시 반영
                                runCatching {
                                    (nativeProfile?.cookieManager ?: CookieManager.getInstance()).flush()
                                }
                                scrapeResult
                            } finally {
                                destroyWebViewSafelyOnMain(webView)
                            }
                        }
                    }
                }
            }
            if (resultOrRetry != null) return resultOrRetry
        }
    }

    private suspend fun fetchUsageWithLegacyCookieSwap(
        profile: GeminiAccountProfile
    ): GeminiUsageFetchResult {
        while (true) {
            loginSessionActive.first { !it }
            pendingSnapshotJob?.join()
            val resultOrRetry = sessionMutex.withLock {
                if (loginSessionActive.value) {
                    null
                } else {
                    withContext(Dispatchers.IO) {
                        cookieVault.loadCookiesForProfile(profile.webViewProfileName)
                    }
                    val (result, rawCookiesForSuccess) = withContext(Dispatchers.Main) {
                        val webView = getOrCreateLegacySharedWebView()
                        switchCookieSessionToProfileOnMain(profile.webViewProfileName, webView)

                        val scrapeResult = performWebViewScrapeOnMain(webView)
                        val capturedRaw = if (
                            scrapeResult.usageState is GeminiUsageState.Success &&
                            !profile.isConflictingDetectedEmail(scrapeResult.detectedEmail.orEmpty())
                        ) {
                            captureRawCookiesFromManager(CookieManager.getInstance())
                        } else {
                            null
                        }
                        scrapeResult to capturedRaw
                    }
                    if (rawCookiesForSuccess != null) {
                        withContext(Dispatchers.IO) {
                            persistCapturedCookiesOnIo(profile.webViewProfileName, rawCookiesForSuccess)
                        }
                    }
                    result
                }
            }
            if (resultOrRetry != null) return resultOrRetry
        }
    }

    override suspend fun clearAccountSession(profile: GeminiAccountProfile) {
        pendingSnapshotJob?.join()
        val profileName = profile.webViewProfileName
        val clearBlock: suspend () -> Unit = {
            withContext(Dispatchers.Main) {
                cookieVault.clearProfile(profileName)
                sanitizedProfilesInSession.remove(profileName)

                if (supportsNativeMultiProfile) {
                    clearNativeProfileDataOnMain(profileName, deleteProfile = true)
                } else if (activeCookieProfileName == profileName) {
                    clearCookieManagerNow(CookieManager.getInstance())
                    activeCookieProfileName = null
                }
            }
        }
        if (supportsNativeMultiProfile) {
            nativeProfileMutex(profileName).withLock { clearBlock() }
            nativeProfileMutexes.remove(profileName)
        } else {
            sessionMutex.withLock { clearBlock() }
        }
    }

    override suspend fun releaseIdleResources() {
        sessionMutex.withLock {
            withContext(Dispatchers.Main) {
                destroyLegacySharedWebViewOnMain()
            }
        }
    }

    private fun destroyLegacySharedWebViewOnMain() {
        val webView = legacySharedWebView ?: return
        legacySharedWebView = null
        destroyWebViewSafelyOnMain(webView)
    }

    private fun destroyWebViewSafelyOnMain(webView: WebView) {
        runCatching {
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            webView.removeJavascriptInterface(BRIDGE_NAME)
            webView.clearHistory()
            webView.clearCache(false)
            webView.loadUrl(BLANK_URL)
            webView.onPause()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }

    /**
     * 인앱 [계정 추가] 또는 [재로그인] 시 해당 계정 전용 독립 세션으로 로그인 WebView를 초기화합니다.
     *
     * 중요: 네이티브 프로필 바인딩(`WebViewCompat.setProfile`)은 반드시 `loadUrl()` 호출보다 먼저 실행되어야 합니다.
     */
    @SuppressLint("SetJavaScriptEnabled")
    override fun prepareLoginWebView(
        webView: WebView,
        profile: GeminiAccountProfile,
        clearExistingCookies: Boolean
    ) {
        val prepareAction: () -> Unit = {
            val profileName = profile.webViewProfileName
            activeLoginWebViewIds.add(System.identityHashCode(webView))
            activeLoginProfileNames.add(profileName)
            activeLoginProfilesFlow.value = activeLoginProfileNames.toSet()
            loginSessionActive.value = true

            if (supportsNativeMultiProfile) {
                val nativeProfile = runCatching {
                    ProfileStore.getInstance().getOrCreateProfile(profileName)
                }.getOrNull()

                if (clearExistingCookies) {
                    cookieVault.clearProfile(profileName)
                    clearNativeProfileDataOnMain(profileName, deleteProfile = false)
                } else {
                    val savedCookies = cookieVault.loadCookiesForProfile(profileName)
                    ensureNativeProfileReadyOnMain(
                        profileName = profileName,
                        preloadedVaultCookies = savedCookies
                    )
                }

                runCatching {
                    WebViewCompat.setProfile(webView, profileName)
                }

                val cookieManager = nativeProfile?.cookieManager ?: CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(webView, true)

                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    cacheMode = WebSettings.LOAD_DEFAULT
                    userAgentString = sanitizeWebViewUserAgent(userAgentString)
                }
            } else {
                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(webView, true)

                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    userAgentString = sanitizeWebViewUserAgent(userAgentString)
                }

                val previousProfile = activeCookieProfileName
                if (!previousProfile.isNullOrBlank() && previousProfile != profileName) {
                    snapshotActiveCookiesOnMain(previousProfile)
                }

                if (clearExistingCookies) {
                    cookieVault.clearProfile(profileName)
                    clearCookieManagerNow(cookieManager)
                    sanitizedProfilesInSession.add(profileName)
                    activeCookieProfileName = profileName
                } else {
                    switchCookieSessionToProfileOnMain(profileName, webView)
                }
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            prepareAction()
        } else {
            mainHandler.post(prepareAction)
        }
    }

    /**
     * 인앱 로그인 WebView에서 Google `CookieMismatch`(쿠키 설정 문제) 페이지 감지 시
     * 해당 계정의 오염된 쿠키만 즉시 비우고 깨끗한 로그인 세션으로 복구합니다.
     */
    override fun recoverFromCookieMismatch(
        profile: GeminiAccountProfile,
        webView: WebView
    ) {
        val recoverAction = {
            val profileName = profile.webViewProfileName
            cookieVault.clearProfile(profileName)

            val reloadLoginPage = {
                runCatching {
                    webView.stopLoading()
                    webView.clearCache(true)
                    webView.clearHistory()
                    webView.loadUrl(GeminiUsageParser.LOGIN_URL)
                }
                Unit
            }

            if (supportsNativeMultiProfile) {
                val existing = runCatching { ProfileStore.getInstance().getProfile(profileName) }.getOrNull()
                if (existing != null) {
                    runCatching { existing.webStorage.deleteAllData() }
                    existing.cookieManager.removeAllCookies {
                        runCatching { existing.cookieManager.flush() }
                        reloadLoginPage()
                    }
                } else {
                    reloadLoginPage()
                }
            } else {
                sanitizedProfilesInSession.add(profileName)
                activeCookieProfileName = profileName
                CookieManager.getInstance().removeAllCookies {
                    reloadLoginPage()
                }
            }
            Unit
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            recoverAction()
        } else {
            mainHandler.post(recoverAction)
        }
    }

    /**
     * 인앱 로그인 WebView에서 로그인 진행 중 또는 완료 시점의 쿠키를 해당 계정의 독립 프로필에 즉시 반영합니다.
     */
    override fun commitLoginSession(profile: GeminiAccountProfile) {
        val commitAction = {
            val profileName = profile.webViewProfileName
            if (supportsNativeMultiProfile) {
                runCatching {
                    ProfileStore.getInstance().getProfile(profileName)?.cookieManager?.flush()
                }
                Unit
            } else {
                activeCookieProfileName = profileName
                snapshotActiveCookiesOnMain(profileName)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            commitAction()
        } else {
            mainHandler.post(commitAction)
        }
    }

    /**
     * 로그인 WebView를 정리합니다. 쿠키를 디스크에 flush한 뒤 WebView를 완전히 파괴하고
     * 해당 프로필의 백그라운드 조회 잠금을 해제합니다.
     */
    override fun releaseLoginWebView(
        webView: WebView,
        profile: GeminiAccountProfile,
        commitCookies: Boolean
    ) {
        val releaseAction = {
            val profileName = profile.webViewProfileName
            if (commitCookies) {
                commitLoginSession(profile)
            }
            runCatching {
                if (supportsNativeMultiProfile) {
                    ProfileStore.getInstance().getProfile(profileName)?.cookieManager?.flush()
                } else {
                    CookieManager.getInstance().flush()
                }
                webView.stopLoading()
                webView.loadUrl(BLANK_URL)
                webView.clearHistory()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            }
            activeLoginWebViewIds.remove(System.identityHashCode(webView))
            activeLoginProfileNames.remove(profileName)
            activeLoginProfilesFlow.value = activeLoginProfileNames.toSet()
            if (activeLoginWebViewIds.isEmpty()) {
                loginSessionActive.value = false
            }
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseAction()
        } else {
            mainHandler.post(releaseAction)
        }
    }

    /**
     * 저장하지 않고 취소한 신규 계정의 세션 데이터(네이티브 프로필 + 금고)를 폐기합니다.
     */
    override fun discardLoginSession(profile: GeminiAccountProfile) {
        val discardAction = {
            val profileName = profile.webViewProfileName
            cookieVault.clearProfile(profileName)
            sanitizedProfilesInSession.remove(profileName)
            if (supportsNativeMultiProfile) {
                clearNativeProfileDataOnMain(profileName, deleteProfile = true)
            } else if (activeCookieProfileName == profileName) {
                clearCookieManagerNow(CookieManager.getInstance())
                activeCookieProfileName = null
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            discardAction()
        } else {
            mainHandler.post(discardAction)
        }
    }

    /**
     * 네이티브 [Profile]을 획득하고, 아직 네이티브 쿠키가 없는 기존 계정에 대해서는
     * 기존 [GeminiAccountCookieVault] 스냅샷을 1회 자동 시드(마이그레이션)합니다.
     *
     * 이미 네이티브 프로필에 Google 인증 쿠키(`SID`, `__Secure-1PSID` 등)가 들어 있다면
     * 절대 덮어쓰지 않고 Chromium이 관리하는 원본 쿠키(`HttpOnly`/`SameSite`/`Expires`)를 그대로 유지합니다.
     */
    private fun ensureNativeProfileReadyOnMain(
        profileName: String,
        preloadedVaultCookies: Map<String, List<String>>
    ): Profile? {
        if (profileName.isBlank()) return null
        return runCatching {
            val profile = ProfileStore.getInstance().getOrCreateProfile(profileName)
            val cookieManager = profile.cookieManager
            cookieManager.setAcceptCookie(true)

            val currentNativeRaw = captureRawCookiesFromManager(cookieManager)
            val currentNativeParsed = currentNativeRaw.mapValues { (_, raw) ->
                GeminiAccountCookieVault.splitCookieHeader(raw)
            }
            val nativeHasAuth = GeminiAccountCookieVault.hasAuthenticatedSessionCookies(currentNativeParsed)

            if (!nativeHasAuth && preloadedVaultCookies.isNotEmpty()) {
                val commands = GeminiAccountCookieVault.buildSetCookieCommands(
                    cookiesByOrigin = preloadedVaultCookies,
                    persistMaxAgeSeconds = MIGRATION_COOKIE_MAX_AGE_SECONDS
                )
                for ((targetUrl, setCookieHeader) in commands) {
                    cookieManager.setCookie(targetUrl, setCookieHeader)
                }
                cookieManager.flush()
            }
            profile
        }.getOrNull()
    }

    private fun clearNativeProfileDataOnMain(
        profileName: String,
        deleteProfile: Boolean
    ) {
        if (profileName.isBlank()) return
        runCatching {
            val store = ProfileStore.getInstance()
            val existing = store.getProfile(profileName)
            if (existing != null) {
                existing.cookieManager.removeAllCookies(null)
                existing.cookieManager.flush()
                existing.webStorage.deleteAllData()
            }
            if (deleteProfile) {
                // 현재 열려있는 WebView가 없으면 프로필 디렉토리까지 완전히 삭제
                runCatching { store.deleteProfile(profileName) }
            }
        }
    }

    private suspend fun performWebViewScrapeOnMain(
        webView: WebView
    ): GeminiUsageFetchResult =
        suspendCancellableCoroutine { continuation ->
            val completed = AtomicBoolean(false)
            var timeoutRunnable: Runnable? = null
            var pollTickRunnable: Runnable? = null

            fun finishWith(result: GeminiUsageFetchResult) {
                if (!completed.compareAndSet(false, true)) return
                timeoutRunnable?.let(mainHandler::removeCallbacks)
                pollTickRunnable?.let(mainHandler::removeCallbacks)
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    resetWebViewAfterScrape(webView)
                    if (continuation.isActive) {
                        continuation.resume(result)
                    }
                } else {
                    mainHandler.post {
                        resetWebViewAfterScrape(webView)
                        if (continuation.isActive) {
                            continuation.resume(result)
                        }
                    }
                }
            }

            val bridge = UsageBridge(
                nowProvider = nowProvider,
                onResult = ::finishWith
            )

            timeoutRunnable = Runnable {
                val currentUrl = runCatching { webView.url }.getOrNull()
                if (GeminiUsageParser.isAuthRedirectUrl(currentUrl)) {
                    finishWith(GeminiUsageFetchResult(GeminiUsageState.AuthRequired))
                } else {
                    finishWith(
                        GeminiUsageFetchResult(
                            GeminiUsageState.Error(
                                "제미나이 사용량 정보를 불러오지 못했습니다. (응답 시간 초과)"
                            )
                        )
                    )
                }
            }

            continuation.invokeOnCancellation {
                completed.set(true)
                timeoutRunnable?.let(mainHandler::removeCallbacks)
                pollTickRunnable?.let(mainHandler::removeCallbacks)
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    resetWebViewAfterScrape(webView)
                } else {
                    mainHandler.post {
                        resetWebViewAfterScrape(webView)
                    }
                }
            }

            webView.stopLoading()
            webView.removeJavascriptInterface(BRIDGE_NAME)
            webView.addJavascriptInterface(bridge, BRIDGE_NAME)

            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    if (!req.isForMainFrame && shouldBlockSubresourceRequest(req.url?.toString())) {
                        return createEmptyResourceResponse()
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    // Google의 무인 세션 갱신(CheckCookie, RotateCookies, PassiveLogin 등)이 완료될 수 있도록
                    // accounts.google.com 리다이렉트를 중간에 가로채지 않고 모두 통과시킵니다.
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                }

                private fun injectPollingIfReady(view: WebView?, url: String?) {
                    if (completed.get()) return
                    if (url.isNullOrBlank() || url == BLANK_URL) return

                    // 무인 쿠키 갱신 중간 단계 URL에서는 폴링을 서두르지 않고 최종 정착 페이지를 기다립니다.
                    if (GeminiUsageParser.isSilentAuthRefreshUrl(url)) {
                        return
                    }

                    view?.evaluateJavascript(POLLING_SCRIPT, null)
                    if (pollTickRunnable == null) {
                        val tick = object : Runnable {
                            override fun run() {
                                if (completed.get()) return
                                view?.evaluateJavascript(NATIVE_POLL_TICK_SCRIPT, null)
                                mainHandler.postDelayed(this, POLL_INTERVAL_MS)
                            }
                        }
                        pollTickRunnable = tick
                        mainHandler.postDelayed(tick, POLL_INTERVAL_MS)
                    }
                }

                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    super.onPageCommitVisible(view, url)
                    injectPollingIfReady(view, url)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectPollingIfReady(view, url)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        val failingUrl = request.url?.toString()
                        if (GeminiUsageParser.isInteractiveSignInUrl(failingUrl)) {
                            finishWith(GeminiUsageFetchResult(GeminiUsageState.AuthRequired))
                        } else {
                            val description = error?.description?.toString().orEmpty()
                            finishWith(
                                GeminiUsageFetchResult(
                                    GeminiUsageState.Error(
                                        if (description.isNotBlank()) {
                                            "사용량 페이지 로드 실패: $description"
                                        } else {
                                            "사용량 페이지를 불러오지 못했습니다."
                                        }
                                    )
                                )
                            )
                        }
                    }
                }
            }

            // 앱이 백그라운드일 때 스로틀링/일시정지된 WebView 타이머를 깨웁니다.
            runCatching {
                webView.onResume()
                webView.resumeTimers()
            }
            mainHandler.postDelayed(timeoutRunnable, NATIVE_SAFETY_TIMEOUT_MS)
            webView.loadUrl(GeminiUsageParser.USAGE_URL, NO_CACHE_HEADERS)
        }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createScrapeWebViewOnMain(
        nativeProfileName: String?,
        cookieManager: CookieManager
    ): WebView {
        return WebView(appContext).apply {
            if (!nativeProfileName.isNullOrBlank()) {
                runCatching { WebViewCompat.setProfile(this, nativeProfileName) }
            }
            // 실제 모바일 뷰포트로 레이아웃하여 1x1 / INVISIBLE 환경의 SPA 하이드레이션·IntersectionObserver 스로틀링 방지
            layoutParams = ViewGroup.LayoutParams(SCRAPE_VIEWPORT_WIDTH_PX, SCRAPE_VIEWPORT_HEIGHT_PX)
            visibility = View.VISIBLE
            measure(
                View.MeasureSpec.makeMeasureSpec(SCRAPE_VIEWPORT_WIDTH_PX, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(SCRAPE_VIEWPORT_HEIGHT_PX, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, SCRAPE_VIEWPORT_WIDTH_PX, SCRAPE_VIEWPORT_HEIGHT_PX)

            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                loadsImagesAutomatically = false
                blockNetworkImage = true
                mediaPlaybackRequiresUserGesture = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                userAgentString = sanitizeWebViewUserAgent(userAgentString)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun getOrCreateLegacySharedWebView(): WebView {
        legacySharedWebView?.let { return it }

        return createScrapeWebViewOnMain(
            nativeProfileName = null,
            cookieManager = CookieManager.getInstance()
        ).also { created ->
            legacySharedWebView = created
        }
    }

    private fun switchCookieSessionToProfileOnMain(profileName: String, webView: WebView) {
        if (profileName.isBlank()) return
        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)

            val previousProfile = activeCookieProfileName
            if (!previousProfile.isNullOrBlank() && previousProfile != profileName) {
                snapshotActiveCookiesOnMain(previousProfile)
            }

            val savedCookies = cookieVault.loadCookiesForProfile(profileName)
            val geminiCookieHeader = cookieManager.getCookie("https://gemini.google.com")
            val accountsCookieHeader = cookieManager.getCookie("https://accounts.google.com")

            val hasDuplicatesInCookieManager =
                GeminiAccountCookieVault.hasDuplicateCookieNames(geminiCookieHeader) ||
                    GeminiAccountCookieVault.hasDuplicateCookieNames(accountsCookieHeader)

            val shouldRestoreFromVault =
                previousProfile != profileName ||
                    hasDuplicatesInCookieManager ||
                    profileName !in sanitizedProfilesInSession

            if (shouldRestoreFromVault) {
                clearCookieManagerNow(cookieManager)
                val sourceCookies = if (savedCookies.isNotEmpty()) {
                    savedCookies
                } else if (previousProfile == profileName) {
                    mapOf(
                        "https://gemini.google.com" to GeminiAccountCookieVault.splitCookieHeader(geminiCookieHeader),
                        "https://accounts.google.com" to GeminiAccountCookieVault.splitCookieHeader(accountsCookieHeader)
                    )
                } else {
                    emptyMap()
                }
                val commands = GeminiAccountCookieVault.buildSetCookieCommands(
                    cookiesByOrigin = sourceCookies,
                    persistMaxAgeSeconds = MIGRATION_COOKIE_MAX_AGE_SECONDS
                )
                for ((targetUrl, setCookieHeader) in commands) {
                    cookieManager.setCookie(targetUrl, setCookieHeader)
                }
                cookieManager.flush()
                if (savedCookies.isEmpty() && sourceCookies.isNotEmpty()) {
                    cookieVault.saveCookiesForProfile(profileName, sourceCookies)
                }
            }

            sanitizedProfilesInSession.add(profileName)
            activeCookieProfileName = profileName
        }
    }

    private fun captureRawCookiesFromManager(cookieManager: CookieManager): Map<String, String?> {
        return GeminiAccountCookieVault.TRACKED_GOOGLE_ORIGINS.associateWith { origin ->
            cookieManager.getCookie(origin)
        }
    }

    private fun persistCapturedCookiesOnIo(
        profileName: String,
        rawByOrigin: Map<String, String?>
    ) {
        if (profileName.isBlank()) return
        runCatching {
            CookieManager.getInstance().flush()
            val captured = LinkedHashMap<String, List<String>>()
            for ((origin, rawCookie) in rawByOrigin) {
                val tokens = GeminiAccountCookieVault.splitCookieHeader(rawCookie)
                if (tokens.isNotEmpty()) {
                    captured[origin] = tokens
                }
            }
            if (captured.isNotEmpty()) {
                val existing = cookieVault.loadCookiesForProfile(profileName)
                val existingHasAuth = GeminiAccountCookieVault.hasAuthenticatedSessionCookies(existing)
                val capturedHasAuth = GeminiAccountCookieVault.hasAuthenticatedSessionCookies(captured)
                // 이미 인증된 세션 쿠키가 저장되어 있는 계정은 비로그인/리다이렉트 상태의 임시 쿠키(NID만 있는 상태)로 덮어쓰지 않음
                if (capturedHasAuth || !existingHasAuth) {
                    cookieVault.saveCookiesForProfile(profileName, captured)
                }
            }
        }
    }

    private fun snapshotActiveCookiesOnMain(profileName: String) {
        if (profileName.isBlank()) return
        runCatching {
            val rawByOrigin = captureRawCookiesFromManager(CookieManager.getInstance())
            val previousJob = pendingSnapshotJob
            pendingSnapshotJob = ioScope.launch {
                previousJob?.join()
                persistCapturedCookiesOnIo(profileName, rawByOrigin)
            }
        }
    }

    private fun clearCookieManagerNow(cookieManager: CookieManager) {
        runCatching {
            cookieManager.removeAllCookies(null)
        }
    }

    private fun resetWebViewAfterScrape(webView: WebView) {
        runCatching {
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            webView.removeJavascriptInterface(BRIDGE_NAME)
            webView.loadUrl(BLANK_URL)
        }
    }

    /**
     * WebView 내부 JS 폴링 스크립트와 네이티브 간 데이터를 전달하는 브릿지.
     */
    @Keep
    class UsageBridge(
        private val nowProvider: () -> Long,
        private val onResult: (GeminiUsageFetchResult) -> Unit
    ) {
        @JavascriptInterface
        fun onAuthRequired() {
            onResult(GeminiUsageFetchResult(GeminiUsageState.AuthRequired))
        }

        @JavascriptInterface
        fun onUsageParsed(
            fiveHourPercent: Int,
            fiveHourResetText: String,
            weeklyPercent: Int,
            weeklyResetText: String,
            detectedEmail: String,
            rawBodyText: String
        ) {
            val timestamp = nowProvider()
            val parsedFromBody = GeminiUsageParser.parse(
                bodyText = rawBodyText,
                updatedAt = timestamp
            )
            val success = parsedFromBody ?: GeminiUsageParser.createSuccess(
                fiveHourPercent = fiveHourPercent,
                fiveHourResetText = fiveHourResetText,
                weeklyPercent = weeklyPercent,
                weeklyResetText = weeklyResetText,
                updatedAt = timestamp
            )
            val resolvedEmail = GeminiUsageParser.extractAccountEmail(detectedEmail)
                ?: GeminiUsageParser.extractAccountEmail(rawBodyText)

            onResult(
                GeminiUsageFetchResult(
                    usageState = success,
                    detectedEmail = resolvedEmail
                )
            )
        }

        @JavascriptInterface
        fun onError(message: String) {
            onResult(
                GeminiUsageFetchResult(
                    GeminiUsageState.Error(
                        message.ifBlank { "제미나이 사용량 정보를 파싱하지 못했습니다." }
                    )
                )
            )
        }
    }

    companion object {
        const val BRIDGE_NAME = "UsageBridge"
        const val BLANK_URL = "about:blank"
        const val MAX_CONCURRENT_NATIVE_FETCHES = 2
        const val POLL_INTERVAL_MS = 80L
        const val MAX_POLL_DURATION_MS = 16_000L
        private const val DOM_SETTLE_MS = 350L
        private const val AUTH_SETTLE_MS = 1_200L
        private const val ZERO_SKELETON_GRACE_MS = 1_200L
        private const val MAX_POLL_ATTEMPTS = (MAX_POLL_DURATION_MS / POLL_INTERVAL_MS).toInt()
        private const val NATIVE_SAFETY_TIMEOUT_MS = 18_000L
        private const val SCRAPE_VIEWPORT_WIDTH_PX = 1080
        private const val SCRAPE_VIEWPORT_HEIGHT_PX = 1920
        private const val MIGRATION_COOKIE_MAX_AGE_SECONDS = 30L * 24L * 3600L
        private const val NATIVE_POLL_TICK_SCRIPT = "window.__gemPollTick && window.__gemPollTick()"
        private val NO_CACHE_HEADERS = mapOf(
            "Cache-Control" to "no-cache, no-store, must-revalidate",
            "Pragma" to "no-cache"
        )

        private val BLOCKED_SUBRESOURCE_EXTENSIONS = listOf(
            // 폰트
            ".woff2", ".woff", ".ttf", ".otf", ".eot",
            // 이미지 (svg, webp, gif, ico 포함)
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".bmp", ".tif", ".tiff", ".avif", ".heic", ".heif", ".cur",
            // 미디어
            ".mp4", ".webm", ".mp3", ".wav", ".ogg", ".m4a", ".avi", ".mov", ".flac", ".aac"
        )

        private val BLOCKED_SUBRESOURCE_HOSTS = listOf(
            // 폰트
            "fonts.gstatic.com",
            "fonts.googleapis.com",
            // 분석 / 로깅 / 텔레메트리 / 불필요 백그라운드 위젯
            "www.google-analytics.com",
            "ssl.google-analytics.com",
            "analytics.google.com",
            "www.googletagmanager.com",
            "googletagmanager.com",
            "play.google.com/log",
            "csp.withgoogle.com",
            "ogads-pa.clients6.google.com",
            "clientservices.googleapis.com",
            // 광고 / 마케팅 / 트래커
            "googleads.g.doubleclick.net",
            "stats.g.doubleclick.net",
            "adservice.google.com",
            "pagead2.googlesyndication.com"
        )

        /**
         * 사용량 숫자(DOM 텍스트) 렌더링과 무관한 폰트, 이미지, 미디어, 광고/분석 로그 요청인지 판별합니다.
         */
        fun shouldBlockSubresourceRequest(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val lower = url.lowercase()
            if (BLOCKED_SUBRESOURCE_HOSTS.any { lower.contains(it) }) return true
            val pathBeforeQuery = lower.substringBefore('?').substringBefore('#')
            return BLOCKED_SUBRESOURCE_EXTENSIONS.any { pathBeforeQuery.endsWith(it) }
        }

        private fun createEmptyResourceResponse(): WebResourceResponse {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                ByteArrayInputStream(ByteArray(0))
            )
        }

        @Volatile
        private var activeInstance: MultiProfileGeminiUsageFetcher? = null

        private fun registerInstance(instance: MultiProfileGeminiUsageFetcher) {
            activeInstance = instance
        }

        fun loginSessionHandler(): GeminiAccountLoginSessionHandler =
            checkNotNull(activeInstance) { "MultiProfileGeminiUsageFetcher가 아직 생성되지 않았습니다." }

        fun sanitizeWebViewUserAgent(rawUserAgent: String?): String {
            if (rawUserAgent.isNullOrBlank()) {
                return "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            }
            return rawUserAgent
                .replace("; wv", "")
                .replace(Regex("""Version/\d+\.\d+\s+"""), "")
                .trim()
        }

        val POLLING_SCRIPT: String = buildPollingScript()

        /**
         * 페이지 로드 후 1차 즉시 검사, MutationObserver(0ms 지연) 및 80ms fallback 폴링으로 사용량 DOM을 신속히 파싱하는 스크립트.
         * Google 무인 세션 갱신 중에는 조기 AuthRequired를 발생시키지 않고, 실제 로그인 입력 화면에 정착한 경우에만 인증 필요를 보고합니다.
         */
        fun buildPollingScript(): String = """
            (function() {
                // 이전 주입 스크립트 정리 (중복 실행 방지)
                if (window.__gemUsagePollingTimer) {
                    clearInterval(window.__gemUsagePollingTimer);
                    window.__gemUsagePollingTimer = null;
                }
                if (window.__gemUsageObserver) {
                    try { window.__gemUsageObserver.disconnect(); } catch (e) {}
                    window.__gemUsageObserver = null;
                }
                var attempts = 0;
                var done = false;
                var lastRunAt = 0;
                var maxAttempts = $MAX_POLL_ATTEMPTS;
                var lastCandidate = null;
                var lastSignature = '';
                var candidateChangedAt = 0;
                var authScreenFirstSeenAt = 0;

                function isSilentRefreshHref(href) {
                    if (href.indexOf('accounts.google.com') === -1) return false;
                    return href.indexOf('/checkcookie') !== -1 ||
                        href.indexOf('/rotatecookies') !== -1 ||
                        href.indexOf('/passivelogin') !== -1 ||
                        href.indexOf('/setosid') !== -1 ||
                        href.indexOf('/setaccount') !== -1 ||
                        href.indexOf('/listaccounts') !== -1 ||
                        href.indexOf('passive=true') !== -1;
                }

                function isInteractiveAuthScreen(href) {
                    if (href.indexOf('accounts.google.com') === -1) return false;
                    if (isSilentRefreshHref(href)) return false;
                    if (href.indexOf('/v3/signin/identifier') !== -1 ||
                        href.indexOf('/v3/signin/challenge') !== -1 ||
                        href.indexOf('/v3/signin/accountchooser') !== -1 ||
                        href.indexOf('/v3/signin/confirmidentifier') !== -1 ||
                        href.indexOf('/v3/signin/rejected') !== -1 ||
                        href.indexOf('/signin/v2/identifier') !== -1 ||
                        href.indexOf('/signin/v2/challenge') !== -1 ||
                        href.indexOf('/accountchooser') !== -1) {
                        return true;
                    }
                    try {
                        if (document.querySelector('#identifierId, input[type="email"], input[type="password"], [data-identifier]')) {
                            return true;
                        }
                    } catch (e) {}
                    return false;
                }

                function detectAccountEmail(bodyText) {
                    var emailRegex = /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/;
                    try {
                        var nodes = document.querySelectorAll('[aria-label*="@"], [data-email], a[href*="SignOutOptions"]');
                        for (var i = 0; i < nodes.length; i++) {
                            var attr = (nodes[i].getAttribute('data-email') || nodes[i].getAttribute('aria-label') || nodes[i].textContent || '');
                            var match = attr.match(emailRegex);
                            if (match && match[0]) return match[0];
                        }
                    } catch (e) {}
                    var bodyMatch = (bodyText || '').match(emailRegex);
                    return bodyMatch && bodyMatch[0] ? bodyMatch[0] : '';
                }

                function extractResetLine(segment, fallbackSegment, defaultLabel, excludeLine) {
                    var combined = [segment || '', fallbackSegment || ''];
                    var resetKeywordRegex = /(?:resets?\b[^\n\r]*|[^\n\r]*(?:초기화|재설정|리셋|갱신)[^\n\r]*)/i;
                    var timeHintRegex = /(?:[^\n\r]*(?:\d+\s*(?:(?:h|hr|hrs|hour|hours|m|min|mins|minute|minutes|d|day|days)\b|(?:개월|주|일|시간|시|분|초))|\d{1,2}\s*월\s*\d{1,2}\s*일|\d{1,2}:\d{2}|\d{1,2}\s*\/\s*\d{1,2})[^\n\r]*)/i;
                    var noisePrefixRegex = /^(?:used|remaining|사용됨|사용중|사용|남음)\s*[-·•:|]?\s*/i;
                    var headerRegex = /^(?:5\s*[- ]?\s*hour|five\s*[- ]?\s*hour|current|daily|weekly|5\s*시간|단기|주간|일일|한도|사용량|limit|usage|quota)\b/i;

                    for (var s = 0; s < combined.length; s++) {
                        var lines = combined[s].split(/\r?\n/);
                        for (var i = 0; i < lines.length; i++) {
                            var cleaned = lines[i].trim().replace(noisePrefixRegex, '').replace(/^[-·•:|]+|[-·•:|]+$/g, '').trim();
                            if (!cleaned) continue;
                            var explicitMatch = cleaned.match(resetKeywordRegex);
                            if (explicitMatch && explicitMatch[0]) {
                                var matchedText = explicitMatch[0].trim();
                                if (excludeLine && matchedText === excludeLine) continue;
                                return matchedText;
                            }
                        }
                        for (var j = 0; j < lines.length; j++) {
                            var candidate = lines[j].trim().replace(noisePrefixRegex, '').replace(/^[-·•:|]+|[-·•:|]+$/g, '').trim();
                            if (!candidate || headerRegex.test(candidate)) continue;
                            if (excludeLine && candidate === excludeLine) continue;
                            if (timeHintRegex.test(candidate)) {
                                return candidate;
                            }
                        }
                    }
                    return defaultLabel;
                }

                function cleanup() {
                    done = true;
                    if (window.__gemUsagePollingTimer) {
                        clearInterval(window.__gemUsagePollingTimer);
                        window.__gemUsagePollingTimer = null;
                    }
                    if (window.__gemUsageObserver) {
                        try { window.__gemUsageObserver.disconnect(); } catch (e) {}
                        window.__gemUsageObserver = null;
                    }
                    window.__gemPollTick = null;
                }

                function emitCandidate(candidate) {
                    if (!candidate) return;
                    if (window.$BRIDGE_NAME && window.$BRIDGE_NAME.onUsageParsed) {
                        window.$BRIDGE_NAME.onUsageParsed(
                            candidate.firstValue,
                            candidate.firstReset,
                            candidate.secondValue,
                            candidate.secondReset,
                            candidate.detectedEmail,
                            candidate.bodyText
                        );
                    }
                }

                function runCheck(isTimeout) {
                    if (done) return;
                    var now = Date.now();
                    lastRunAt = now;
                    var href = (window.location && window.location.href ? window.location.href : '').toLowerCase();

                    if (isInteractiveAuthScreen(href)) {
                        if (authScreenFirstSeenAt === 0) {
                            authScreenFirstSeenAt = now;
                        }
                        if (now - authScreenFirstSeenAt >= $AUTH_SETTLE_MS || isTimeout || attempts >= maxAttempts) {
                            cleanup();
                            if (window.$BRIDGE_NAME && window.$BRIDGE_NAME.onAuthRequired) {
                                window.$BRIDGE_NAME.onAuthRequired();
                            }
                        }
                        return;
                    } else {
                        authScreenFirstSeenAt = 0;
                    }

                    // 무인 세션 갱신(CheckCookie 등) 진행 중에는 DOM 파싱을 보류하고 리다이렉트 완료를 대기
                    if (href.indexOf('accounts.google.com') !== -1) {
                        if (isTimeout || attempts >= maxAttempts) {
                            cleanup();
                            if (window.$BRIDGE_NAME && window.$BRIDGE_NAME.onAuthRequired) {
                                window.$BRIDGE_NAME.onAuthRequired();
                            }
                        }
                        return;
                    }

                    var bodyText = (document.body && document.body.innerText) ? document.body.innerText : '';
                    var pctRegex = /(\d{1,3})\s*%/g;
                    var matches = [];
                    var m;
                    while ((m = pctRegex.exec(bodyText)) !== null) {
                        matches.push({
                            value: parseInt(m[1], 10),
                            start: m.index,
                            end: m.index + m[0].length
                        });
                    }

                    if (matches.length >= 2) {
                        var first = matches[0];
                        var second = matches[1];
                        var betweenSegment = bodyText.substring(first.end, second.start);
                        var beforeFirst = bodyText.substring(Math.max(0, first.start - 200), first.start);
                        var afterSecond = bodyText.substring(second.end, Math.min(bodyText.length, second.end + 400));

                        var firstReset = extractResetLine(betweenSegment, beforeFirst, '5시간 주기 자동 초기화', '');
                        var secondReset = extractResetLine(afterSecond, betweenSegment.slice(-200), '주간 주기 자동 초기화', firstReset);
                        var detectedEmail = detectAccountEmail(bodyText);

                        var sig = first.value + '|' + second.value + '|' + firstReset + '|' + secondReset + '|' + detectedEmail;
                        if (sig !== lastSignature) {
                            lastSignature = sig;
                            candidateChangedAt = now;
                        }
                        lastCandidate = {
                            firstValue: first.value,
                            firstReset: firstReset,
                            secondValue: second.value,
                            secondReset: secondReset,
                            detectedEmail: detectedEmail,
                            bodyText: bodyText
                        };

                        var isZeroSkeleton = (
                            first.value === 0 &&
                            second.value === 0 &&
                            firstReset === '5시간 주기 자동 초기화' &&
                            secondReset === '주간 주기 자동 초기화'
                        );
                        var requiredSettleMs = isZeroSkeleton ? $ZERO_SKELETON_GRACE_MS : $DOM_SETTLE_MS;
                        if (now - candidateChangedAt >= requiredSettleMs || isTimeout || attempts >= maxAttempts) {
                            cleanup();
                            emitCandidate(lastCandidate);
                        }
                        return;
                    }

                    if (isTimeout || attempts >= maxAttempts) {
                        if (lastCandidate) {
                            cleanup();
                            emitCandidate(lastCandidate);
                            return;
                        }
                        cleanup();
                        if (href.indexOf('accounts.google.com') !== -1) {
                            if (window.$BRIDGE_NAME && window.$BRIDGE_NAME.onAuthRequired) {
                                window.$BRIDGE_NAME.onAuthRequired();
                            }
                        } else if (window.$BRIDGE_NAME && window.$BRIDGE_NAME.onError) {
                            window.$BRIDGE_NAME.onError('사용량 한도 수치가 렌더링되지 않았습니다. 로그인 상태를 확인해 주세요.');
                        }
                    }
                }

                // 1. 주입 즉시 1차 즉시 실행 검사 (0ms 지연)
                runCheck(false);

                // 2. 대상 DOM이 렌더링되는 순간 0ms 딜레이로 즉시 네이티브 브릿지를 호출하는 MutationObserver 등록
                if (!done && typeof MutationObserver !== 'undefined') {
                    try {
                        var targetNode = document.body || document.documentElement;
                        if (targetNode) {
                            var observer = new MutationObserver(function() {
                                if (done) return;
                                runCheck(false);
                            });
                            observer.observe(targetNode, {
                                childList: true,
                                subtree: true,
                                characterData: true
                            });
                            window.__gemUsageObserver = observer;
                        }
                    } catch (e) {}
                }

                // 3. 백그라운드 스로틀링이나 MutationObserver 미지원/누락 대비 네이티브 보조 틱
                window.__gemPollTick = function() {
                    if (done) return;
                    if (Date.now() - lastRunAt >= $POLL_INTERVAL_MS - 30) {
                        attempts++;
                        runCheck(attempts >= maxAttempts);
                    }
                };

                // 4. Fallback 주기적 폴링 타이머
                if (!done && attempts < maxAttempts) {
                    window.__gemUsagePollingTimer = setInterval(function() {
                        if (done) return;
                        attempts++;
                        runCheck(attempts >= maxAttempts);
                    }, $POLL_INTERVAL_MS);
                }
            })();
        """.trimIndent()
    }
}
