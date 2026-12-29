package io.github.muserooms.ha

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.muserooms.R
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.ScreenStage
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Local Home Assistant layer drawn over MuseRooms' own screen:
 * a small "Home control" pill in the lower-right corner, an optional one-line status chip beside it,
 * and a full-screen HA panel (status bar, buttons from files/ha/dashboard.json, back to standby,
 * 60 s idle auto-close). Everything of MuseRooms underneath is left as it was.
 */
class HaOverlay(private val activity: Activity) {
    private val config = HaConfig(activity)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var voice: HaVoice? = null
    private var resumed = false
    private var polling = false
    private var statusInFlight = false
    /** Set by MainActivity while its settings or PIN pad covers the screen. */
    @Volatile var covered = false

    private var dashboard = HaDashboardConfig.EMPTY
    private var dashboardStamp = Long.MIN_VALUE
    /** Last known states by entity id, for button highlighting and toggle speech. */
    private var lastStates: Map<String, HaEntity> = emptyMap()
    private val flashing = HashSet<TextView>()

    private val root = FrameLayout(activity)
    private val corner = LinearLayout(activity)
    private val chip = TextView(activity)
    private val pill = TextView(activity)
    private val panel = object : FrameLayout(activity) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) armAutoClose()
            return super.dispatchTouchEvent(ev)
        }
    }
    private val statusBar = TextView(activity)
    private lateinit var grid: LinearLayout
    private val buttons = mutableListOf<TextView>()

    private val autoClose = Runnable { closePanel() }
    private val pollTick = object : Runnable {
        override fun run() {
            reloadDashboardIfChanged()
            refreshStatus()
            scheduleNextPoll()
        }
    }

    /** Next poll after the normal interval (or 5 min fallback in realtime mode), or sooner with exponential backoff while HA is unreachable. */
    private fun scheduleNextPoll(): Long {
        main.removeCallbacks(pollTick)
        val baseDelayMs = backoff.nextDelayMs()
        val delayMs = if (backoff.reconnecting) {
            baseDelayMs
        } else {
            HaRealtimePolicy.pollIntervalMs(realtimeConnected, baseDelayMs)
        }
        if (polling) main.postDelayed(pollTick, delayMs)
        return delayMs
    }

    private val countdownTick = object : Runnable {
        override fun run() {
            if (!panelOpen || lastErrorText.isEmpty() || !lastErrorTransient) return
            updateDisconnectDisplay()
            main.postDelayed(this, 1000L)
        }
    }
    private val stageTick = object : Runnable {
        override fun run() {
            updateCornerVisibility()
            main.postDelayed(this, 1000)
        }
    }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.post { backoff.reset(); onConfigChanged() }
    }
    private val reloadListener: () -> Unit = { main.post { reloadDashboard(force = true) } }
    private val alerts = HaApplianceAlertTracker()
    private val backoff = HaReconnectBackoff(baseMs = POLL_MS, maxMs = POLL_MS)
    private var wsClient: HaWsClient? = null
    private var realtimeConnected = false
    private val wsBackoff = HaReconnectBackoff()
    private val wsReconnectTick = Runnable {
        if (resumed && polling) startRealtime()
    }
    private var lastSuccessAtMs = 0L
    private var lastCacheSavedAtMs = 0L
    private var cachedSavedAtMs = 0L
    private var showingCached = false
    private var cacheLoadInFlight = false
    private var lastGuardRunAtMs = 0L
    private var nextRetryAtMs = 0L
    private var lastErrorText = ""
    private var lastErrorTransient = false
    private var guardInFlight = false
    private var shiftStep = 0
    private var lastShiftMinute = -1L
    private var lastAppliedBrightness: Float = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var wizardOffered = false

    init {
        dashboard = HaDashboardConfig.load(activity)
        dashboardStamp = stamp()
        buildCorner()
        buildPanel()
        root.addView(corner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(10); bottomMargin = dp(8)
        })
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        content.addView(root, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        config.registerListener(prefsListener)
        HaDashboardReload.register(reloadListener)
        if (dashboard.offlineCache) {
            loadCacheIfEmpty()
        } else {
            deleteCacheAsync()
        }
        onConfigChanged()
    }

    // ---- lifecycle (called by MainActivity) ----

    fun onResume() {
        resumed = true
        reloadDashboardIfChanged(force = HaDashboardReload.consumePending())
        if (dashboard.offlineCache && lastStates.isEmpty()) {
            loadCacheIfEmpty()
        }
        main.removeCallbacks(stageTick)
        main.post(stageTick)
        updatePolling()
        applyBurnInShift()
    }

    fun onPause() {
        resumed = false
        main.removeCallbacks(stageTick)
        stopPolling()
    }

    fun onDestroy() {
        stopRealtime()
        config.unregisterListener(prefsListener)
        HaDashboardReload.unregister(reloadListener)
        main.removeCallbacksAndMessages(null)
        voice?.shutdown()
        voice = null
        io.shutdownNow()
    }

    /** Back closes the HA panel first. Returns true when it did. */
    fun onBack(): Boolean {
        if (!panelOpen) return false
        closePanel()
        return true
    }

    val panelOpen: Boolean get() = panel.visibility == View.VISIBLE

    // ---- dashboard config ----

    private fun stamp(): Long {
        val f = HaDashboardConfig.file(activity)
        return if (f.isFile) f.lastModified() xor (f.length() shl 20) else -1L
    }

    private fun reloadDashboardIfChanged(force: Boolean = false) {
        if (force || stamp() != dashboardStamp) reloadDashboard(force = true)
    }

    private fun reloadDashboard(force: Boolean) {
        val s = stamp()
        if (!force && s == dashboardStamp) return
        dashboardStamp = s
        val before = dashboard
        dashboard = HaDashboardConfig.load(activity)
        if (dashboard.appliances != before.appliances) alerts.reset()
        if (!dashboard.offlineCache) {
            deleteCacheAsync()
        } else if (lastStates.isEmpty()) {
            loadCacheIfEmpty()
        }
        HaDashboardReload.consumePending()
        applyBurnInShift()
        buildButtons()
        applyButtonStates()
        updateCornerVisibility()
        if (panelOpen && dashboard.buttons.isEmpty()) statusBar.text = activity.getString(R.string.ha_no_buttons)
        wsBackoff.reset()
        stopRealtime()
        if (resumed && config.hasToken) {
            startRealtime()
        }
        if (config.hasToken) refreshStatus()
    }

    // ---- views ----

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()

    private fun rounded(color: Int, radiusDp: Float, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * activity.resources.displayMetrics.density
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun text(value: String, sizeSp: Float, bold: Boolean = false) = TextView(activity).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(Color.WHITE)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    private fun buildCorner() {
        corner.orientation = LinearLayout.HORIZONTAL
        corner.gravity = Gravity.CENTER_VERTICAL
        chip.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFE6ECFF.toInt())
            setPadding(dp(10), 0, dp(10), 0)
            background = rounded(0x9910172E.toInt(), 14f)
            maxLines = 1
            maxWidth = dp(520)
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        pill.apply {
            text = "⌂ " + activity.getString(R.string.ha_panel_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(0xB31E2A4A.toInt(), 16f, 0x55FFFFFF)
            contentDescription = activity.getString(R.string.ha_panel_title)
            setOnClickListener { openPanel() }
        }
        corner.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, dp(28)).apply { marginEnd = dp(6) })
        corner.addView(pill, LinearLayout.LayoutParams(WRAP_CONTENT, dp(32)))
    }

    private fun buildPanel() {
        panel.setBackgroundColor(0xFF0E1428.toInt())
        panel.visibility = View.GONE
        panel.isClickable = true
        panel.isFocusable = true

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(10))
        }
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(activity.getString(R.string.ha_panel_title), 18f, true), LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginEnd = dp(12) })
        statusBar.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        top.addView(statusBar, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        val back = text(activity.getString(R.string.ha_back_to_standby), 15f, true).apply {
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(0x1FFFFFFF, 18f, 0x33FFFFFF)
            setOnClickListener { closePanel() }
        }
        top.addView(back, LinearLayout.LayoutParams(WRAP_CONTENT, dp(36)).apply { marginStart = dp(10) })
        column.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))

        grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })
        panel.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        buildButtons()
    }

    /** Lays the configured buttons out: 1 column for up to 3 buttons, 2 up to 8, otherwise 3. */
    private fun buildButtons() {
        grid.removeAllViews()
        buttons.clear()
        flashing.clear()
        val list = dashboard.buttons
        if (list.isEmpty()) {
            grid.addView(text(activity.getString(R.string.ha_no_buttons), 16f).apply { setTextColor(0xFFB4C1DF.toInt()) },
                LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            return
        }
        val cols = when {
            list.size <= 3 -> 1
            list.size <= 8 -> 2
            else -> 3
        }
        val rows = (list.size + cols - 1) / cols
        val size = if (rows <= 3) 22f else 18f
        for (r in 0 until rows) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until cols) {
                val i = r * cols + c
                val lp = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                    if (c > 0) marginStart = dp(6)
                    if (c < cols - 1) marginEnd = dp(6)
                }
                if (i >= list.size) {
                    row.addView(View(activity), lp)
                    continue
                }
                val b = list[i]
                val btn = text(b.label, size, true).apply {
                    background = rounded(COLOR_IDLE, 14f, 0x33FFFFFF)
                    setOnClickListener { onButtonClick(this, b) }
                    setOnLongClickListener {
                        showButtonDetails(b)
                        true
                    }
                }
                buttons += btn
                row.addView(btn, lp)
            }
            grid.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(5) })
        }
    }

    /** Highlights buttons whose tracked entity is active (see [HaButtonState.isActive]). */
    private fun applyButtonStates() {
        dashboard.buttons.forEachIndexed { i, b ->
            val btn = buttons.getOrNull(i) ?: return@forEachIndexed
            if (btn in flashing) return@forEachIndexed
            val active = HaButtonState.isActive(b, lastStates)
            btn.background = if (active) rounded(COLOR_ACTIVE, 14f, COLOR_ACTIVE_STROKE) else rounded(COLOR_IDLE, 14f, 0x33FFFFFF)
        }
    }

    // ---- behaviour ----

    private fun onConfigChanged() {
        wsBackoff.reset()
        stopRealtime()
        if (!config.hasToken) {
            chip.visibility = View.GONE
            chip.text = ""
        } else if (resumed) {
            refreshStatus()
        }
        if (panelOpen) refreshStatus()
        updatePolling()
    }

    private fun applyNightMode(): HaNightState {
        val now = java.time.LocalTime.now()
        val resolved = HaNightMode.resolve(dashboard.nightMode, dashboard.quietHours, now.hour * 60 + now.minute)
        val effective = if (panelOpen) {
            HaNightState(active = false, stripAlpha = 1f, stripVisible = true, windowBrightness = null)
        } else {
            resolved
        }
        if (corner.alpha != effective.stripAlpha) {
            corner.alpha = effective.stripAlpha
        }
        val targetBrightness = if (effective.active && effective.windowBrightness != null) {
            effective.windowBrightness
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        applyWindowBrightness(targetBrightness)
        return effective
    }

    private fun applyWindowBrightness(target: Float) {
        if (target == lastAppliedBrightness) return
        lastAppliedBrightness = target
        val win = activity.window ?: return
        val lp = win.attributes
        if (lp.screenBrightness != target) {
            lp.screenBrightness = target
            win.attributes = lp
        }
    }

    private fun updateCornerVisibility() {
        val st = runCatching { MuseRoomsRuntime.state.value }.getOrNull()
        val standby = st == null || st.effectiveStage == ScreenStage.STANDBY
        val night = applyNightMode()
        corner.visibility = if (standby && !panelOpen && !covered && night.stripVisible) View.VISIBLE else View.GONE
    }

    fun openPanel() {
        reloadDashboardIfChanged(force = HaDashboardReload.consumePending())
        panel.visibility = View.VISIBLE
        panel.bringToFront()
        corner.visibility = View.GONE
        applyNightMode()
        dashboard.buttons.forEachIndexed { i, b -> buttons.getOrNull(i)?.let { it.text = b.label; it.alpha = 1f; it.isEnabled = true } }
        statusBar.text = when {
            !config.hasToken -> activity.getString(R.string.ha_no_token_hint)
            dashboard.buttons.isEmpty() -> activity.getString(R.string.ha_no_buttons)
            lastErrorText.isNotEmpty() -> buildDisconnectLine()
            showingCached && lastStates.isNotEmpty() -> {
                val refTimeMs = HaRealtimePolicy.cacheReferenceTimeMs(lastSuccessAtMs, cachedSavedAtMs)
                val age = if (refTimeMs > 0L) {
                    HaStateCache.ageLabel(System.currentTimeMillis(), refTimeMs, isZhLocale())
                } else {
                    null
                }
                val cachedLine = HaStatus.line(lastStates.values.toList(), dashboard, HaTexts.sensorOffline(activity))
                val guardLine = formatBatteryGuardStatus(dashboard.batteryGuard, lastStates)
                val baseLine = listOfNotNull(cachedLine.takeIf { it.isNotEmpty() }, guardLine).joinToString(" ｜ ")
                HaLiveLabel.decorate(
                    line = baseLine.ifEmpty { activity.getString(R.string.ha_connected_no_status) },
                    live = false,
                    cachedAge = age,
                    livePrefix = activity.getString(R.string.ha_realtime_live),
                    cachePrefixFormat = activity.getString(R.string.ha_offline_cache_prefix),
                )
            }
            else -> activity.getString(R.string.ha_loading)
        }
        if (lastErrorText.isNotEmpty() && lastErrorTransient) startCountdown()
        if (!wizardOffered && HaSetupWizard.shouldOffer(config.hasToken, dashboard.buttons.size, config.setupWizardDismissed)) {
            wizardOffered = true
            if (!activity.isFinishing && !activity.isDestroyed) {
                AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.ha_wizard_offer_title)
                    .setMessage(R.string.ha_wizard_offer_message)
                    .setPositiveButton(R.string.ha_wizard_start) { _, _ ->
                        HaSettingsDialogs.startSetupWizard(activity) { reloadDashboard(force = true) }
                    }
                    .setNegativeButton(R.string.ha_wizard_later, null)
                    .show()
            }
        }
        refreshStatus()
        armAutoClose()
        updatePolling()
    }

    fun closePanel() {
        if (!panelOpen) return
        panel.visibility = View.GONE
        main.removeCallbacks(autoClose)
        main.removeCallbacks(countdownTick)
        updateCornerVisibility()
        updatePolling()
    }

    private fun armAutoClose() {
        main.removeCallbacks(autoClose)
        main.postDelayed(autoClose, IDLE_CLOSE_MS)
    }

    private fun updatePolling() {
        val want = resumed && config.hasToken
        if (want) {
            if (!polling) {
                polling = true
                main.removeCallbacks(pollTick)
                main.post(pollTick)
            }
            startRealtime()
        } else {
            if (polling) {
                stopPolling()
            } else {
                stopRealtime()
            }
        }
    }

    private fun stopPolling() {
        polling = false
        main.removeCallbacks(pollTick)
        main.removeCallbacks(countdownTick)
        stopRealtime()
    }

    private fun startRealtime() {
        main.removeCallbacks(wsReconnectTick)
        if (!resumed || !config.hasToken) {
            stopRealtime()
            return
        }
        val baseUrl = config.url
        if (!HaRealtimePolicy.shouldUseRealtime(dashboard.realtime, baseUrl)) {
            stopRealtime()
            return
        }
        if (wsClient != null) return
        val wsUrl = HaWsCodec.wsUrl(baseUrl) ?: return
        val token = config.token
        lateinit var client: HaWsClient
        client = HaWsClient(
            wsUrl = wsUrl,
            token = token,
            listener = object : HaWsClient.Listener {
                override fun onConnected() {
                    main.post {
                        if (activity.isFinishing || activity.isDestroyed || wsClient !== client) return@post
                        realtimeConnected = true
                        HaRealtimeStatus.connected = true
                        wsBackoff.onSuccess()
                        scheduleNextPoll()
                        refreshStatus()
                    }
                }

                override fun onEvent(entity: HaEntity?, entityId: String) {
                    main.post {
                        if (activity.isFinishing || activity.isDestroyed || wsClient !== client) return@post
                        HaRealtimeStatus.connected = true
                        HaRealtimeStatus.lastEventAtMs = System.currentTimeMillis()
                        if (!HaStateMerge.isRelevant(entityId, dashboard)) return@post
                        lastStates = HaStateMerge.apply(lastStates, entityId, entity)
                        onStatesUpdated(fromRealtime = true)
                    }
                }

                override fun onClosed(reason: String) {
                    main.post {
                        if (activity.isFinishing || activity.isDestroyed || wsClient !== client) return@post
                        wsClient = null
                        realtimeConnected = false
                        HaRealtimeStatus.connected = false
                        if (lastStates.isNotEmpty() && lastErrorText.isEmpty()) {
                            val line = HaStatus.line(lastStates.values.toList(), dashboard, HaTexts.sensorOffline(activity))
                            renderStatusDisplay(line, dashboard, cachedAge = null)
                        }
                        scheduleNextPoll()
                        if (HaWsReconnectPolicy.shouldReconnect(reason)) {
                            wsBackoff.onFailure(HaErrorClassifier.isTransient(reason))
                            val delayMs = wsBackoff.nextDelayMs()
                            if (resumed && polling) {
                                main.removeCallbacks(wsReconnectTick)
                                main.postDelayed(wsReconnectTick, delayMs)
                            }
                        }
                    }
                }
            },
        )
        wsClient = client
        client.start()
    }

    private fun stopRealtime() {
        main.removeCallbacks(wsReconnectTick)
        val client = wsClient
        wsClient = null
        realtimeConnected = false
        HaRealtimeStatus.connected = false
        client?.stop()
    }

    private fun refreshStatus(after: (() -> Unit)? = null) {
        if (!config.hasToken || statusInFlight || io.isShutdown) { after?.invoke(); return }
        val base = config.url
        val token = config.token
        val cfg = dashboard
        val offlineLabel = HaTexts.sensorOffline(activity)
        statusInFlight = true
        io.execute {
            val res = HaApi.getStates(base, token)
            val states = if (res.ok) HaApi.parseStates(res.body) else emptyList()
            val line = if (res.ok) HaStatus.line(states, cfg, offlineLabel) else ""
            main.post {
                statusInFlight = false
                if (activity.isFinishing || activity.isDestroyed) {
                    after?.invoke()
                    return@post
                }
                val transient = !res.ok && HaErrorClassifier.isTransient(res.message)
                if (res.ok) backoff.onSuccess() else backoff.onFailure(transient)
                val delayMs = scheduleNextPoll()
                if (!res.ok) {
                    lastErrorText = HaTexts.message(activity, res)
                    lastErrorTransient = transient
                    nextRetryAtMs = if (transient) System.currentTimeMillis() + delayMs else 0L
                    if (panelOpen) {
                        updateDisconnectDisplay()
                        if (transient) startCountdown() else main.removeCallbacks(countdownTick)
                    }
                    if (lastStates.isNotEmpty()) {
                        val refTimeMs = HaRealtimePolicy.cacheReferenceTimeMs(lastSuccessAtMs, cachedSavedAtMs)
                        val age = if (refTimeMs > 0L) {
                            HaStateCache.ageLabel(System.currentTimeMillis(), refTimeMs, isZhLocale())
                        } else {
                            null
                        }
                        val cachedLine = HaStatus.line(lastStates.values.toList(), cfg, offlineLabel)
                        val guardLine = formatBatteryGuardStatus(cfg.batteryGuard, lastStates)
                        val baseLine = listOfNotNull(cachedLine.takeIf { it.isNotEmpty() }, guardLine).joinToString(" ｜ ")
                        val chipText = if (baseLine.isEmpty()) {
                            ""
                        } else {
                            HaLiveLabel.decorate(
                                line = baseLine,
                                live = false,
                                cachedAge = age,
                                livePrefix = activity.getString(R.string.ha_realtime_live),
                                cachePrefixFormat = activity.getString(R.string.ha_offline_cache_prefix),
                            )
                        }
                        chip.text = chipText
                        chip.visibility = if (chipText.isEmpty()) View.GONE else View.VISIBLE
                    } else {
                        chip.visibility = View.GONE
                    }
                    after?.invoke()
                    return@post
                }
                lastStates = states.associateBy { it.entityId }
                onStatesUpdated(fromRealtime = false, precomputedStatusLine = line, cfg = cfg)
                after?.invoke()
            }
        }
    }

    private fun onStatesUpdated(
        fromRealtime: Boolean,
        precomputedStatusLine: String? = null,
        cfg: HaDashboardConfig = dashboard,
    ) {
        val nowMs = System.currentTimeMillis()
        showingCached = false
        lastSuccessAtMs = nowMs
        lastErrorText = ""
        lastErrorTransient = false
        nextRetryAtMs = 0L
        main.removeCallbacks(countdownTick)

        val stateList = lastStates.values.toList()
        val statusLine = precomputedStatusLine ?: HaStatus.line(stateList, cfg, HaTexts.sensorOffline(activity))

        applyButtonStates()
        renderStatusDisplay(statusLine, cfg, cachedAge = null)
        announceFinished(stateList, cfg)
        applyBurnInShift()
        updateCornerVisibility()
        maybeSaveCache(cfg)

        if (cfg.batteryGuard.active && (!fromRealtime || HaGuardThrottle.shouldRun(lastGuardRunAtMs, nowMs))) {
            lastGuardRunAtMs = nowMs
            runBatteryGuard(config.url, config.token, cfg, lastStates)
        }
    }

    private fun renderStatusDisplay(
        statusLine: String,
        cfg: HaDashboardConfig,
        cachedAge: String?,
    ) {
        val guardLine = formatBatteryGuardStatus(cfg.batteryGuard, lastStates)
        val baseLine = listOfNotNull(statusLine.takeIf { it.isNotEmpty() }, guardLine).joinToString(" ｜ ")
        val live = realtimeConnected && cachedAge == null
        val livePrefix = activity.getString(R.string.ha_realtime_live)
        val cachePrefixFormat = activity.getString(R.string.ha_offline_cache_prefix)
        if (panelOpen && dashboard.buttons.isNotEmpty()) {
            val panelBase = baseLine.ifEmpty { activity.getString(R.string.ha_connected_no_status) }
            statusBar.text = HaLiveLabel.decorate(panelBase, live, cachedAge, livePrefix, cachePrefixFormat)
        }
        val chipText = if (baseLine.isEmpty()) {
            ""
        } else {
            HaLiveLabel.decorate(baseLine, live, cachedAge, livePrefix, cachePrefixFormat)
        }
        chip.text = chipText
        chip.visibility = if (chipText.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun loadCacheIfEmpty() {
        if (!dashboard.offlineCache || lastStates.isNotEmpty() || cacheLoadInFlight || io.isShutdown) return
        val cacheFile = File(activity.filesDir, HaStateCache.RELATIVE_PATH)
        val cfg = dashboard
        val offlineLabel = HaTexts.sensorOffline(activity)
        cacheLoadInFlight = true
        io.execute {
            val cached = HaStateCache.load(cacheFile)
            val line = if (cached != null) HaStatus.line(cached.states, cfg, offlineLabel) else ""
            main.post {
                cacheLoadInFlight = false
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (cached == null || cached.states.isEmpty() || lastStates.isNotEmpty() || !dashboard.offlineCache) {
                    return@post
                }
                cachedSavedAtMs = cached.savedAtMs
                showingCached = true
                lastStates = cached.states.associateBy { it.entityId }
                applyButtonStates()
                val age = HaStateCache.ageLabel(System.currentTimeMillis(), cached.savedAtMs, isZhLocale())
                renderStatusDisplay(line, cfg, cachedAge = age)
            }
        }
    }

    private fun maybeSaveCache(cfg: HaDashboardConfig) {
        if (!cfg.offlineCache || lastStates.isEmpty() || io.isShutdown) return
        val now = System.currentTimeMillis()
        if (!HaStateCache.shouldSave(lastCacheSavedAtMs, now)) return
        lastCacheSavedAtMs = now
        val snapshot = lastStates.values.toList()
        val cacheFile = File(activity.filesDir, HaStateCache.RELATIVE_PATH)
        io.execute {
            val ok = HaStateCache.save(cacheFile, snapshot, now)
            if (!ok) {
                Log.w(TAG, "Failed to save HA offline state cache")
            }
        }
    }

    private fun deleteCacheAsync() {
        if (io.isShutdown) return
        val cacheFile = File(activity.filesDir, HaStateCache.RELATIVE_PATH)
        io.execute {
            try {
                if (cacheFile.exists() && !cacheFile.delete()) {
                    Log.w(TAG, "Failed to delete HA offline state cache")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error deleting HA offline state cache: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun startCountdown() {
        main.removeCallbacks(countdownTick)
        main.postDelayed(countdownTick, 1000L)
    }

    private fun buildDisconnectLine(): String {
        val retrySec = if (lastErrorTransient && nextRetryAtMs > 0L) {
            HaReconnectDisplay.remainingSeconds(nextRetryAtMs, System.currentTimeMillis())
        } else null
        val lastHm = HaReconnectDisplay.formatTimeHm(lastSuccessAtMs)
        return HaReconnectDisplay.formatDisconnectStatus(
            errorText = lastErrorText,
            retryInSec = retrySec,
            lastSuccessHm = lastHm,
            retryLabel = { s -> activity.getString(R.string.ha_reconnecting_in, s) },
            lastSuccessLabel = { hm -> activity.getString(R.string.ha_last_updated, hm) },
        )
    }

    private fun updateDisconnectDisplay() {
        if (!panelOpen || lastErrorText.isEmpty()) return
        statusBar.text = buildDisconnectLine()
    }

    private fun formatBatteryGuardStatus(guard: HaBatteryGuardConfig, states: Map<String, HaEntity>): String? {
        val snap = HaBatteryGuard.status(guard, states) ?: return null
        return HaBatteryGuard.formatStatus(
            status = snap,
            batteryLabel = activity.getString(R.string.ha_guard_battery),
            plugOnLabel = activity.getString(R.string.ha_guard_plug_on),
            plugOffLabel = activity.getString(R.string.ha_guard_plug_off),
            plugUnknownLabel = activity.getString(R.string.ha_guard_plug_unknown),
        )
    }

    /** Optional charging protection: switches the configured plug when the battery leaves [low, high]. */
    private fun runBatteryGuard(base: String, token: String, cfg: HaDashboardConfig, states: Map<String, HaEntity>) {
        val guard = cfg.batteryGuard
        if (!guard.active || guardInFlight) return
        val decision = HaBatteryGuard.decide(guard, states)
        val action = HaBatteryGuard.serviceAction(decision) ?: return
        val batteryPct = HaBatteryGuard.percent(states[guard.batteryEntity]?.state)?.roundToInt()
        guardInFlight = true
        io.execute {
            val res = HaApi.callButton(base, token, guard.plugEntity, action)
            main.post {
                guardInFlight = false
                if (res.ok && guard.announce && config.ttsEnabled) {
                    val now = java.time.LocalTime.now()
                    val quiet = HaQuietHours.isQuiet(cfg.quietHours, now.hour * 60 + now.minute)
                    val text = HaBatteryGuard.announcement(decision, batteryPct, quiet, isZhLocale())
                    if (!text.isNullOrBlank()) {
                        val v = voice ?: HaVoice(activity).also { voice = it }
                        v.speak(text)
                    }
                } else if (!res.ok) {
                    Log.w(TAG, "Battery guard ${guard.plugEntity} $action failed: ${res.message} (${res.code})")
                }
            }
        }
    }

    private fun isZhLocale(): Boolean =
        Locale.getDefault().language.equals("zh", ignoreCase = true)

    private fun onButtonClick(btn: TextView, b: HaButton) {
        armAutoClose()
        if (!btn.isEnabled) return
        if (HaButtonState.needsConfirm(b)) {
            AlertDialog.Builder(activity)
                .setTitle(b.label)
                .setMessage(activity.getString(R.string.ha_confirm_run, b.label))
                .setPositiveButton(R.string.ha_confirm_ok) { _, _ -> runButton(btn, b) }
                .setNegativeButton(R.string.ha_cancel, null)
                .show()
        } else {
            runButton(btn, b)
        }
    }

    private fun showButtonDetails(b: HaButton) {
        if (activity.isFinishing || activity.isDestroyed) return
        armAutoClose()
        val details = HaButtonDetails.format(b, lastStates, System.currentTimeMillis(), isZhLocale())
        AlertDialog.Builder(activity)
            .setTitle(b.label)
            .setMessage(details)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.ha_details_refresh) { _, _ -> refreshButtonDetails(b) }
            .setNegativeButton(R.string.ha_details_copy_id) { _, _ -> copyButtonEntityIds(b) }
            .show()
    }

    private fun copyButtonEntityIds(b: HaButton) {
        val text = HaButtonDetails.copyText(b)
        if (text.isEmpty()) return
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("entity_id", text))
            Toast.makeText(activity, R.string.ha_details_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshButtonDetails(b: HaButton) {
        armAutoClose()
        if (!config.hasToken) {
            Toast.makeText(activity, R.string.ha_test_no_token, Toast.LENGTH_SHORT).show()
            return
        }
        val ids = HaButtonDetails.entityIdsFor(b)
        if (ids.isEmpty()) return
        val base = config.url
        val token = config.token
        io.execute {
            val updated = LinkedHashMap<String, HaEntity>()
            var firstError: HaResult? = null
            for (id in ids) {
                val res = HaApi.getEntityState(base, token, id)
                if (res.ok) {
                    HaApi.parseEntity(res.body)?.let { updated[it.entityId] = it }
                } else if (firstError == null) {
                    firstError = res
                }
            }
            main.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (updated.isNotEmpty()) {
                    lastStates = lastStates + updated
                    applyButtonStates()
                }
                if (firstError != null) {
                    Toast.makeText(activity, HaTexts.message(activity, firstError), Toast.LENGTH_LONG).show()
                }
                if (firstError == null || updated.isNotEmpty()) {
                    showButtonDetails(b)
                }
            }
        }
    }

    /** Speaks "[label][finished]" for appliances that just finished (see [HaApplianceAlertTracker]). */
    private fun announceFinished(states: List<HaEntity>, cfg: HaDashboardConfig) {
        val now = java.time.LocalTime.now()
        val said = alerts.onPoll(states, cfg, config.ttsEnabled, now.hour * 60 + now.minute)
        if (said.isEmpty()) return
        val v = voice ?: HaVoice(activity).also { voice = it }
        said.forEachIndexed { i, text ->
            if (i == 0) v.speak(text) else main.postDelayed({ voice?.speak(text) }, 2500L * i)
        }
    }

    /**
     * Burn-in protection: once per minute moves the bottom HA strip through a small cycle of
     * offsets within -3dp..+3dp, slowly. Off (or dashboard burn_in_shift=false) returns it to rest.
     */
    private fun applyBurnInShift() {
        if (!dashboard.burnInShift) {
            if (corner.translationX != 0f || corner.translationY != 0f) {
                corner.animate().translationX(0f).translationY(0f).setDuration(2000).start()
            }
            return
        }
        val minute = System.currentTimeMillis() / 60_000L
        if (minute == lastShiftMinute) return
        lastShiftMinute = minute
        val cycle = listOf(0 to 0, 3 to -2, -3 to 2, 2 to 3, -2 to -3, 3 to 3, -3 to -3)
        val (x, y) = cycle[shiftStep % cycle.size]
        shiftStep++
        corner.animate().translationX(dp(x).toFloat()).translationY(dp(y).toFloat()).setDuration(4000).start()
    }

    private fun runButton(btn: TextView, b: HaButton) {
        armAutoClose()
        if (!btn.isEnabled) return
        if (!config.hasToken) {
            flash(btn, b, "✕ " + activity.getString(R.string.ha_no_token_short), 0xFF5A2330.toInt())
            statusBar.text = activity.getString(R.string.ha_no_token_hint)
            return
        }
        btn.isEnabled = false
        btn.text = b.label + " …"
        val base = config.url
        val token = config.token
        val before = lastStates[b.entityId]?.state
        io.execute {
            val res = HaApi.callButton(base, token, b.entityId, b.action, before)
            main.post {
                btn.isEnabled = true
                if (res.ok) {
                    flash(btn, b, "✓ " + b.label, 0xFF1F5A3A.toInt())
                    if (config.ttsEnabled) speakResult(b, before)
                    if (HaApi.isToggleable(b.entityId)) {
                        main.postDelayed({ if (panelOpen) refreshStatus() }, 700)
                    } else {
                        main.postDelayed({ if (panelOpen) refreshStatus() }, 1500)
                    }
                } else {
                    flash(btn, b, "✕ " + HaTexts.message(activity, res), 0xFF5A2330.toInt())
                }
            }
        }
    }

    /** Says [HaButton.spoken], or [HaButton.spokenOff] when a toggle ended up off / closed. */
    private fun speakResult(b: HaButton, before: String?) {
        val turnedOff = when (b.action) {
            "turn_off", "close", "lock", "return_to_base", "dock", "pause", "stop" -> true
            "turn_on", "open", "unlock", "start" -> false
            else -> HaApi.isToggleable(b.entityId) && HaButtonState.isActiveState(b.entityId, before)
        }
        val said = if (turnedOff && b.spokenOff.isNotBlank()) b.spokenOff else b.spoken
        if (said.isBlank()) return
        val v = voice ?: HaVoice(activity).also { voice = it }
        v.speak(said)
    }

    private fun flash(btn: TextView, b: HaButton, label: String, color: Int) {
        flashing += btn
        btn.text = label
        btn.background = rounded(color, 14f, 0x33FFFFFF)
        main.postDelayed({
            flashing -= btn
            btn.text = b.label
            applyButtonStates()
        }, 1800)
    }

    companion object {
        private const val TAG = "HaOverlay"
        const val IDLE_CLOSE_MS = 60_000L
        const val POLL_MS = 60_000L
        private const val COLOR_IDLE = 0xFF1E2A4A.toInt()
        private const val COLOR_ACTIVE = 0xFF2F6DB5.toInt()
        private const val COLOR_ACTIVE_STROKE = 0xFF9CC7FF.toInt()
    }
}
