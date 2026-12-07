package ru.skywige.swds

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * Главный экран Pocket — локальные панели и WebView для существующих серверных модулей.
 * Вход в SWDS — по токену устройства через /modules/mobile/api/web_login.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var bar: ProgressBar
    private lateinit var nav: LinearLayout
    private val tabs = ArrayList<Pair<TextView, String>>()
    private val main = Handler(Looper.getMainLooper())
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var pendingPermission: PermissionRequest? = null
    private var loggedIn = false
    private var lastError = 0L
    private lateinit var connectionBanner: TextView
    private var connectionSubscription: AutoCloseable? = null
    private var hasRemoteContent = false
    private var returnAfterReconnect = false
    private var lastRemotePath = "/"
    private var fsView: View? = null                               // видео во весь экран (Fullscreen API страницы)
    private var fsCallback: WebChromeClient.CustomViewCallback? = null
    private var pageImmersive = false                              // страница открыла свой видеоплеер на весь экран

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val TABS = listOf(
        Triple("⌂", "Главная", "/"),
        Triple("▣", "ПК", "#pc"),
        Triple("▤", "Файлы", "#transfers"),
        Triple("◷", "Активность", "#activity"),
        Triple("☰", "Ещё", "")
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Prefs(this)
        val data = intent?.data
        if (data?.scheme == "swds" && data.host == "pair") {
            startActivity(Intent(this, PairActivity::class.java).setData(data)); finish(); return
        }
        if (!p.paired) {
            startActivity(Intent(this, PairActivity::class.java)); finish(); return
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(this)
        web = WebView(this)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP))
        connectionBanner = TextView(this).apply {
            visibility = View.GONE
            textSize = 12f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxLines = 2
            elevation = dp(8).toFloat()
            setOnClickListener {
                if (ConnectionManager.snapshot().phase in setOf(ConnectionPhase.AUTH_ERROR, ConnectionPhase.TRUST_ERROR, ConnectionPhase.UNPAIRED))
                    startActivity(Intent(this@MainActivity, SettingsActivity::class.java).putExtra("section", "link"))
                else ConnectionManager.retryNow()
            }
            contentDescription = "Состояние подключения. Нажмите для повтора проверки."
        }
        frame.addView(connectionBanner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            leftMargin = dp(10); rightMargin = dp(10); topMargin = dp(8)
        })
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        root.addView(nav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))
        setContentView(root)
        buildNav()
        applyTheme()

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setGeolocationEnabled(true)
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            userAgentString = userAgentString + " " + Api.UA
        }
        web.addJavascriptInterface(PageBridge(), "SWDSPocket")
        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, ua, cd, mime, len -> download(url, ua, cd, mime, len) }

        Events.onTheme = { applyTheme(); if (loggedIn) web.reload() }
        current = java.lang.ref.WeakReference(this)
        ConnectionManager.start(this)
        connectionSubscription = ConnectionManager.observe { state -> main.post { if (!isFinishing) renderConnection(state) } }
        askNotificationPermission()
        if (intent?.getBooleanExtra("offline", false) == true) showOffline() else open(pathFrom(intent) ?: "/")
        PushService.start(this)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val data = intent?.data
        if (data?.scheme == "swds" && data.host == "pair") {
            startActivity(Intent(this, PairActivity::class.java).setData(data)); return
        }
        if (intent?.getBooleanExtra("offline", false) == true) { showOffline(); return }
        pathFrom(intent)?.let { open(it) }
    }

    override fun onStart() {
        super.onStart()
        ConnectionManager.start(this)
    }

    override fun onStop() {
        ConnectionManager.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        visible = true
        if (!Prefs(this).paired) { startActivity(Intent(this, PairActivity::class.java)); finish(); return }
        val app = applicationContext
        TrackService.start(this)                                    // «Записывать маршруты» — запуск, пока приложение на экране
        PocketExecutors.execute("resume-refresh") {
            runCatching { Bridge.hello(this) }
            main.post { if (!isFinishing) applyTheme() }
            // приложение на экране — Health Connect разрешает читать и без «фонового» разрешения
            val p = Prefs(app)
            if (p.healthEnabled && System.currentTimeMillis() - p.healthLastSync > 20 * 60_000L) {
                runCatching { Health.sync(app) }
                runCatching { Health.pullServerSummary(app) }
            }
            runCatching { OfflineData.maybeFetch(app, 10 * 60_000L) }
            val p2 = Prefs(app)
            if (p2.subEnabled) {                                    // саб-сервер: подтянуть свежее / отправить сделанное без сети
                LocalServer.start(app)
                val last = LocalStore.get(app).meta("last_sync")?.toLongOrNull() ?: 0
                if (System.currentTimeMillis() / 1000 - last > 300) runCatching { SubSync.sync(app) }
            }
        }
        PushService.start(this)
        syncFoldersIfStale()
        ConnectionManager.retryNow()
    }

    /** Открыли приложение — подтянуть изменения папок «в обе стороны», если давно не синхронизировались. */
    private fun syncFoldersIfStale() {
        val rules = Prefs(this).syncRules
        val now = System.currentTimeMillis()
        val stale = (0 until rules.length()).mapNotNull { rules.optJSONObject(it) }.any {
            it.optBoolean("enabled", true) && it.optString("mode", FolderSync.UPLOAD) != FolderSync.UPLOAD &&
                    now - it.optLong("last_sync", 0) > 2 * 60_000
        }
        if (stale) SyncWorker.now(this, "folders")
    }

    override fun onPause() {
        visible = false
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        if (Events.onTheme != null) Events.onTheme = null
        connectionSubscription?.close(); connectionSubscription = null
        ConnectionManager.stop()
        removeFullscreenView()
        if (current?.get() === this) { current = null; MediaHub.clearLocal(this) }
        if (::web.isInitialized) runCatching { web.destroy() }
        super.onDestroy()
    }

    // ───────── геймпад → игровой режим консоли ВМ ─────────
    private var padToJs = false
    private var padAxes = FloatArray(8)

    private fun isPad(src: Int) = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
        (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (padToJs && ::web.isInitialized && isPad(e.source)) {
            val idx = PAD_KEYS[e.keyCode]
            if (idx != null) {
                if (e.repeatCount == 0 && (e.action == KeyEvent.ACTION_DOWN || e.action == KeyEvent.ACTION_UP))
                    web.evaluateJavascript("window.SWDSPad&&SWDSPad.key($idx,${e.action == KeyEvent.ACTION_DOWN})", null)
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (padToJs && ::web.isInitialized && (e.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            && e.action == MotionEvent.ACTION_MOVE) {
            val v = floatArrayOf(e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y),
                e.getAxisValue(MotionEvent.AXIS_Z), e.getAxisValue(MotionEvent.AXIS_RZ),
                maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)),
                maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)),
                e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y))
            if (v.indices.any { kotlin.math.abs(v[it] - padAxes[it]) > 0.02f }) {
                padAxes = v
                web.evaluateJavascript("window.SWDSPad&&SWDSPad.axes([${v.joinToString(",") { "%.3f".format(java.util.Locale.US, it) }}])", null)
            }
            return true
        }
        return super.dispatchGenericMotionEvent(e)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (fsView != null) exitFullscreen()
        else if (pageImmersive) web.evaluateJavascript(JS_PLAYER_BACK, null)   // «Назад» закрывает плеер, а не уводит со страницы
        else if (::web.isInitialized && web.canGoBack()) web.goBack()
        else if (MediaHub.foreground) moveTaskToBack(true)          // музыка играет — не закрываем, а сворачиваем
        else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()                               // системные панели возвращаются после диалогов и смены приложений
    }

    // ───────── полноэкранное видео ─────────
    /** Пока идёт видео на весь экран, нижняя навигация и системные панели не должны его перекрывать. */
    private fun applyImmersive() {
        if (!::nav.isInitialized) return
        val on = fsView != null || pageImmersive
        nav.visibility = if (on) View.GONE else View.VISIBLE
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (on) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController ?: return
            if (on) {
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(WindowInsets.Type.systemBars())
            } else c.show(WindowInsets.Type.systemBars())
        } else {
            val hide = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                if (on) window.decorView.systemUiVisibility or hide else window.decorView.systemUiVisibility and hide.inv()
        }
    }

    private fun removeFullscreenView() {
        val v = fsView ?: return
        (window.decorView as? ViewGroup)?.removeView(v)
        fsView = null
        fsCallback = null
        applyImmersive()
    }

    /** Выход по кнопке «Назад»: WebView сообщит странице, что полноэкранный режим закрыт. */
    private fun exitFullscreen() {
        val cb = fsCallback
        removeFullscreenView()
        cb?.onCustomViewHidden()
    }

    private fun pathFrom(i: Intent?): String? {
        i?.getStringExtra("path")?.takeIf { it.isNotEmpty() }?.let { return it }
        val d = i?.data ?: return null
        if (d.scheme == "swds") return d.getQueryParameter("path") ?: d.path?.ifEmpty { null } ?: "/"
        return null
    }

    private fun base() = Prefs(this).let { it.activeServer.ifEmpty { it.servers.firstOrNull() ?: "" } }

    /** Главная Pocket локальная: серверные модули открываются по существующим маршрутам SWDS. */
    fun open(path: String) {
        when (path) {
            "/", "#home" -> { showHomeDashboard(); return }
            "#activity" -> { showActivityPage(); return }
            "#transfers" -> { showTransfersPage(); return }
            "#pc" -> { showPcPage(); return }
        }
        openServer(path)
    }

    private fun openServer(path: String) {
        val b = base()
        if (b.isEmpty()) return
        lastRemotePath = path
        if (path.startsWith("/") && path != "/") Prefs(this).rememberModule(path)
        returnAfterReconnect = false
        hasRemoteContent = hasRemoteContent || (web.url?.let { isOurs(it) } == true)
        if (path.startsWith("http://") || path.startsWith("https://")) { web.loadUrl(path); return }
        if (!loggedIn) login(path) else web.loadUrl(b + path)
    }

    private fun showHomeDashboard() {
        returnAfterReconnect = false
        loggedIn = false
        web.loadUrl("file:///android_asset/home.html")
        highlight(web.url)
    }

    private fun showActivityPage() {
        returnAfterReconnect = false
        loggedIn = false
        web.loadUrl("file:///android_asset/activity.html")
        highlight(web.url)
    }

    private fun showPcPage() {
        returnAfterReconnect = false
        loggedIn = false
        web.loadUrl("file:///android_asset/pc.html")
        highlight(web.url)
    }

    private fun showTransfersPage() {
        returnAfterReconnect = false
        loggedIn = false
        web.loadUrl("file:///android_asset/transfers.html")
        highlight(web.url)
    }

    private fun renderConnection(state: ConnectionSnapshot) {
        if (!::connectionBanner.isInitialized) return
        val pal = Theme.palette(this)
        val text: String
        val bg: Int
        val fg: Int
        when (state.phase) {
            ConnectionPhase.ONLINE -> {
                connectionBanner.visibility = View.GONE
                if (returnAfterReconnect) {
                    returnAfterReconnect = false
                    openServer(lastRemotePath)
                }
                return
            }
            ConnectionPhase.UNKNOWN, ConnectionPhase.CONNECTING -> {
                connectionBanner.visibility = View.GONE
                return
            }
            ConnectionPhase.DEGRADED, ConnectionPhase.RECOVERING -> {
                text = if (state.phase == ConnectionPhase.RECOVERING) "◌ Восстанавливаем связь с SWDS · нажмите для проверки"
                    else "◌ Связь нестабильна · ${state.detail.ifEmpty { "проверяем сервер" }}"
                bg = if (pal.dark) 0xFF493817.toInt() else 0xFFFFF2D6.toInt()
                fg = if (pal.dark) 0xFFFFD58A.toInt() else 0xFF7A4B00.toInt()
            }
            ConnectionPhase.OFFLINE -> {
                text = "Нет связи с сервером · повторяем подключение · нажмите для повтора"
                bg = if (pal.dark) 0xFF49272B.toInt() else 0xFFFFE7E9.toInt()
                fg = if (pal.dark) 0xFFFFA8B0.toInt() else 0xFF9B1C2B.toInt()
            }
            ConnectionPhase.LOCAL -> {
                text = "Локальный режим · изменения сохраняются на телефоне · сервер недоступен"
                bg = if (pal.dark) 0xFF263B50.toInt() else 0xFFE5F2FF.toInt()
                fg = if (pal.dark) 0xFFB8DBFF.toInt() else 0xFF164C78.toInt()
            }
            ConnectionPhase.AUTH_ERROR -> {
                text = "Сервер доступен, но отклонил авторизацию · проверьте привязку"
                bg = if (pal.dark) 0xFF49272B.toInt() else 0xFFFFE7E9.toInt()
                fg = if (pal.dark) 0xFFFFA8B0.toInt() else 0xFF9B1C2B.toInt()
            }
            ConnectionPhase.TRUST_ERROR -> {
                text = "Не совпадает сертификат сервера · проверьте SWDS в настройках"
                bg = if (pal.dark) 0xFF49272B.toInt() else 0xFFFFE7E9.toInt()
                fg = if (pal.dark) 0xFFFFA8B0.toInt() else 0xFF9B1C2B.toInt()
            }
            ConnectionPhase.UNPAIRED -> {
                text = "Телефон не привязан к SWDS"
                bg = pal.surface; fg = pal.text
            }
        }
        connectionBanner.text = text
        connectionBanner.setTextColor(fg)
        connectionBanner.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat(); setColor(bg)
            setStroke(dp(1), (fg and 0x00FFFFFF) or 0x22000000)
        }
        connectionBanner.visibility = View.VISIBLE
        connectionBanner.contentDescription = "$text. Нажмите, чтобы повторить проверку."
    }

    private fun login(next: String) {
        val p = Prefs(this)
        web.loadUrl(base() + "/modules/mobile/api/web_login?next=" + Uri.encode(next),
            mapOf("Authorization" to "Bearer " + p.token))
        loggedIn = true
    }

    private fun isOurs(url: String): Boolean {
        val host = Uri.parse(url).host?.lowercase() ?: return false
        return Prefs(this).servers.any { Uri.parse(it).host?.lowercase() == host }
    }

    // ───────── навигация ─────────
    private fun buildNav() {
        nav.removeAllViews(); tabs.clear()
        for ((icon, label, path) in TABS) {
            val t = TextView(this).apply {
                text = android.text.SpannableString("$icon\n$label").apply {
                    setSpan(android.text.style.RelativeSizeSpan(1.55f), 0, icon.length, 0)
                }
                gravity = Gravity.CENTER; textSize = 11f
                setLineSpacing(dp(1).toFloat(), 1f)
                setOnClickListener {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    if (path.isEmpty()) more(this) else if (path == "#activity") openTarget(path) else {
                        val cur = web.url ?: ""
                        if (cur.startsWith(base() + path.substringBefore('#')) && path != "/") web.reload() else open(path)
                    }
                }
            }
            nav.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            tabs.add(t to path)
        }
    }

    private fun highlight(url: String?) {
        val pal = Theme.palette(this)
        val local = url.orEmpty()
        val path = url?.let { u -> val b = base(); if (u.startsWith(b)) u.substring(b.length) else "" } ?: ""
        var best: TextView? = when {
            local.endsWith("/home.html") -> tabs.firstOrNull()?.first
            local.endsWith("/pc.html") -> tabs.getOrNull(1)?.first
            local.endsWith("/activity.html") -> tabs.getOrNull(3)?.first
            local.endsWith("/transfers.html") -> tabs.getOrNull(2)?.first
            else -> null
        }
        var bestLen = -1
        if (best == null) for ((t, p) in tabs) {
            if (p.isEmpty() || p.startsWith("#")) continue
            val pp = p.substringBefore('#')
            val hit = if (pp == "/") path == "/" || path.isEmpty() || path.startsWith("/?") else path.startsWith(pp) &&
                    (p.indexOf('#') < 0 || path.contains(p.substringAfter('#')))
            if (hit && pp.length > bestLen) { best = t; bestLen = pp.length }
        }
        for ((t, _) in tabs) {
            val on = t == best
            t.setTextColor(if (on) pal.accent else pal.muted)
            t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
            t.background = if (on) android.graphics.drawable.InsetDrawable(GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor((pal.accent and 0x00FFFFFF) or (if (pal.dark) 0x2E000000 else 0x1F000000))
            }, dp(6), dp(5), dp(6), dp(5)) else null
        }
    }

    /** «Ещё»: всё приложение плитками по разделам, в нижней шторке. */
    private fun more(@Suppress("UNUSED_PARAMETER") anchor: View) {
        val pal = Theme.palette(this)
        data class T(val icon: String, val title: String, val target: String, val color: Int)
        val blue = 0xFF3B82F6.toInt(); val violet = 0xFF8B5CF6.toInt(); val green = 0xFF10B981.toInt()
        val amber = 0xFFF59E0B.toInt(); val pink = 0xFFEC4899.toInt(); val slate = 0xFF64748B.toInt(); val cyan = 0xFF06B6D4.toInt()
        val groups = listOf(
            "Телефон и компьютер" to listOf(
                T("🎛", "Пульт ПК", "/modules/mobile/remote", blue),
                T("🖥", "Устройства", "/modules/remote_control/window", blue),
                T("💻", "Виртуальные машины", "/modules/virtualization/pocket", violet),
                T("📤", "Отправить на ПК", "#send", cyan),
                T("🔄", "Синхронизация", "#sync", cyan),
                T("📲", "Уведомления телефона", "/modules/mobile/window#feed", slate),
                T("📱", "Общая папка", "/modules/mobile/window", slate)
            ),
            "Личное" to listOf(
                T("🔐", "Пароли", "#passwords", amber),
                T("🎮", "Игры SWDS", "/modules/games/window", violet),
                T("🕹", "Игры телефона", "#games", violet),
                T("📍", "Мои места", "#places", green),
                T("▶️", "Ролики и каналы", "/modules/media_manager/window#/tube", pink),
                T("✉️", "Почта", "/modules/mail/window", blue),
                T("🛒", "Покупки", "/modules/shopping/window", green),
                T("🏠", "Умный дом", "/modules/smart_home/window", amber)
            ),
            "Здоровье и дела" to listOf(
                T("⌚", "Браслет", "/modules/bracelet/window", pink),
                T("✅", "Задачи", "/modules/tasks/window", green),
                T("📝", "Заметки", "/modules/notes_manager/window", amber),
                T("📅", "Календарь", "/modules/calendar/window", blue),
                T("💳", "Кошелёк", "/modules/wallet/window", green),
                T("🌦", "Погода", "/modules/weather/window", cyan),
                T("🗺", "Геолокация", "/modules/geolocation/window", green),
                T("🛣", "Передвижения", "/modules/travels/window", violet),
                T("📚", "Библиотека", "#library", amber),
                T("📴", "Без связи", "#offline", slate)
            ),
            "SWDS" to listOf(
                T("🎙", "Ассистент", "#assist", violet),
                T("🧩", "Все модули", "/ui/modules", blue),
                T("🔔", "Уведомления", "/modules/notifications/window", amber),
                T("⚡", "Команды", "/ui/commands", amber),
                T("🤖", "Автоматизации", "/ui/scheduler", cyan),
                T("🧱", "Виджеты", "/modules/desktop_widgets/window", pink),
                T("🎨", "Темы", "/modules/theme_manager/window", pink),
                T("💽", "Хранилище", "/ui/storage", slate)
            ),
            "Приложение" to listOf(
                T("⚙", "Настройки", "#settings", slate),
                T("❤️", "Health Connect", "#health", pink),
                T("⟳", "Обновить", "#reload", slate)
            )
        )
        val dlg = android.app.Dialog(this)
        val cols = if (resources.configuration.screenWidthDp >= 600) 6 else 4
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(24))
        }
        // ручка шторки
        list.addView(View(this).apply {
            background = GradientDrawable().apply { setColor((pal.muted and 0x00FFFFFF) or 0x55000000); cornerRadius = dp(3).toFloat() }
        }, LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(6) })
        val search = android.widget.EditText(this).apply {
            hint = "Найти модуль или действие…"; textSize = 14f; setSingleLine(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setTextColor(pal.text); setHintTextColor(pal.muted)
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(pal.bg); setStroke(dp(1), (pal.muted and 0x00FFFFFF) or 0x33000000) }
        }
        list.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { bottomMargin = dp(4) })
        list.addView(TextView(this).apply {
            text = "Долгое нажатие на модуль добавляет его в избранное"
            textSize = 11f; setTextColor(pal.muted); setPadding(dp(4), dp(4), dp(4), dp(4))
        })
        val searchableSections = ArrayList<Triple<TextView, android.widget.GridLayout, List<View>>>()
        fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())
        for ((title, items) in groups) {
            val header = TextView(this).apply {
                text = title.uppercase(); textSize = 11f; letterSpacing = 0.08f
                setTextColor(pal.muted); setTypeface(null, Typeface.BOLD)
                setPadding(dp(6), dp(14), dp(6), dp(8))
            }
            list.addView(header)
            val grid = android.widget.GridLayout(this).apply { columnCount = cols; useDefaultMargins = false }
            val sectionTiles = ArrayList<View>()
            for (t in items) {
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    setPadding(dp(4), dp(10), dp(4), dp(8))
                    tag = t.title
                    background = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf((t.color and 0x00FFFFFF) or 0x44000000),
                        GradientDrawable().apply {
                            cornerRadius = dp(18).toFloat()
                            setColor(mix(pal.surface, t.color, if (pal.dark) 0.16f else 0.09f))
                            setStroke(1, (t.color and 0x00FFFFFF) or (if (pal.dark) 0x30000000 else 0x22000000))
                        }, null)
                    setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK); dlg.dismiss(); openTarget(t.target) }
                    setOnLongClickListener {
                        if (t.target.startsWith("/")) {
                            val p = Prefs(this@MainActivity)
                            val fav = p.favoriteModules.toMutableList()
                            if (t.target in fav) fav.remove(t.target) else if (fav.size < 24) fav.add(t.target)
                            p.favoriteModules = fav
                            Events.toast(this@MainActivity, if (t.target in fav) "★ Добавлено в избранное" else "Убрано из избранного")
                        } else Events.toast(this@MainActivity, "В избранное можно добавить серверные модули")
                        true
                    }
                    contentDescription = t.title
                }
                sectionTiles.add(tile)
                tile.addView(TextView(this).apply {
                    text = t.icon; textSize = 25f; gravity = Gravity.CENTER
                })
                tile.addView(TextView(this).apply {
                    text = t.title; textSize = 11.5f; gravity = Gravity.CENTER; setTextColor(pal.text)
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(4), 0, 0)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                })
                val lp = android.widget.GridLayout.LayoutParams(
                    android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                    android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply {
                    width = 0; height = dp(86); setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                grid.addView(tile, lp)
            }
            list.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            searchableSections.add(Triple(header, grid, sectionTiles))
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                for ((header, grid, tiles) in searchableSections) {
                    var visible = 0
                    for (tile in tiles) {
                        val show = q.isEmpty() || (tile.tag as? String)?.lowercase()?.contains(q) == true
                        tile.visibility = if (show) View.VISIBLE else View.GONE
                        if (show) visible++
                    }
                    header.visibility = if (visible > 0) View.VISIBLE else View.GONE
                    grid.visibility = if (visible > 0) View.VISIBLE else View.GONE
                }
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        val sheet = android.widget.ScrollView(this).apply {
            addView(list)
            background = GradientDrawable().apply {
                setColor(pal.surface)
                val r = dp(26).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dlg.setContentView(sheet)
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.82).toInt())
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        dlg.show()
    }

    private fun openTarget(target: String) {
        when (target) {
            "#home" -> showHomeDashboard()
            "#activity" -> showActivityPage()
            "#transfers" -> showTransfersPage()
            "#pc" -> showPcPage()
            "#server-home" -> openServer("/")
            "#settings" -> startActivity(Intent(this, SettingsActivity::class.java))
            "#sync" -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("section", "sync"))
            "#reload" -> web.reload()
            "#offline" -> showOffline()
            "#library" -> startActivity(Intent(this, LibraryActivity::class.java))
            "#passwords" -> startActivity(Intent(this, PassActivity::class.java))
            "#places" -> startActivity(Intent(this, PlacesActivity::class.java))
            "#games" -> startActivity(Intent(this, GamesActivity::class.java))
            "#health" -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("section", "health"))
            "#assist" -> startActivity(Intent(this, AssistActivity::class.java))
            "#send" -> startActivity(Intent(this, ShareActivity::class.java).setAction(ShareActivity.A_PICK))
            else -> open(target)
        }
    }

    private fun applyTheme() {
        val pal = Theme.palette(this)
        window.statusBarColor = pal.topbar
        window.navigationBarColor = pal.surface
        if (Build.VERSION.SDK_INT >= 26) {
            var flags = window.decorView.systemUiVisibility
            flags = if (Theme.isLight(pal.surface)) flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            else flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            flags = if (Theme.isLight(pal.topbar)) flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            else flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
        nav.background = GradientDrawable().apply {
            setColor(pal.surface)
            setStroke(1, (pal.muted and 0x00FFFFFF) or 0x22000000)
        }
        web.setBackgroundColor(pal.bg)
        bar.progressTintList = android.content.res.ColorStateList.valueOf(pal.accent)
        highlight(web.url)
        applyImmersive()
    }

    // ───────── WebView ─────────
    inner class Client : WebViewClient() {
        // музыка и видео, скачанные на телефон, играют из памяти телефона (без сети и без шумов недогруженного потока)
        override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): android.webkit.WebResourceResponse? =
            runCatching { MediaOffline.intercept(this@MainActivity, req) }.getOrNull() ?: super.shouldInterceptRequest(view, req)

        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            val url = req.url.toString()
            if (url.startsWith("swds://")) { onNewIntent(Intent(Intent.ACTION_VIEW, req.url)); return true }
            if (url.startsWith("http://127.0.0.1:") || url.startsWith("http://localhost:")) return false     // саб-сервер на телефоне
            if (isOurs(url)) {
                val path = req.url.path ?: ""
                // книга уже скачана в телефон — открываем свою читалку: работает без связи, громкость листает
                Regex("^/modules/library/read/([0-9a-f]{8,40})$").find(path)?.let { m ->
                    val bid = m.groupValues[1]
                    if (Library.isLocal(this@MainActivity, bid)) {
                        startActivity(Intent(this@MainActivity, ReaderActivity::class.java).putExtra("id", bid))
                        return true
                    }
                }
                if (path.startsWith("/auth/login") || path.startsWith("/auth/register")) {
                    login(req.url.getQueryParameter("next") ?: "/")      // сессия истекла — входим токеном заново
                    return true
                }
                return false
            }
            if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("intent:") ||
                url.startsWith("mailto:") || url.startsWith("tel:") || url.startsWith("tg:")) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                return true
            }
            return false
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            bar.visibility = View.VISIBLE
            highlight(url)
            if (pageImmersive) { pageImmersive = false; applyImmersive() }  // новая страница — панель снова нужна
            if (requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED      // ориентацию фиксирует только консоль ВМ
            padToJs = false
        }

        override fun onPageFinished(view: WebView, url: String?) {
            bar.visibility = View.GONE
            highlight(url)
            if (url != null && isOurs(url)) {
                hasRemoteContent = true
                returnAfterReconnect = false
            }
            CookieManager.getInstance().flush()
        }

        override fun onReceivedError(view: WebView, req: WebResourceRequest, error: WebResourceError) {
            if (!req.isForMainFrame || !isOurs(req.url.toString())) return
            val networkFailure = error.errorCode in setOf(
                android.webkit.WebViewClient.ERROR_HOST_LOOKUP,
                android.webkit.WebViewClient.ERROR_CONNECT,
                android.webkit.WebViewClient.ERROR_TIMEOUT,
                android.webkit.WebViewClient.ERROR_IO,
                android.webkit.WebViewClient.ERROR_FAILED_SSL_HANDSHAKE,
                android.webkit.WebViewClient.ERROR_UNKNOWN
            )
            if (networkFailure) offline(error.description?.toString() ?: "Сервер временно недоступен")
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            // Доверяем только закреплённому сертификату своего сервера. При первой привязке — TOFU.
            if (ServerTrust.trustWebViewCertificate(this@MainActivity, error.url, error.certificate)) handler.proceed()
            else {
                handler.cancel()
                ConnectionManager.mainFrameFailed(this@MainActivity, "Сертификат сервера изменился или не подтверждён")
            }
        }
    }

    /** Экран «без связи» с данными на телефоне — можно открыть и при живой связи из меню «Ещё». */
    /** Саб-сервер включён — офлайн-режим это полноценное приложение на телефоне с данными и своими модулями. */
    private fun subOffline(): Boolean {
        if (!Prefs(this).subEnabled) return false
        LocalServer.start(this)
        loggedIn = false
        web.loadUrl(LocalServer.url(this) + "/app/index.html")
        return true
    }

    fun showOffline() {
        returnAfterReconnect = false
        if (subOffline()) return
        loggedIn = false
        web.loadUrl("file:///android_asset/offline.html#manual")
        PocketExecutors.execute("offline-cache-refresh") {
            runCatching { OfflineData.maybeFetch(applicationContext, 60_000L) }
            main.post { if (!isFinishing) web.evaluateJavascript("window.onBundle && onBundle()", null) }
        }
    }

    private fun offline(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastError < 1200) return
        lastError = now
        returnAfterReconnect = true
        ConnectionManager.mainFrameFailed(this, reason)
        // Уже открытая страница остаётся на экране. Локальный экран нужен только при первом неудачном входе.
        if (!hasRemoteContent && !(web.url ?: "").startsWith("file:///android_asset/")) {
            loggedIn = false
            if (!subOffline()) web.loadUrl("file:///android_asset/offline.html#connection")
            else LocalServer.start(this)
        }
    }

    inner class Chrome : WebChromeClient() {
        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity)
                .setMessage(message ?: "Подтвердить действие?")
                .setPositiveButton("Продолжить") { _, _ -> result.confirm() }
                .setNegativeButton("Отмена") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }
                .show()
            return true
        }

        // Без этой пары WebView считает, что приложение не умеет полный экран: requestFullscreen() на странице не срабатывает.
        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fsView != null) { callback.onCustomViewHidden(); return }
            fsView = view
            fsCallback = callback
            view.setBackgroundColor(Color.BLACK)
            (window.decorView as ViewGroup).addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            applyImmersive()
        }

        override fun onHideCustomView() = removeFullscreenView()

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            bar.progress = newProgress
            bar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
        }

        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
            fileCb?.onReceiveValue(null)
            fileCb = cb
            val i = try { params.createIntent().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) }
            catch (e: Exception) { Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE) }
            return try { startActivityForResult(i, RC_FILE); true } catch (e: Exception) { fileCb = null; false }
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
            val ok = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!ok) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), RC_PERM)
            callback.invoke(origin, ok, false)
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            main.post {
                val wantsMic = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (!isOurs(request.origin.toString())) { request.deny(); return@post }
                if (wantsMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    pendingPermission = request
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), RC_MIC)
                } else request.grant(request.resources)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == RC_FILE) {
            val res: Array<Uri>? = if (resultCode != RESULT_OK || data == null) null else {
                val list = ArrayList<Uri>()
                data.clipData?.let { c -> for (i in 0 until c.itemCount) list.add(c.getItemAt(i).uri) }
                data.data?.let { if (it !in list) list.add(it) }
                list.toTypedArray()
            }
            fileCb?.onReceiveValue(res)
            fileCb = null
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RC_MIC) {
            val r = pendingPermission ?: return
            pendingPermission = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) r.grant(r.resources) else r.deny()
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), RC_PERM)
    }

    /** Скачивание из SWDS (кнопки «Скачать» в модулях) → Загрузки/SWDS. */
    private fun download(url: String, ua: String?, cd: String?, mime: String?, len: Long) {
        val name = URLUtil.guessFileName(url, cd, mime)
        Events.toast(this, "⬇ $name")
        val app = applicationContext
        PocketExecutors.execute("download-$name") {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000; conn.readTimeout = 300000; conn.useCaches = false
                CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
                if (isOurs(url)) {
                    conn.setRequestProperty("Authorization", "Bearer " + Prefs(app).token)
                    if (conn is javax.net.ssl.HttpsURLConnection) ServerTrust.configure(app, url, conn, allowFirstUse = true)
                }
                ua?.let { conn.setRequestProperty("User-Agent", it) }
                val code = conn.responseCode
                if (code >= 400) throw ApiException("Ошибка $code", code)
                if (isOurs(url)) ServerTrust.pinIfMissing(app, url, conn)
                val type = mime ?: conn.contentType ?: Files.mimeOf(name)
                val uri = conn.inputStream.use { Files.saveToDownloads(app, name, type, it, if (len > 0) len else conn.contentLengthLong) { d, t ->
                    Notifier.progress(app, Notifier.ID_DOWNLOAD, "⬇ $name", Files.human(d) + " из " + Files.human(t), d, t)
                } }
                Notifier.cancel(app, Notifier.ID_DOWNLOAD)
                val pi = PendingIntent.getActivity(app, 4100, Files.viewIntent(uri, type),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                Notifier.simple(app, 4100 + (name.hashCode() and 0xFFF), "📥 Скачано", "$name → Загрузки/SWDS", Notifier.CH_FILES, pi)
            } catch (e: Exception) {
                Notifier.cancel(app, Notifier.ID_DOWNLOAD)
                Events.toast(app, "⚠ Не скачалось: ${e.message}")
            } finally { runCatching { conn?.disconnect() } }
        }
    }

    private fun dashboardJson(): org.json.JSONObject {
        val p = Prefs(this)
        val today = runCatching { org.json.JSONObject(p.todayCache) }.getOrDefault(org.json.JSONObject())
        val catalog = org.json.JSONArray()
        // Каталог повторяет существующие серверные маршруты из меню «Ещё».
        // Локальные экраны (#library, #passwords и т. п.) остаются в самом приложении.
        val modules = listOf(
            Triple("🎛", "Пульт ПК", "/modules/mobile/remote"),
            Triple("🖥", "Устройства", "/modules/remote_control/window"),
            Triple("💻", "Виртуальные машины", "/modules/virtualization/pocket"),
            Triple("📲", "Уведомления телефона", "/modules/mobile/window#feed"),
            Triple("📱", "Общая папка", "/modules/mobile/window"),
            Triple("🎮", "Игры SWDS", "/modules/games/window"),
            Triple("▶️", "Ролики и каналы", "/modules/media_manager/window#/tube"),
            Triple("✉️", "Почта", "/modules/mail/window"),
            Triple("🛒", "Покупки", "/modules/shopping/window"),
            Triple("🏠", "Умный дом", "/modules/smart_home/window"),
            Triple("⌚", "Браслет", "/modules/bracelet/window"),
            Triple("✅", "Задачи", "/modules/tasks/window"),
            Triple("📝", "Заметки", "/modules/notes_manager/window"),
            Triple("📅", "Календарь", "/modules/calendar/window"),
            Triple("💳", "Кошелёк", "/modules/wallet/window"),
            Triple("🌦", "Погода", "/modules/weather/window"),
            Triple("🗺", "Геолокация", "/modules/geolocation/window"),
            Triple("🛣", "Передвижения", "/modules/travels/window"),
            Triple("🔔", "Уведомления", "/modules/notifications/window"),
            Triple("⚡", "Команды", "/ui/commands"),
            Triple("🤖", "Автоматизации", "/ui/scheduler"),
            Triple("🧱", "Виджеты", "/modules/desktop_widgets/window"),
            Triple("🎨", "Темы", "/modules/theme_manager/window"),
            Triple("💽", "Хранилище", "/ui/storage"),
            Triple("🧩", "Все модули", "/ui/modules")
        )
        modules.forEach { (icon, title, path) -> catalog.put(org.json.JSONObject().put("icon", icon).put("title", title).put("path", path)) }
        return org.json.JSONObject()
            .put("css", Theme.cssVars(this))
            .put("server_name", p.serverName).put("server", p.activeServer)
            .put("device_name", p.deviceName).put("version", BuildConfig.VERSION_NAME)
            .put("connection", ConnectionManager.snapshot().json())
            .put("today", today).put("quick", p.quickCache())
            .put("catalog", catalog).put("favorites", org.json.JSONArray(p.favoriteModules))
            .put("recent", org.json.JSONArray(p.recentModules))
            .put("activity", ActivityLog.list(this, 8))
            .put("pending", OfflineQueue.count(this)).put("feed_pending", FeedStore.pendingCount(this))
            .put("geo_pending", OfflineQueue.geoCount(this)).put("sync_rules", p.syncRules.length())
            .put("sub_enabled", p.subEnabled).put("last_stream_ok", p.lastStreamOk)
    }

    /** window.SWDSPocket — для страниц SWDS и offline.html. */
    inner class PageBridge {
        @JavascriptInterface fun isApp(): Boolean = true
        @JavascriptInterface fun dashboard(): String = dashboardJson().toString()
        @JavascriptInterface fun connection(): String = ConnectionManager.snapshot().json().toString()
        @JavascriptInterface fun retryConnection() = ConnectionManager.retryNow()
        @JavascriptInterface fun openModule(path: String) = main.post {
            if (path.startsWith("/") && !path.startsWith("//")) open(path)
        }
        @JavascriptInterface fun openServerHome() = main.post { openServer("/") }
        @JavascriptInterface fun openActivity() = main.post { showActivityPage() }
        @JavascriptInterface fun openPc() = main.post { showPcPage() }
        @JavascriptInterface fun openHome() = main.post { showHomeDashboard() }
        @JavascriptInterface fun toggleFavorite(path: String): Boolean {
            if (!path.startsWith("/") || path.startsWith("//")) return false
            val p = Prefs(this@MainActivity)
            val next = p.favoriteModules.toMutableList()
            if (path in next) next.remove(path) else if (next.size < 24) next.add(path) else return false
            p.favoriteModules = next
            return true
        }
        @JavascriptInterface fun activity(): String = ActivityLog.list(this@MainActivity, 120).toString()
        @JavascriptInterface fun clearActivity() = ActivityLog.clear(this@MainActivity)
        @JavascriptInterface fun transfers(): String {
            val p = Prefs(this@MainActivity)
            val queue = org.json.JSONArray()
            OfflineQueue.items(this@MainActivity).takeLast(100).asReversed().forEach { item ->
                queue.put(org.json.JSONObject().put("type", item.optString("type"))
                    .put("title", item.optString("title", "Операция без названия").take(120))
                    .put("queued", item.optLong("queued", 0)))
            }
            val rules = org.json.JSONArray()
            for (i in 0 until p.syncRules.length()) {
                val r = p.syncRules.optJSONObject(i) ?: continue
                rules.put(org.json.JSONObject().put("id", r.optString("id"))
                    .put("name", r.optString("name", "Папка"))
                    .put("enabled", r.optBoolean("enabled", true))
                    .put("mode", r.optString("mode", FolderSync.UPLOAD))
                    .put("last_sync", r.optLong("last_sync", 0)))
            }
            return org.json.JSONObject().put("queue", queue).put("pending", OfflineQueue.count(this@MainActivity))
                .put("feed", FeedStore.pendingCount(this@MainActivity)).put("geo", OfflineQueue.geoCount(this@MainActivity))
                .put("rules", rules).put("sub_enabled", p.subEnabled).put("last_stream_ok", p.lastStreamOk).toString()
        }
        @JavascriptInterface fun flushTransfers() = SyncWorker.now(this@MainActivity, "all", manual = true)
        @JavascriptInterface fun openServerFiles() = main.post { openServer("/modules/mobile/window#files") }
        @JavascriptInterface fun syncNow(what: String) = SyncWorker.now(this@MainActivity, what.ifEmpty { "all" }, manual = true)
        @JavascriptInterface fun performQuick(index: Int) = main.post {
            val q = Prefs(this@MainActivity).quickCache().optJSONObject(index) ?: return@post
            val action = if (q.optString("input").isNotEmpty()) JSONObject().put("input", JSONObject()
                .put("command", q.optString("command")).put("arg", q.optString("input"))
                .put("args", q.optJSONObject("args") ?: JSONObject()).put("placeholder", q.optString("placeholder"))
                .put("title", q.optString("title")))
            else JSONObject().put("command", q.optString("command")).put("args", q.optJSONObject("args") ?: JSONObject())
            Actions.perform(this@MainActivity, action)
        }
        @JavascriptInterface fun refreshDashboard() {
            PocketExecutors.execute("dashboard-refresh") {
                runCatching { Bridge.hello(applicationContext) }
                runCatching {
                    val today = Api.get(applicationContext, "/modules/mobile/api/widget/today", 20000)
                    Prefs(applicationContext).todayCache = today.put("fetched", System.currentTimeMillis()).toString()
                }
                val data = org.json.JSONObject.quote(dashboardJson().toString())
                main.post {
                    if (!isFinishing && (web.url ?: "").endsWith("home.html"))
                        web.evaluateJavascript("window.SWDSHome && window.SWDSHome.render(JSON.parse($data))", null)
                }
            }
        }
        @JavascriptInterface fun mediaSave(json: String) = MediaOffline.save(this@MainActivity, json)
        @JavascriptInterface fun mediaAutoSave(json: String) { if (Prefs(this@MainActivity).mediaAutoCache) MediaOffline.save(this@MainActivity, json, auto = true) }
        @JavascriptInterface fun mediaCached(): String = MediaOffline.cachedIds(this@MainActivity)
        @JavascriptInterface fun mediaRemove(id: Long) = MediaOffline.remove(this@MainActivity, id)
        @JavascriptInterface fun openOffline() = main.post { showOffline() }
        @JavascriptInterface fun openOnline() = main.post { openServer("/") }
        @JavascriptInterface fun version(): String = BuildConfig.VERSION_NAME
        @JavascriptInterface fun openSettings() = main.post { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        @JavascriptInterface fun openSettingsSection(section: String) = main.post {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java).putExtra("section", section))
        }
        @JavascriptInterface fun sendFiles() = main.post {
            startActivity(Intent(this@MainActivity, ShareActivity::class.java).setAction(ShareActivity.A_PICK))
        }
        @JavascriptInterface fun retry() = main.post {
            returnAfterReconnect = true
            ConnectionManager.retryNow()
            loggedIn = false
            openServer(lastRemotePath)
        }
        /** Офлайн-экран и страницы SWDS: открыть книги, скачанные в телефон. */
        @JavascriptInterface fun openLibrary() = main.post { startActivity(Intent(this@MainActivity, LibraryActivity::class.java)) }
        @JavascriptInterface fun toast(text: String) = Events.toast(this@MainActivity, text)
        @JavascriptInterface fun deviceId(): String = Prefs(this@MainActivity).deviceId
        @JavascriptInterface fun server(): String = base()
        /** swds_now_playing.js: что играет в плеере SWDS на этой странице → медиа-уведомление. */
        @JavascriptInterface fun media(json: String) = MediaHub.onLocal(this@MainActivity, json)
        /** Плеер медиатеки открыт или закрыт: на это время страница занимает весь экран, без нижней панели. */
        /** Страница «Устройства»: разрешить подключиться к этому телефону. */
        @JavascriptInterface fun remoteShare() = main.post { startActivity(RemoteHostActivity.intent(this@MainActivity)) }

        @JavascriptInterface fun immersive(on: Boolean) = main.post { pageImmersive = on; applyImmersive() }
        /** Консоль ВМ: зафиксировать ориентацию экрана — landscape | portrait | auto. */
        @JavascriptInterface fun orientation(mode: String) = main.post {
            requestedOrientation = when (mode) {
                "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        /** Игровой режим консоли ВМ: кнопки и стики геймпада — странице (а «B» не работает как «Назад»). */
        @JavascriptInterface fun gamepad(on: Boolean) = main.post { padToJs = on }
        /** offline.html: последняя сводка «Сегодня» и очередь. */
        @JavascriptInterface fun cache(): String = org.json.JSONObject()
            .put("today", runCatching { org.json.JSONObject(Prefs(this@MainActivity).todayCache) }.getOrNull() ?: org.json.JSONObject.NULL)
            .put("queue", OfflineQueue.count(this@MainActivity))
            .put("feed", FeedStore.pendingCount(this@MainActivity)).toString()
        @JavascriptInterface fun assistant() = main.post { startActivity(Intent(this@MainActivity, AssistActivity::class.java)) }
        @JavascriptInterface fun openSync() = main.post { startActivity(Intent(this@MainActivity, SettingsActivity::class.java).putExtra("section", "sync")) }
        @JavascriptInterface fun deviceName(): String = Prefs(this@MainActivity).deviceName

        // ── офлайн-экран: снимок данных и правки без связи ──
        @JavascriptInterface fun bundle(): String = OfflineData.read(this@MainActivity)
        @JavascriptInterface fun saveBundle(json: String) = OfflineData.save(this@MainActivity, json)
        @JavascriptInterface fun health(): String = Prefs(this@MainActivity).healthToday
        @JavascriptInterface fun queued(): Int = OfflineQueue.count(this@MainActivity)
        /** Команда из офлайн-экрана: в очередь (client_id защищает от дублей), отправка — как только будет связь. */
        @JavascriptInterface fun exec(command: String, argsJson: String, title: String, clientId: String): Boolean {
            val args = runCatching { org.json.JSONObject(argsJson) }.getOrNull() ?: return false
            OfflineQueue.addExec(this@MainActivity, command, args, title, clientId)
            return true
        }
        @JavascriptInterface fun refreshBundle() {
            val app = applicationContext
            PocketExecutors.execute("bundle-refresh") {
                val ok = runCatching { OfflineQueue.flush(app); OfflineData.fetch(app) }.getOrDefault(false)
                main.post { if (!isFinishing) web.evaluateJavascript("window.onBundle && onBundle($ok)", null) }
            }
        }
        @JavascriptInterface fun syncHealth() = SyncWorker.now(this@MainActivity, "health", manual = true)
        @JavascriptInterface fun openPath(path: String) = main.post { loggedIn = false; open(path) }

        // ── модуль «Игры»: этот телефон как устройство с играми ──
        /** Id телефона для «Игр» (пусто, пока «Игры телефона» выключены) — страница покажет ▶ у игр, установленных здесь. */
        @JavascriptInterface fun gamesDeviceId(): String = Prefs(this@MainActivity).let { if (it.gamesEnabled) it.deviceId else "" }
        @JavascriptInterface fun launchApp(pkg: String): Boolean = PhoneGames.launch(this@MainActivity, pkg)
        // ── страницы SWDS могут открыть экраны приложения ──
        @JavascriptInterface fun openPasswords() = main.post { startActivity(Intent(this@MainActivity, PassActivity::class.java)) }
        @JavascriptInterface fun openPlaces() = main.post { startActivity(Intent(this@MainActivity, PlacesActivity::class.java)) }
        @JavascriptInterface fun openPhoneGames() = main.post { startActivity(Intent(this@MainActivity, GamesActivity::class.java)) }
    }

    companion object {
        /** Кнопки геймпада Android → номера кнопок стандартного Gamepad API браузера. */
        private val PAD_KEYS = mapOf(
            KeyEvent.KEYCODE_BUTTON_A to 0, KeyEvent.KEYCODE_BUTTON_B to 1, KeyEvent.KEYCODE_BUTTON_X to 2, KeyEvent.KEYCODE_BUTTON_Y to 3,
            KeyEvent.KEYCODE_BUTTON_L1 to 4, KeyEvent.KEYCODE_BUTTON_R1 to 5, KeyEvent.KEYCODE_BUTTON_L2 to 6, KeyEvent.KEYCODE_BUTTON_R2 to 7,
            KeyEvent.KEYCODE_BUTTON_SELECT to 8, KeyEvent.KEYCODE_BUTTON_START to 9, KeyEvent.KEYCODE_BUTTON_THUMBL to 10,
            KeyEvent.KEYCODE_BUTTON_THUMBR to 11, KeyEvent.KEYCODE_DPAD_UP to 12, KeyEvent.KEYCODE_DPAD_DOWN to 13,
            KeyEvent.KEYCODE_DPAD_LEFT to 14, KeyEvent.KEYCODE_DPAD_RIGHT to 15, KeyEvent.KEYCODE_BUTTON_MODE to 16)

        @Volatile var visible = false
        @Volatile var current: java.lang.ref.WeakReference<MainActivity>? = null

        /** Выполнить JS на открытой странице SWDS (управление плеером из медиа-уведомления). */
        fun runJs(code: String) {
            val a = current?.get() ?: return
            a.main.post { if (!a.isFinishing) a.web.evaluateJavascript(code, null) }
        }
        /** Запуск с сервера: очередь — в плеер SWDS на странице, а если страница не наша — отдельная страница плеера. */
        fun playQueue(e: org.json.JSONObject) {
            val a = current?.get() ?: return
            val js = "(function(){var g=window.GlobalMediaPlayer;if(!g)return false;g.playQueue(" + e.optJSONArray("items") +
                "," + e.optInt("index", 0) + ",{repeat:" + org.json.JSONObject.quote(e.optString("repeat", "off")) + "});return true})()"
            a.main.post {
                if (a.isFinishing) return@post
                a.web.evaluateJavascript(js) { r -> if (r != "true") a.open(e.optString("page")) }
            }
        }
        /** «Назад» при открытом плеере: страница может быть и во фрейме хоста (swds_host.js). */
        private const val JS_PLAYER_BACK = """(function(){var n='swds:pocket-back';window.dispatchEvent(new Event(n));
            var f=document.getElementById('swds-frame');try{if(f&&f.contentWindow)f.contentWindow.dispatchEvent(new Event(n))}catch(e){}})()"""
        const val RC_FILE = 31
        const val RC_PERM = 32
        const val RC_MIC = 33

        @Suppress("unused")
        fun finishAll(a: Activity) = a.finishAffinity()
    }
}
