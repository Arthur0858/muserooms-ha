package io.github.muserooms.ha

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.muserooms.R
import io.github.muserooms.service.MuseRoomsRuntime
import io.github.muserooms.service.ScreenStage
import java.io.File
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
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
    private var effectiveThemeMode: String = HaTheme.DARK_MODE
    private var palette: HaPalette = HaTheme.DARK
    private var uiContext: Context = activity
    /** Last known states by entity id, for button highlighting and toggle speech. */
    private var lastStates: Map<String, HaEntity> = emptyMap()
    private val flashing = HashSet<TextView>()

    private val root = FrameLayout(activity)
    private val corner = LinearLayout(activity)
    private val chip = TextView(activity)
    private val pill = TextView(activity)
    private val dimScrim = View(activity)
    private val panel = object : FrameLayout(activity) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                lastInteractionMs = System.currentTimeMillis()
                armAutoClose()
            }
            return super.dispatchTouchEvent(ev)
        }
    }
    private var panelContent: LinearLayout? = null
    private val statusBar = TextView(activity)
    private lateinit var reminderCard: LinearLayout
    private lateinit var reminderBody: TextView
    private lateinit var summaryCard: LinearLayout
    private lateinit var summaryBody: TextView
    private lateinit var trendsContainer: LinearLayout
    private lateinit var grid: LinearLayout
    private val buttons = mutableListOf<TextView>()

    private val autoClose = Runnable { closePanel() }
    private val pollTick = object : Runnable {
        override fun run() {
            reloadDashboardIfChanged()
            if (lastStates.isNotEmpty()) {
                checkApplianceReminders(lastStates.values.toList(), dashboard)
            }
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
            val nowMinute = System.currentTimeMillis() / 60_000L
            if (nowMinute != lastReminderCheckMinute) {
                lastReminderCheckMinute = nowMinute
                if (lastStates.isNotEmpty() && dashboard.applianceReminderMinutes > 0) {
                    checkApplianceReminders(lastStates.values.toList(), dashboard)
                }
                applyBurnInShift()
            }
            main.postDelayed(this, 1000)
        }
    }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.post { backoff.reset(); onConfigChanged() }
    }
    private val reloadListener: () -> Unit = { main.post { reloadDashboard(force = true) } }
    private val ackListener: (HaApplianceActionPayload) -> Unit = { payload ->
        main.post { onApplianceTakenOut(payload) }
    }
    private val alerts = HaApplianceAlertTracker()
    private var reminder = HaApplianceReminder(0)
    private val activeReminders = LinkedHashMap<String, String>()
    @Volatile private var persistedAcks: Map<String, Long> = emptyMap()
    private var lastReminderCheckMinute = -1L
    private val backoff = HaReconnectBackoff(baseMs = POLL_MS, maxMs = POLL_MS)
    private var wsClient: HaWsClient? = null
    private var realtimeConnected = false
    private val wsBackoff = HaReconnectBackoff()
    private val wsReconnectTick = Runnable {
        wsReconnectScheduled = false
        if (resumed && polling) startRealtime()
    }
    private val watchdog = HaWatchdog()
    private val uiCoalescer = HaUiCoalescer()
    private var wsAuthInvalid = false
    private var wsConnectingSinceMs = 0L
    private var wsConnectedAtMs = 0L
    private var wsReconnectScheduled = false
    private var lastAnyWsEventAtMs = 0L
    private var statusStartedAtMs = 0L
    private var statusGeneration = 0L
    private val ioRefreshActive = AtomicInteger(0)
    private var memoryTrimCount = 0
    private var uiRedrawScheduled = false
    private var lastWidgetSnapshot: HaWidgetSnapshot? = null
    private var lastWidgetPushAtMs = 0L
    private val watchdogTick = object : Runnable {
        override fun run() {
            runWatchdogTick()
            if (resumed) {
                main.postDelayed(this, HaWatchdog.TICK_INTERVAL_MS)
            }
        }
    }
    private val uiRedrawTick = Runnable {
        uiRedrawScheduled = false
        flushUiRedraw(force = true)
    }
    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (HaMemoryGuard.shouldTrimForLevel(level)) {
                main.post { performAggressiveTrim() }
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        override fun onLowMemory() {
            main.post { performAggressiveTrim() }
        }
    }
    private var lastSuccessAtMs = 0L
    private var lastCacheSavedAtMs = 0L
    private var cachedSavedAtMs = 0L
    private var showingCached = false
    private var cacheLoadInFlight = false
    private var lastGuardRunAtMs = 0L
    private val climateHistory = HaClimateHistory()
    private val applianceLog = HaApplianceLog()
    private var lastHistorySavedAtMs = 0L
    private val lastBackfillAtMs = HashMap<String, Long>()
    private var backfillInFlight = false
    private var lastSummaryShownDay: String? = null
    private var summaryDismissedDay: String? = null
    private var summaryPendingShow = false
    private var nextRetryAtMs = 0L
    private var lastErrorText = ""
    private var lastErrorTransient = false
    private var guardInFlight = false
    private var shiftStep = 0
    private var lastShiftMinute = -1L
    private var lastBurnInKey = ""
    private var powerSaveActive = false
    private var lastInteractionMs = System.currentTimeMillis()
    private var trendsDirtyWhilePowerSave = false
    private var lastAppliedBrightness: Float = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var wizardOffered = false
    private var upgradeNoticeChecked = false

    init {
        dashboard = HaDashboardConfig.load(activity)
        dashboardStamp = stamp()
        effectiveThemeMode = resolveEffectiveThemeMode(dashboard)
        palette = resolvePalette(dashboard)
        uiContext = resolveUiContext(dashboard)
        reminder = HaApplianceReminder(dashboard.applianceReminderMinutes)
        buildCorner()
        buildPanel()
        dimScrim.apply {
            setBackgroundColor(0xB8000000.toInt())
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    wakeFromPowerSave()
                }
                true
            }
        }
        root.addView(corner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(10); bottomMargin = dp(8)
        })
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(dimScrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        content.addView(root, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        config.registerListener(prefsListener)
        HaDashboardReload.register(reloadListener)
        HaApplianceAckBus.register(ackListener)
        activity.registerComponentCallbacks(memoryCallbacks)
        HaHealthMonitor.reconnectHandler = { main.post { manualReconnect() } }
        if (dashboard.offlineCache) {
            loadCacheIfEmpty()
        } else {
            deleteCacheAsync()
        }
        loadHistoryAndLogAsync()
        syncQuickAccessAndWidget(urgent = true)
        publishHealthSnapshot()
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
        main.removeCallbacks(watchdogTick)
        main.postDelayed(watchdogTick, HaWatchdog.TICK_INTERVAL_MS)
        updatePolling()
        applyBurnInShift()
        handleQuickIntent(activity.intent)
    }

    fun onPause() {
        resumed = false
        main.removeCallbacks(stageTick)
        main.removeCallbacks(watchdogTick)
        main.removeCallbacks(uiRedrawTick)
        uiRedrawScheduled = false
        stopPolling()
        powerSaveActive = false
        dimScrim.visibility = View.GONE
        applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }

    fun onDestroy() {
        stopRealtime()
        config.unregisterListener(prefsListener)
        HaDashboardReload.unregister(reloadListener)
        HaApplianceAckBus.unregister(ackListener)
        HaHealthMonitor.reconnectHandler = null
        try {
            activity.unregisterComponentCallbacks(memoryCallbacks)
        } catch (e: Exception) {
            Log.w(TAG, "unregisterComponentCallbacks failed: ${e.javaClass.simpleName}")
        }
        main.removeCallbacksAndMessages(null)
        applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        voice?.shutdown()
        voice = null
        io.shutdownNow()
    }

    /** Handles quick-access intents from home widget, lock-screen notification, or launcher shortcuts. */
    fun handleQuickIntent(intent: Intent?) {
        val action = HaQuickAccess.consumeIntent(intent, dashboard) ?: return
        when (action) {
            is HaQuickAction.OpenPanel -> openPanel()
            is HaQuickAction.ConfirmButton -> {
                openPanel()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    val b = action.button
                    AlertDialog.Builder(activity)
                        .setTitle(b.label)
                        .setMessage(str(R.string.ha_confirm_run, b.label))
                        .setPositiveButton(str(R.string.ha_confirm_ok)) { _, _ ->
                            val btnView = buttons.getOrNull(action.index)
                            if (btnView != null) {
                                runButton(btnView, b)
                            } else {
                                runButtonHeadless(b)
                            }
                        }
                        .setNegativeButton(str(R.string.ha_cancel), null)
                        .show()
                }
            }
        }
    }

    /** Back closes the HA panel first. Returns true when it did. */
    fun onBack(): Boolean {
        if (!panelOpen) return false
        closePanel()
        return true
    }

    /**
     * Observes touch activity on the host Activity without consuming events or storing coordinates.
     * Resets the power-save idle timer; wakes immediately if power-save dimming is currently active,
     * otherwise updates only the timestamp without redrawing the panel.
     */
    fun onHostTouch(ev: MotionEvent) {
        val nowMs = System.currentTimeMillis()
        if (!HaPowerSave.shouldRecordTouch(ev.actionMasked, nowMs, lastInteractionMs)) return
        lastInteractionMs = nowMs
        if (dashboard.powerSave.enabled && powerSaveActive) {
            if (dimScrim.visibility == View.VISIBLE && ev.actionMasked == MotionEvent.ACTION_DOWN) {
                // Allow dimScrim's own touch listener to consume this wake tap first so underlying
                // controls are not triggered; if the host Activity swallows the touch before
                // dimScrim sees it, this posted wake still restores brightness and hides the scrim.
                main.post {
                    if (powerSaveActive) wakeFromPowerSave()
                }
            } else {
                wakeFromPowerSave()
            }
        }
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

    private fun isSystemNight(): Boolean =
        (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun currentMinuteOfDay(): Int {
        val now = java.time.LocalTime.now()
        return now.hour * 60 + now.minute
    }

    private fun resolveEffectiveThemeMode(cfg: HaDashboardConfig = dashboard): String =
        HaTheme.effectiveMode(cfg.theme, cfg.nightTheme, cfg.quietHours, currentMinuteOfDay())

    private fun resolvePalette(cfg: HaDashboardConfig = dashboard): HaPalette =
        HaTheme.resolve(resolveEffectiveThemeMode(cfg), isSystemNight())

    private fun resolveUiContext(cfg: HaDashboardConfig = dashboard): Context =
        HaLocale.createLocalizedContext(activity, cfg.language)

    private fun sp(baseSp: Float): Float = baseSp * HaTheme.textScaleMultiplier(dashboard.textScale)

    private fun str(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) uiContext.getString(resId) else uiContext.getString(resId, *args)

    private fun reloadDashboard(force: Boolean) {
        val s = stamp()
        if (!force && s == dashboardStamp) return
        dashboardStamp = s
        val before = dashboard
        dashboard = HaDashboardConfig.load(activity)
        val nextMode = resolveEffectiveThemeMode(dashboard)
        val nextPalette = HaTheme.resolve(nextMode, isSystemNight())
        val appearanceChanged = dashboard.theme != before.theme ||
            dashboard.nightTheme != before.nightTheme ||
            dashboard.textScale != before.textScale ||
            nextMode != effectiveThemeMode ||
            nextPalette != palette ||
            dashboard.language != before.language
        if (dashboard.appliances != before.appliances) {
            alerts.reset()
            reminder.reset()
            activeReminders.clear()
        }
        if (dashboard.applianceReminderMinutes != before.applianceReminderMinutes) {
            reminder = HaApplianceReminder(dashboard.applianceReminderMinutes)
            if (dashboard.applianceReminderMinutes <= 0) activeReminders.clear()
        }
        if (!dashboard.powerSave.enabled && powerSaveActive) {
            wakeFromPowerSave()
        }
        if (!dashboard.offlineCache) {
            deleteCacheAsync()
        } else if (lastStates.isEmpty()) {
            loadCacheIfEmpty()
        }
        HaDashboardReload.consumePending()
        if (appearanceChanged) {
            effectiveThemeMode = nextMode
            palette = nextPalette
            uiContext = resolveUiContext(dashboard)
            applyCornerAppearance()
            val wasOpen = panelOpen
            panel.removeAllViews()
            buildPanel()
            if (wasOpen) panel.visibility = View.VISIBLE
        } else {
            buildButtons()
        }
        applyBurnInShift()
        applyButtonStates()
        renderReminderCard()
        renderTrendsSection(dashboard)
        updateCornerVisibility()
        if (panelOpen && dashboard.buttons.isEmpty()) statusBar.text = str(R.string.ha_no_buttons)
        wsAuthInvalid = false
        watchdog.reset()
        wsBackoff.reset()
        stopRealtime()
        syncQuickAccessAndWidget(urgent = true)
        if (resumed && config.hasToken) {
            startRealtime()
        }
        if (config.hasToken) refreshStatus()
        publishHealthSnapshot()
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
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(sizeSp))
        setTextColor(palette.text)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    private fun buildCorner() {
        corner.orientation = LinearLayout.HORIZONTAL
        corner.gravity = Gravity.CENTER_VERTICAL
        chip.apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            maxLines = 1
            maxWidth = dp(520)
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setOnLongClickListener {
                openHealthDialog()
                true
            }
        }
        pill.apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener {
                lastInteractionMs = System.currentTimeMillis()
                openPanel()
            }
        }
        applyCornerAppearance()
        corner.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        corner.addView(pill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun applyCornerAppearance() {
        val mult = HaTheme.textScaleMultiplier(dashboard.textScale)
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * mult)
        chip.minHeight = dp((28 * mult).roundToInt())
        chip.setTextColor(HaTheme.textOn(palette.chipBg, palette))
        chip.background = rounded(palette.chipBg, 14f)
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * mult)
        pill.minHeight = dp((32 * mult).roundToInt())
        pill.text = "⌂ " + str(R.string.ha_panel_title)
        pill.setTextColor(HaTheme.textOn(palette.idle, palette))
        pill.background = rounded(
            HaTheme.withAlpha(palette.idle, 0xCC),
            16f,
            HaTheme.withAlpha(palette.text, 0x55),
        )
        pill.contentDescription = str(R.string.ha_panel_title)
    }

    private fun buildPanel() {
        panel.setBackgroundColor(palette.panelBg)
        panel.visibility = View.GONE
        panel.isClickable = true
        panel.isFocusable = true

        val subtleFill = HaTheme.withAlpha(palette.text, 0x1F)
        val subtleStroke = HaTheme.withAlpha(palette.text, 0x33)
        val scaled = HaTheme.normalizeTextScale(dashboard.textScale) != HaTheme.TEXT_SCALE_NORMAL
        val mult = HaTheme.textScaleMultiplier(dashboard.textScale)

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(10))
        }
        panelContent = column
        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(str(R.string.ha_panel_title), 18f, true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(12) })
        statusBar.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f))
            setTextColor(palette.textMuted)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            maxLines = if (scaled) 2 else 1
            ellipsize = TextUtils.TruncateAt.END
            setOnLongClickListener {
                openHealthDialog()
                true
            }
        }
        (statusBar.parent as? ViewGroup)?.removeView(statusBar)
        top.addView(statusBar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val widgetBtn = text(str(R.string.ha_widget_pin_btn), 13f, true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minHeight = dp((34 * mult).roundToInt())
            background = rounded(subtleFill, 16f, subtleStroke)
            setOnClickListener { requestPinWidget() }
        }
        top.addView(widgetBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
        val summaryBtn = text(str(R.string.ha_daily_summary_btn), 13f, true).apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            minHeight = dp((34 * mult).roundToInt())
            background = rounded(subtleFill, 16f, subtleStroke)
            setOnClickListener { toggleSummaryCard() }
        }
        top.addView(summaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
        val back = text(str(R.string.ha_back_to_standby), 15f, true).apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
            minHeight = dp((36 * mult).roundToInt())
            background = rounded(subtleFill, 18f, subtleStroke)
            setOnClickListener { closePanel() }
        }
        top.addView(back, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
        column.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, if (scaled) WRAP_CONTENT else dp(40)))

        val bodyHost = if (scaled) {
            LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        } else {
            column
        }

        reminderCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.active, 12f, palette.activeStroke)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        val reminderHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val reminderTextColor = HaTheme.textOn(palette.active, palette)
        reminderHeader.addView(
            text(str(R.string.ha_reminder_title), 14f, true).apply {
                setTextColor(reminderTextColor)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        val reminderClose = text("✕", 14f, true).apply {
            setTextColor(reminderTextColor)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = rounded(HaTheme.withAlpha(reminderTextColor, 0x22), 10f)
            setOnClickListener { dismissReminderCard() }
        }
        reminderHeader.addView(reminderClose, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        reminderBody = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f))
            setTextColor(reminderTextColor)
            setPadding(0, dp(4), 0, 0)
        }
        reminderCard.addView(reminderHeader, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        reminderCard.addView(reminderBody, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        bodyHost.addView(reminderCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        summaryCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.idle, 12f, HaTheme.withAlpha(palette.activeStroke, 0x66))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        val summaryHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val summaryTextColor = HaTheme.textOn(palette.idle, palette)
        summaryHeader.addView(
            text(str(R.string.ha_daily_summary_title), 14f, true).apply {
                setTextColor(summaryTextColor)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        val summaryClose = text("✕", 14f, true).apply {
            setTextColor(summaryTextColor)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = rounded(HaTheme.withAlpha(summaryTextColor, 0x22), 10f)
            setOnClickListener { dismissSummaryCard() }
        }
        summaryHeader.addView(summaryClose, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        summaryBody = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f))
            setTextColor(summaryTextColor)
            setPadding(0, dp(4), 0, 0)
        }
        summaryCard.addView(summaryHeader, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        summaryCard.addView(summaryBody, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        bodyHost.addView(summaryCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        trendsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        bodyHost.addView(trendsContainer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })

        grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (scaled) {
            bodyHost.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
            val scroll = ScrollView(activity).apply {
                isFillViewport = true
                addView(bodyHost, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            column.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })
        } else {
            column.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })
        }
        panel.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        buildButtons()
        renderReminderCard()
    }

    /** Lays the configured buttons out; reduces columns and enforces taller touch targets in large-text modes. */
    private fun buildButtons() {
        grid.removeAllViews()
        buttons.clear()
        flashing.clear()
        val list = dashboard.buttons
        if (list.isEmpty()) {
            grid.addView(text(str(R.string.ha_no_buttons), 16f).apply { setTextColor(palette.textMuted) },
                LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            return
        }
        val scaled = HaTheme.normalizeTextScale(dashboard.textScale) != HaTheme.TEXT_SCALE_NORMAL
        val cols = HaTheme.buttonColumns(list.size, dashboard.textScale)
        val rows = (list.size + cols - 1) / cols
        val baseSize = if (rows <= 3) 22f else 18f
        val minH = dp(HaTheme.minButtonHeightDp(dashboard.textScale))
        val idleStroke = HaTheme.withAlpha(palette.text, 0x33)
        val idleText = HaTheme.textOn(palette.idle, palette)
        for (r in 0 until rows) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until cols) {
                val i = r * cols + c
                val lp = LinearLayout.LayoutParams(0, if (scaled) WRAP_CONTENT else MATCH_PARENT, 1f).apply {
                    if (c > 0) marginStart = dp(6)
                    if (c < cols - 1) marginEnd = dp(6)
                }
                if (i >= list.size) {
                    row.addView(View(activity), lp)
                    continue
                }
                val b = list[i]
                val btn = text(b.label, baseSize, true).apply {
                    setTextColor(idleText)
                    background = rounded(palette.idle, 14f, idleStroke)
                    minimumHeight = minH
                    if (scaled) {
                        isSingleLine = false
                        maxLines = 3
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                    }
                    setOnClickListener { onButtonClick(this, b) }
                    setOnLongClickListener {
                        showButtonDetails(b)
                        true
                    }
                }
                buttons += btn
                row.addView(btn, lp)
            }
            val rowLp = if (scaled) {
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
            } else {
                LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(5) }
            }
            grid.addView(row, rowLp)
        }
    }

    /** Highlights buttons whose tracked entity is active (see [HaButtonState.isActive]) and updates accessibility labels. */
    private fun applyButtonStates() {
        val idleStroke = HaTheme.withAlpha(palette.text, 0x33)
        val idleText = HaTheme.textOn(palette.idle, palette)
        val activeText = HaTheme.textOn(palette.active, palette)
        val accessible = HaTheme.isAccessibleMode(effectiveThemeMode, dashboard.textScale)
        dashboard.buttons.forEachIndexed { i, b ->
            val btn = buttons.getOrNull(i) ?: return@forEachIndexed
            if (accessible) {
                val trackedId = HaButtonState.trackedEntityId(b)
                val raw = lastStates[trackedId]?.state?.trim().orEmpty()
                val stateText = if (raw.isEmpty()) "" else HaStatus.stateLabel(raw, dashboard)
                btn.contentDescription = HaTheme.buttonContentDescription(b.label, stateText)
            } else {
                btn.contentDescription = b.label
            }
            if (btn in flashing) return@forEachIndexed
            val active = HaButtonState.isActive(b, lastStates)
            if (active) {
                btn.background = rounded(palette.active, 14f, palette.activeStroke)
                btn.setTextColor(activeText)
            } else {
                btn.background = rounded(palette.idle, 14f, idleStroke)
                btn.setTextColor(idleText)
            }
        }
    }

    // ---- behaviour ----

    private fun onConfigChanged() {
        wsAuthInvalid = false
        watchdog.reset()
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
        publishHealthSnapshot()
    }

    private fun syncDynamicThemeIfNeeded() {
        val nextMode = resolveEffectiveThemeMode(dashboard)
        val nextPalette = HaTheme.resolve(nextMode, isSystemNight())
        if (nextMode != effectiveThemeMode || nextPalette != palette) {
            effectiveThemeMode = nextMode
            palette = nextPalette
            applyCornerAppearance()
            val wasOpen = panelOpen
            panel.removeAllViews()
            buildPanel()
            if (wasOpen) panel.visibility = View.VISIBLE
            applyButtonStates()
            renderReminderCard()
            if (!powerSaveActive || panelOpen) {
                renderTrendsSection(dashboard)
            } else {
                trendsDirtyWhilePowerSave = true
            }
            updateWidgetSnapshot(
                connected = realtimeConnected || (lastErrorText.isEmpty() && lastStates.isNotEmpty()),
                cfg = dashboard,
                urgent = true,
            )
        }
    }

    private fun wakeFromPowerSave() {
        lastInteractionMs = System.currentTimeMillis()
        val wasPowerSave = powerSaveActive
        powerSaveActive = false
        dimScrim.visibility = View.GONE
        if (wasPowerSave && trendsDirtyWhilePowerSave) {
            trendsDirtyWhilePowerSave = false
            renderTrendsSection(dashboard)
        }
        updateCornerVisibility()
        applyBurnInShift()
    }

    private fun applyNightMode(): HaNightState {
        syncDynamicThemeIfNeeded()
        val minuteOfDay = currentMinuteOfDay()
        val resolved = HaNightMode.resolve(dashboard.nightMode, dashboard.quietHours, minuteOfDay)
        val effective = if (panelOpen) {
            HaNightState(active = false, stripAlpha = 1f, stripVisible = true, windowBrightness = null)
        } else {
            resolved
        }
        val wantPowerSave = if (dashboard.powerSave.enabled && !panelOpen) {
            val (batPct, charging) = HaPowerSave.readBattery(activity)
            HaPowerSave.shouldEnterPowerSave(
                cfg = dashboard.powerSave,
                nowMs = System.currentTimeMillis(),
                lastInteractionMs = lastInteractionMs,
                quietHours = dashboard.quietHours,
                minuteOfDay = minuteOfDay,
                panelOpen = panelOpen,
                batteryPercent = batPct,
                charging = charging,
            )
        } else {
            false
        }
        if (wantPowerSave != powerSaveActive) {
            powerSaveActive = wantPowerSave
            if (!powerSaveActive && trendsDirtyWhilePowerSave) {
                trendsDirtyWhilePowerSave = false
                renderTrendsSection(dashboard)
            }
        }
        val showScrim = powerSaveActive && !panelOpen && !covered
        dimScrim.visibility = if (showScrim) View.VISIBLE else View.GONE
        if (showScrim) dimScrim.bringToFront()

        val targetAlpha = if (effectiveThemeMode == HaTheme.HIGH_CONTRAST_MODE) 1f else effective.stripAlpha
        if (corner.alpha != targetAlpha) {
            corner.alpha = targetAlpha
        }
        val targetBrightness = HaPowerSave.resolveBrightness(
            interacting = panelOpen,
            powerSaveActive = showScrim,
            powerSaveBrightness = dashboard.powerSave.brightness,
            nightModeActive = effective.active,
            nightModeBrightness = effective.windowBrightness,
        )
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
        lastInteractionMs = System.currentTimeMillis()
        powerSaveActive = false
        dimScrim.visibility = View.GONE
        reloadDashboardIfChanged(force = HaDashboardReload.consumePending())
        panel.visibility = View.VISIBLE
        panel.bringToFront()
        corner.visibility = View.GONE
        applyNightMode()
        dashboard.buttons.forEachIndexed { i, b -> buttons.getOrNull(i)?.let { it.text = b.label; it.alpha = 1f; it.isEnabled = true } }
        statusBar.text = when {
            !config.hasToken -> str(R.string.ha_no_token_hint)
            dashboard.buttons.isEmpty() -> str(R.string.ha_no_buttons)
            lastErrorText.isNotEmpty() -> buildDisconnectLine()
            showingCached && lastStates.isNotEmpty() -> {
                val refTimeMs = HaRealtimePolicy.cacheReferenceTimeMs(lastSuccessAtMs, cachedSavedAtMs)
                val age = if (refTimeMs > 0L) {
                    HaStateCache.ageLabel(System.currentTimeMillis(), refTimeMs, isZhLocale())
                } else {
                    null
                }
                val cachedLine = HaStatus.line(lastStates.values.toList(), dashboard, HaTexts.sensorOffline(uiContext))
                val guardLine = formatBatteryGuardStatus(dashboard.batteryGuard, lastStates)
                val baseLine = listOfNotNull(cachedLine.takeIf { it.isNotEmpty() }, guardLine).joinToString(" ｜ ")
                HaLiveLabel.decorate(
                    line = baseLine.ifEmpty { str(R.string.ha_connected_no_status) },
                    live = false,
                    cachedAge = age,
                    livePrefix = str(R.string.ha_realtime_live),
                    cachePrefixFormat = str(R.string.ha_offline_cache_prefix),
                )
            }
            else -> str(R.string.ha_loading)
        }
        if (lastErrorText.isNotEmpty() && lastErrorTransient) startCountdown()
        if (!wizardOffered && HaSetupWizard.shouldOffer(config.hasToken, dashboard.buttons.size, config.setupWizardDismissed)) {
            wizardOffered = true
            if (!activity.isFinishing && !activity.isDestroyed) {
                AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(str(R.string.ha_wizard_offer_title))
                    .setMessage(str(R.string.ha_wizard_offer_message))
                    .setPositiveButton(str(R.string.ha_wizard_start)) { _, _ ->
                        HaSettingsDialogs.startSetupWizard(activity) { reloadDashboard(force = true) }
                    }
                    .setNegativeButton(str(R.string.ha_wizard_later), null)
                    .show()
            }
        }
        if (!upgradeNoticeChecked) {
            upgradeNoticeChecked = true
            HaAbout.maybeShowUpgradeNotice(activity, dashboard.language)
        }
        if (lastStates.isNotEmpty()) {
            flushUiRedraw(force = true)
        } else {
            renderTrendsSection(dashboard)
        }
        if (summaryPendingShow) {
            summaryPendingShow = false
            showSummaryCard(dashboard)
        } else {
            checkDailySummary(dashboard)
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
        wsReconnectScheduled = false
        if (!resumed || !config.hasToken || wsAuthInvalid) {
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
        wsConnectingSinceMs = System.currentTimeMillis()
        lateinit var client: HaWsClient
        client = HaWsClient(
            wsUrl = wsUrl,
            token = token,
            listener = object : HaWsClient.Listener {
                override fun onConnected() {
                    main.post {
                        if (activity.isFinishing || activity.isDestroyed || wsClient !== client) return@post
                        realtimeConnected = true
                        wsConnectingSinceMs = 0L
                        wsConnectedAtMs = System.currentTimeMillis()
                        wsAuthInvalid = false
                        HaRealtimeStatus.connected = true
                        wsBackoff.onSuccess()
                        scheduleNextPoll()
                        refreshStatus()
                        publishHealthSnapshot()
                    }
                }

                override fun onEvent(entity: HaEntity?, entityId: String) {
                    main.post {
                        if (activity.isFinishing || activity.isDestroyed || wsClient !== client) return@post
                        val nowMs = System.currentTimeMillis()
                        HaRealtimeStatus.connected = true
                        HaRealtimeStatus.lastEventAtMs = nowMs
                        lastAnyWsEventAtMs = nowMs
                        watchdog.onWsEvent(nowMs)
                        if (!HaStateMerge.isRelevant(entityId, dashboard)) return@post
                        lastStates = HaStateMerge.apply(lastStates, entityId, entity)
                        if (dashboard.memoryGuard.enabled &&
                            HaMemoryGuard.shouldTrimRealtime(lastStates.size, dashboard.memoryGuard)
                        ) {
                            lastStates = HaMemoryGuard.trimStates(lastStates, dashboard)
                            memoryTrimCount++
                        }
                        if (entity != null && (HaStatus.isTemperature(entity) || HaStatus.isHumidity(entity))) {
                            climateHistory.addState(entity, nowMs)
                        }
                        onStatesUpdated(fromRealtime = true)
                    }
                }

                override fun onClosed(reason: String) {
                    main.post {
                        if (activity.isFinishing || activity.isDestroyed || wsClient !== client) return@post
                        wsClient = null
                        realtimeConnected = false
                        wsConnectingSinceMs = 0L
                        wsConnectedAtMs = 0L
                        HaRealtimeStatus.connected = false
                        if (reason.trim().equals("auth_invalid", ignoreCase = true)) {
                            wsAuthInvalid = true
                        }
                        if (lastStates.isNotEmpty() && lastErrorText.isEmpty()) {
                            val line = HaStatus.line(lastStates.values.toList(), dashboard, HaTexts.sensorOffline(uiContext))
                            renderStatusDisplay(line, dashboard, cachedAge = null)
                        }
                        scheduleNextPoll()
                        if (HaWsReconnectPolicy.shouldReconnect(reason)) {
                            wsBackoff.onFailure(HaErrorClassifier.isTransient(reason))
                            val delayMs = wsBackoff.nextDelayMs()
                            if (resumed && polling) {
                                main.removeCallbacks(wsReconnectTick)
                                wsReconnectScheduled = true
                                main.postDelayed(wsReconnectTick, delayMs)
                            }
                        }
                        publishHealthSnapshot()
                    }
                }
            },
        )
        wsClient = client
        client.start()
        publishHealthSnapshot()
    }

    private fun stopRealtime() {
        main.removeCallbacks(wsReconnectTick)
        wsReconnectScheduled = false
        val client = wsClient
        wsClient = null
        realtimeConnected = false
        wsConnectingSinceMs = 0L
        wsConnectedAtMs = 0L
        HaRealtimeStatus.connected = false
        client?.stop()
    }

    private fun refreshStatus(after: (() -> Unit)? = null) {
        if (!config.hasToken || statusInFlight || io.isShutdown) { after?.invoke(); return }
        if (ioRefreshActive.get() >= 2) {
            Log.w(TAG, "Skipping HA refresh: previous IO request still blocked")
            after?.invoke()
            return
        }
        val base = config.url
        val token = config.token
        val cfg = dashboard
        val offlineLabel = HaTexts.sensorOffline(uiContext)
        statusInFlight = true
        statusStartedAtMs = System.currentTimeMillis()
        statusGeneration++
        val gen = statusGeneration
        ioRefreshActive.incrementAndGet()
        io.execute {
            try {
                val res = HaApi.getStates(base, token)
                val rawStates = if (res.ok) HaApi.parseStates(res.body) else emptyList()
                val stateMap = rawStates.associateBy { it.entityId }
                val trimmed = if (res.ok && cfg.memoryGuard.enabled && stateMap.size > cfg.memoryGuard.maxEntities) {
                    HaMemoryGuard.trimStates(stateMap, cfg) to true
                } else {
                    stateMap to false
                }
                val finalStates = trimmed.first.values.toList()
                val line = if (res.ok) HaStatus.line(finalStates, cfg, offlineLabel) else ""
                main.post {
                    if (gen != statusGeneration) {
                        after?.invoke()
                        return@post
                    }
                    statusInFlight = false
                    statusStartedAtMs = 0L
                    if (activity.isFinishing || activity.isDestroyed) {
                        after?.invoke()
                        return@post
                    }
                    val transient = !res.ok && HaErrorClassifier.isTransient(res.message)
                    if (res.ok) backoff.onSuccess() else backoff.onFailure(transient)
                    val delayMs = scheduleNextPoll()
                    if (!res.ok) {
                        lastErrorText = HaTexts.message(uiContext, res)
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
                                    livePrefix = str(R.string.ha_realtime_live),
                                    cachePrefixFormat = str(R.string.ha_offline_cache_prefix),
                                )
                            }
                            chip.text = chipText
                            chip.visibility = if (chipText.isEmpty()) View.GONE else View.VISIBLE
                        } else {
                            chip.visibility = View.GONE
                        }
                        updateWidgetSnapshot(connected = false, cfg = cfg, urgent = false)
                        publishHealthSnapshot()
                        after?.invoke()
                        return@post
                    }
                    if (trimmed.second) memoryTrimCount++
                    lastStates = trimmed.first
                    onStatesUpdated(fromRealtime = false, precomputedStatusLine = line, cfg = cfg)
                    after?.invoke()
                }
            } finally {
                ioRefreshActive.decrementAndGet()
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
        if (!fromRealtime) {
            for (e in stateList) {
                if (HaStatus.isTemperature(e) || HaStatus.isHumidity(e)) {
                    climateHistory.addState(e, nowMs)
                }
            }
        }

        val finishedEvents = announceFinished(stateList, cfg, nowMs)
        checkApplianceReminders(stateList, cfg, nowMs)
        checkDailySummary(cfg)
        maybeSaveCache(cfg)
        maybeSaveHistory(nowMs)
        maybeBackfillHistory(cfg, stateList, nowMs)
        updateWidgetSnapshot(connected = true, cfg = cfg, urgent = finishedEvents)

        if (cfg.batteryGuard.active && (!fromRealtime || HaGuardThrottle.shouldRun(lastGuardRunAtMs, nowMs))) {
            lastGuardRunAtMs = nowMs
            runBatteryGuard(config.url, config.token, cfg, lastStates)
        }

        if (!fromRealtime) {
            main.removeCallbacks(uiRedrawTick)
            uiRedrawScheduled = false
            flushUiRedraw(force = true, cfg = cfg)
        } else {
            val delayMs = uiCoalescer.delayForNextDraw(
                nowMs = nowMs,
                panelOpen = panelOpen,
                powerSaveActive = powerSaveActive,
            )
            if (delayMs <= 0L) {
                main.removeCallbacks(uiRedrawTick)
                uiRedrawScheduled = false
                flushUiRedraw(force = true, cfg = cfg)
            } else {
                uiCoalescer.markPending()
                if (!uiRedrawScheduled) {
                    uiRedrawScheduled = true
                    main.postDelayed(uiRedrawTick, delayMs)
                }
            }
        }
        publishHealthSnapshot()
    }

    private fun flushUiRedraw(force: Boolean, cfg: HaDashboardConfig = dashboard) {
        if (!force && !uiCoalescer.pending) return
        val nowMs = System.currentTimeMillis()
        uiCoalescer.markDrawn(nowMs)
        val stateList = lastStates.values.toList()
        val statusLine = HaStatus.lineWithTrends(
            states = stateList,
            config = cfg,
            offlineLabel = HaTexts.sensorOffline(uiContext),
            history = climateHistory,
            nowMs = nowMs,
        )
        applyButtonStates()
        renderStatusDisplay(statusLine, cfg, cachedAge = null)
        renderTrendsSection(cfg)
        applyBurnInShift()
        updateCornerVisibility()
    }

    private fun renderStatusDisplay(
        statusLine: String,
        cfg: HaDashboardConfig,
        cachedAge: String?,
    ) {
        val guardLine = formatBatteryGuardStatus(cfg.batteryGuard, lastStates)
        val baseLine = listOfNotNull(statusLine.takeIf { it.isNotEmpty() }, guardLine).joinToString(" ｜ ")
        val live = realtimeConnected && cachedAge == null
        val livePrefix = str(R.string.ha_realtime_live)
        val cachePrefixFormat = str(R.string.ha_offline_cache_prefix)
        if (panelOpen && dashboard.buttons.isNotEmpty()) {
            val panelBase = baseLine.ifEmpty { str(R.string.ha_connected_no_status) }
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
        val offlineLabel = HaTexts.sensorOffline(uiContext)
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

    // ---- Climate history, sparklines & daily summary ----

    private fun loadHistoryAndLogAsync() {
        if (io.isShutdown) return
        val historyFile = File(activity.filesDir, HaClimateHistory.RELATIVE_PATH)
        val logFile = File(activity.filesDir, HaApplianceLog.RELATIVE_PATH)
        val ackFile = HaApplianceAckStore.file(activity)
        io.execute {
            val loadedHistory = HaClimateHistory.load(historyFile)
            val nowMs = System.currentTimeMillis()
            val mergedMap = LinkedHashMap<String, List<HaSample>>()
            for (id in loadedHistory.entities()) {
                mergedMap[id] = loadedHistory.series(id, nowMs)
            }
            if (mergedMap.isNotEmpty()) {
                climateHistory.merge(mergedMap)
            }
            val loadedLog = HaApplianceLog.load(logFile)
            val zone = ZoneId.systemDefault()
            for ((label, atMs) in loadedLog.entries(nowMs, zone)) {
                applianceLog.record(label, atMs, zone)
            }
            val loadedAcks = HaApplianceAckStore.load(ackFile)
            main.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (loadedAcks.isNotEmpty()) {
                    val merged = LinkedHashMap(persistedAcks)
                    for ((id, ts) in loadedAcks) {
                        val prev = merged[id]
                        if (prev == null || ts > prev) merged[id] = ts
                    }
                    persistedAcks = merged
                    reminder.applyAcknowledgements(merged)
                    var removedAny = false
                    for ((id, ts) in merged) {
                        val cur = reminder.currentCycleId(id)
                        if ((cur == null || ts >= cur) && activeReminders.remove(id) != null) {
                            removedAny = true
                        }
                    }
                    if (removedAny) renderReminderCard()
                }
                if (lastStates.isNotEmpty()) {
                    val stateList = lastStates.values.toList()
                    val statusLine = HaStatus.lineWithTrends(
                        states = stateList,
                        config = dashboard,
                        offlineLabel = HaTexts.sensorOffline(uiContext),
                        history = climateHistory,
                        nowMs = System.currentTimeMillis(),
                    )
                    renderStatusDisplay(statusLine, dashboard, cachedAge = null)
                    renderTrendsSection(dashboard)
                }
            }
        }
    }

    private fun maybeSaveHistory(nowMs: Long) {
        if (io.isShutdown || climateHistory.entities().isEmpty()) return
        if (lastHistorySavedAtMs > 0L && (nowMs - lastHistorySavedAtMs) < HISTORY_SAVE_INTERVAL_MS) return
        lastHistorySavedAtMs = nowMs
        val historyFile = File(activity.filesDir, HaClimateHistory.RELATIVE_PATH)
        io.execute {
            val ok = HaClimateHistory.save(historyFile, climateHistory)
            if (!ok) {
                Log.w(TAG, "Failed to save HA climate history")
            }
        }
    }

    private fun saveApplianceLogAsync() {
        if (io.isShutdown) return
        val logFile = File(activity.filesDir, HaApplianceLog.RELATIVE_PATH)
        io.execute {
            val ok = HaApplianceLog.save(logFile, applianceLog)
            if (!ok) {
                Log.w(TAG, "Failed to save HA appliance log")
            }
        }
    }

    private fun maybeBackfillHistory(cfg: HaDashboardConfig, stateList: List<HaEntity>, nowMs: Long) {
        if (!cfg.trends || !config.hasToken || backfillInFlight || io.isShutdown) return
        val rooms = HaStatus.climateRooms(stateList, cfg)
        val candidates = rooms.flatMap { it.entityIds }.distinct()
        if (candidates.isEmpty()) return
        val needed = candidates.filter { id ->
            val lastAttempt = lastBackfillAtMs[id] ?: 0L
            (nowMs - lastAttempt) >= BACKFILL_COOLDOWN_MS && climateHistory.gaps(id, nowMs).isNotEmpty()
        }
        if (needed.isEmpty()) return
        val startMs = needed.minOfOrNull { id ->
            climateHistory.gaps(id, nowMs).firstOrNull()?.first ?: (nowMs - climateHistory.windowMs)
        } ?: (nowMs - climateHistory.windowMs)
        for (id in needed) {
            lastBackfillAtMs[id] = nowMs
        }
        val base = config.url
        val token = config.token
        backfillInFlight = true
        io.execute {
            val res = HaHistoryApi.fetch(base, token, startMs, needed)
            val parsed = if (res.ok) HaHistoryApi.parse(res.body) else emptyMap()
            if (parsed.isNotEmpty()) {
                climateHistory.merge(parsed)
                val historyFile = File(activity.filesDir, HaClimateHistory.RELATIVE_PATH)
                if (!HaClimateHistory.save(historyFile, climateHistory)) {
                    Log.w(TAG, "Failed to persist backfilled HA climate history")
                }
            } else if (!res.ok) {
                Log.w(TAG, "HA history backfill failed: ${res.message} (${res.code})")
            }
            main.post {
                backfillInFlight = false
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (parsed.isNotEmpty() && lastStates.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    lastHistorySavedAtMs = now
                    val line = HaStatus.lineWithTrends(
                        states = lastStates.values.toList(),
                        config = dashboard,
                        offlineLabel = HaTexts.sensorOffline(uiContext),
                        history = climateHistory,
                        nowMs = now,
                    )
                    renderStatusDisplay(line, dashboard, cachedAge = null)
                    renderTrendsSection(dashboard)
                }
            }
        }
    }

    private fun renderTrendsSection(cfg: HaDashboardConfig) {
        if (!panelOpen || powerSaveActive) {
            trendsDirtyWhilePowerSave = true
            return
        }
        trendsDirtyWhilePowerSave = false
        trendsContainer.removeAllViews()
        if (!cfg.trends || lastStates.isEmpty()) {
            trendsContainer.visibility = View.GONE
            return
        }
        val nowMs = System.currentTimeMillis()
        val rooms = HaStatus.climateRooms(lastStates.values.toList(), cfg)
        if (rooms.isEmpty()) {
            trendsContainer.visibility = View.GONE
            return
        }
        trendsContainer.visibility = View.VISIBLE
        val mult = HaTheme.textScaleMultiplier(cfg.textScale)
        val scaled = HaTheme.normalizeTextScale(cfg.textScale) != HaTheme.TEXT_SCALE_NORMAL
        for (room in rooms) {
            val tempSamples = room.tempEntity?.let { climateHistory.series(it.entityId, nowMs) }.orEmpty()
            val humSamples = room.humidityEntity?.let { climateHistory.series(it.entityId, nowMs) }.orEmpty()
            val primaryVals = if (tempSamples.isNotEmpty()) tempSamples.map { it.value } else humSamples.map { it.value }
            val threshold = if (tempSamples.isNotEmpty()) 0.3 else 1.0
            val arrow = if (primaryVals.size >= 2) HaSparkline.arrow(HaSparkline.trend(primaryVals, threshold)) else null
            val blocks = if (primaryVals.size >= 2) HaSparkline.blocks(primaryVals, 8) else null
            val labelText = listOfNotNull(
                room.name,
                room.tempText,
                arrow,
                blocks,
                room.humidityText,
            ).joinToString(" ").trim()

            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(HaTheme.withAlpha(palette.text, 0x18), 8f)
                setPadding(dp(10), dp(2), dp(8), dp(2))
            }
            val labelView = TextView(activity).apply {
                text = labelText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * mult)
                setTextColor(palette.text)
                maxLines = if (scaled) 2 else 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val sparkView = HaSparklineView(activity).apply {
                setPalette(palette)
                setTextScale(mult)
                setData(tempSamples, humSamples)
            }
            row.addView(labelView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(sparkView, LinearLayout.LayoutParams(dp((140 * mult).roundToInt()), dp((40 * mult).roundToInt())).apply { marginStart = dp(8) })
            trendsContainer.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4) })
        }
    }

    private fun buildSummaryLines(cfg: HaDashboardConfig, nowMs: Long, zone: ZoneId): List<String> {
        val roomsMap = LinkedHashMap<String, List<String>>()
        for (room in HaStatus.climateRooms(lastStates.values.toList(), cfg)) {
            if (room.entityIds.isNotEmpty()) {
                roomsMap[room.name] = room.entityIds
            }
        }
        return HaDailySummary.build(
            history = climateHistory,
            rooms = roomsMap,
            log = applianceLog.entries(nowMs, zone),
            nowMs = nowMs,
            zone = zone,
            chinese = isZhLocale(),
        )
    }

    private fun checkDailySummary(cfg: HaDashboardConfig) {
        val ds = cfg.dailySummary
        if (!ds.enabled) return
        val nowMs = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val today = HaApplianceLog.dayKey(nowMs, zone)
        if (summaryDismissedDay == today) return
        if (!HaDailySummary.isDue(ds.time, lastSummaryShownDay, nowMs, zone)) return
        lastSummaryShownDay = today
        val minuteOfDay = currentMinuteOfDay()
        if (HaPowerSave.shouldWakeOnEvent(cfg.quietHours, minuteOfDay)) {
            wakeFromPowerSave()
        }
        val lines = buildSummaryLines(cfg, nowMs, zone)
        if (panelOpen) {
            showSummaryCardWithLines(lines)
        } else {
            summaryPendingShow = true
        }
        if (ds.speak && config.ttsEnabled && lines.isNotEmpty()) {
            val nowTime = java.time.LocalTime.now()
            if (!HaQuietHours.isQuiet(cfg.quietHours, nowTime.hour * 60 + nowTime.minute)) {
                val sep = if (isZhLocale()) "。" else ". "
                val spoken = lines.take(3).joinToString(sep)
                val v = voice ?: HaVoice(activity).also { voice = it }
                v.speak(spoken)
            }
        }
    }

    private fun toggleSummaryCard() {
        armAutoClose()
        if (summaryCard.visibility == View.VISIBLE) {
            summaryCard.visibility = View.GONE
        } else {
            showSummaryCard(dashboard)
        }
    }

    private fun showSummaryCard(cfg: HaDashboardConfig) {
        val lines = buildSummaryLines(cfg, System.currentTimeMillis(), ZoneId.systemDefault())
        showSummaryCardWithLines(lines)
    }

    private fun showSummaryCardWithLines(lines: List<String>) {
        summaryBody.text = if (lines.isEmpty()) {
            str(R.string.ha_daily_summary_empty)
        } else {
            lines.joinToString("\n")
        }
        summaryCard.visibility = View.VISIBLE
    }

    private fun dismissSummaryCard() {
        armAutoClose()
        summaryCard.visibility = View.GONE
        summaryDismissedDay = HaApplianceLog.dayKey(System.currentTimeMillis(), ZoneId.systemDefault())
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
            retryLabel = { s -> str(R.string.ha_reconnecting_in, s) },
            lastSuccessLabel = { hm -> str(R.string.ha_last_updated, hm) },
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
            batteryLabel = str(R.string.ha_guard_battery),
            plugOnLabel = str(R.string.ha_guard_plug_on),
            plugOffLabel = str(R.string.ha_guard_plug_off),
            plugUnknownLabel = str(R.string.ha_guard_plug_unknown),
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
        HaLocale.isChinese(HaLocale.pick(dashboard.language, Locale.getDefault()))

    private fun onButtonClick(btn: TextView, b: HaButton) {
        armAutoClose()
        if (!btn.isEnabled) return
        if (HaButtonState.needsConfirm(b)) {
            AlertDialog.Builder(activity)
                .setTitle(b.label)
                .setMessage(str(R.string.ha_confirm_run, b.label))
                .setPositiveButton(str(R.string.ha_confirm_ok)) { _, _ -> runButton(btn, b) }
                .setNegativeButton(str(R.string.ha_cancel), null)
                .show()
        } else {
            runButton(btn, b)
        }
    }

    private fun showButtonDetails(b: HaButton) {
        if (activity.isFinishing || activity.isDestroyed) return
        armAutoClose()
        val details = HaButtonDetails.format(b, lastStates, System.currentTimeMillis(), isZhLocale())
        if (!b.domain.equals("climate", ignoreCase = true)) {
            AlertDialog.Builder(activity)
                .setTitle(b.label)
                .setMessage(details)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(str(R.string.ha_details_refresh)) { _, _ -> refreshButtonDetails(b) }
                .setNegativeButton(str(R.string.ha_details_copy_id)) { _, _ -> copyButtonEntityIds(b) }
                .show()
            return
        }

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val detailsView = TextView(activity).apply {
            text = details
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        box.addView(detailsView)

        val tempRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnText = HaTheme.textOn(palette.idle, palette)
        val btnStroke = HaTheme.withAlpha(palette.text, 0x33)
        val minusBtn = TextView(activity).apply {
            text = "－"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(btnText)
            background = rounded(palette.idle, 8f, btnStroke)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val targetView = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val plusBtn = TextView(activity).apply {
            text = "＋"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(btnText)
            background = rounded(palette.idle, 8f, btnStroke)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        tempRow.addView(minusBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        tempRow.addView(targetView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tempRow.addView(plusBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        box.addView(tempRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })

        var adjusting = false
        fun updateClimateControls() {
            val entity = lastStates[b.entityId]
            val target = entity?.targetTemp
            val unit = entity?.unit?.ifBlank { "°C" } ?: "°C"
            val formatted = if (target != null) {
                HaButtonDetails.formatTargetTemp(target, unit)
            } else {
                str(R.string.ha_climate_target_unknown)
            }
            targetView.text = str(R.string.ha_climate_target_label, formatted)
            detailsView.text = HaButtonDetails.format(b, lastStates, System.currentTimeMillis(), isZhLocale())
            val enabled = target != null && config.hasToken && !adjusting
            minusBtn.isEnabled = enabled
            plusBtn.isEnabled = enabled
            minusBtn.alpha = if (enabled) 1f else 0.4f
            plusBtn.alpha = if (enabled) 1f else 0.4f
        }

        fun adjust(delta: Int) {
            armAutoClose()
            if (adjusting || !config.hasToken || io.isShutdown) return
            val entity = lastStates[b.entityId] ?: return
            val step = entity.targetStep ?: 1.0
            val next = HaApi.adjustTarget(entity.targetTemp, step, delta) ?: return
            adjusting = true
            updateClimateControls()
            val base = config.url
            val token = config.token
            io.execute {
                val res = HaApi.setTemperature(base, token, b.entityId, next)
                val refreshed = if (res.ok) {
                    val st = HaApi.getEntityState(base, token, b.entityId)
                    if (st.ok) HaApi.parseEntity(st.body) else null
                } else {
                    null
                }
                main.post {
                    adjusting = false
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (res.ok) {
                        val updatedEntity = refreshed ?: entity.copy(targetTemp = next)
                        lastStates = lastStates + (updatedEntity.entityId to updatedEntity)
                        applyButtonStates()
                        updateClimateControls()
                        refreshStatus()
                    } else {
                        updateClimateControls()
                        Toast.makeText(
                            activity,
                            str(R.string.ha_climate_target_set_failed, HaTexts.message(uiContext, res)),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }

        minusBtn.setOnClickListener { adjust(-1) }
        plusBtn.setOnClickListener { adjust(1) }
        updateClimateControls()

        AlertDialog.Builder(activity)
            .setTitle(b.label)
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(str(R.string.ha_details_refresh)) { _, _ -> refreshButtonDetails(b) }
            .setNegativeButton(str(R.string.ha_details_copy_id)) { _, _ -> copyButtonEntityIds(b) }
            .show()
    }

    private fun copyButtonEntityIds(b: HaButton) {
        val text = HaButtonDetails.copyText(b)
        if (text.isEmpty()) return
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("entity_id", text))
            Toast.makeText(activity, str(R.string.ha_details_copied), Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshButtonDetails(b: HaButton) {
        armAutoClose()
        if (!config.hasToken) {
            Toast.makeText(activity, str(R.string.ha_test_no_token), Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(activity, HaTexts.message(uiContext, firstError), Toast.LENGTH_LONG).show()
                }
                if (firstError == null || updated.isNotEmpty()) {
                    showButtonDetails(b)
                }
            }
        }
    }

    /** Handles appliance completion: logs, posts local notifications (even if TTS off / quiet), wakes if non-quiet, and speaks when allowed. Returns true if any finish event fired. */
    private fun announceFinished(
        states: List<HaEntity>,
        cfg: HaDashboardConfig,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val minuteOfDay = currentMinuteOfDay()
        val events = alerts.onPollEvents(states, cfg, config.ttsEnabled, minuteOfDay)
        if (events.isEmpty()) return false
        val byId = states.associateBy { it.entityId }
        val zone = ZoneId.systemDefault()
        for (ev in events) {
            applianceLog.record(ev.label, nowMs, zone)
            if (cfg.applianceNotify) {
                val cycleId = HaApplianceReminder.cycleIdFor(byId[ev.entityId], nowMs)
                HaNotifier.notifyFinished(
                    context = activity,
                    label = ev.label,
                    atMs = nowMs,
                    quiet = ev.quiet,
                    language = cfg.language,
                    entityId = ev.entityId,
                    cycleAtMs = cycleId,
                )
            }
        }
        saveApplianceLogAsync()
        if (events.any { !it.quiet } && HaPowerSave.shouldWakeOnEvent(cfg.quietHours, minuteOfDay)) {
            wakeFromPowerSave()
        }
        val toSpeak = events.filter { it.shouldSpeak }.map { it.phrase }
        if (toSpeak.isNotEmpty()) {
            val v = voice ?: HaVoice(activity).also { voice = it }
            toSpeak.forEachIndexed { i, text ->
                if (i == 0) v.speak(text) else main.postDelayed({ voice?.speak(text) }, 2500L * i)
            }
        }
        return true
    }

    private fun onApplianceTakenOut(payload: HaApplianceActionPayload) {
        if (activity.isFinishing || activity.isDestroyed) return
        val merged = LinkedHashMap(persistedAcks)
        val prev = merged[payload.entityId]
        if (prev == null || payload.cycleAtMs > prev) {
            merged[payload.entityId] = payload.cycleAtMs
            persistedAcks = merged
        }
        if (reminder.acknowledge(payload.entityId, payload.cycleAtMs)) {
            if (activeReminders.remove(payload.entityId) != null) {
                renderReminderCard()
            }
        }
    }

    private fun checkApplianceReminders(
        states: List<HaEntity>,
        cfg: HaDashboardConfig,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (cfg.applianceReminderMinutes <= 0) return
        val minuteOfDay = currentMinuteOfDay()
        val byId = states.associateBy { it.entityId }
        val leftFinished = activeReminders.keys.filter { id ->
            val raw = byId[id]?.state?.trim()?.lowercase(Locale.US).orEmpty()
            raw.isNotEmpty() && raw !in cfg.announceStates
        }
        if (leftFinished.isNotEmpty()) {
            leftFinished.forEach { activeReminders.remove(it) }
            renderReminderCard()
        }
        if (persistedAcks.isNotEmpty()) {
            reminder.applyAcknowledgements(persistedAcks)
        }
        val events = reminder.onStateEvents(states, cfg, nowMs, minuteOfDay)
        if (events.isEmpty()) return
        for (ev in events) {
            activeReminders[ev.entityId] = ev.message
            if (cfg.applianceNotify) {
                HaNotifier.notifyReminder(
                    context = activity,
                    label = ev.label,
                    message = ev.message,
                    atMs = nowMs,
                    quiet = false,
                    language = cfg.language,
                    entityId = ev.entityId,
                    cycleAtMs = ev.cycleAtMs,
                )
            }
        }
        renderReminderCard()
        if (config.ttsEnabled && !HaQuietHours.isQuiet(cfg.quietHours, minuteOfDay)) {
            val v = voice ?: HaVoice(activity).also { voice = it }
            events.forEachIndexed { i, ev ->
                if (i == 0) v.speak(ev.message) else main.postDelayed({ voice?.speak(ev.message) }, 2500L * i)
            }
        }
    }

    private fun renderReminderCard() {
        if (!::reminderCard.isInitialized) return
        if (activeReminders.isEmpty()) {
            reminderCard.visibility = View.GONE
        } else {
            reminderBody.text = activeReminders.values.joinToString("\n")
            reminderCard.visibility = View.VISIBLE
        }
    }

    private fun dismissReminderCard() {
        armAutoClose()
        activeReminders.clear()
        reminderCard.visibility = View.GONE
    }

    /**
     * Theme- and power-save-aware burn-in protection (see [HaBurnIn]).
     * Disabled (burn_in_shift=false) returns both the corner strip and panel container to (0, 0).
     */
    private fun applyBurnInShift() {
        val concreteTheme = HaTheme.concreteMode(effectiveThemeMode, isSystemNight())
        val epochMinute = System.currentTimeMillis() / 60_000L
        val plan = HaBurnIn.compute(dashboard.burnInShift, concreteTheme, powerSaveActive, epochMinute)
        val key = "${dashboard.burnInShift}:$concreteTheme:$powerSaveActive:${plan.cornerOffsetDp}:${plan.panelOffsetDp}"
        if (key == lastBurnInKey && epochMinute == lastShiftMinute) return
        lastBurnInKey = key
        lastShiftMinute = epochMinute
        val duration = if (dashboard.burnInShift) 4000L else 2000L
        corner.animate()
            .translationX(dp(plan.cornerOffsetDp.first).toFloat())
            .translationY(dp(plan.cornerOffsetDp.second).toFloat())
            .setDuration(duration)
            .start()
        panelContent?.animate()
            ?.translationX(dp(plan.panelOffsetDp.first).toFloat())
            ?.translationY(dp(plan.panelOffsetDp.second).toFloat())
            ?.setDuration(duration)
            ?.start()
    }

    private fun runButton(btn: TextView, b: HaButton) {
        armAutoClose()
        if (!btn.isEnabled) return
        if (!config.hasToken) {
            flash(btn, b, "✕ " + str(R.string.ha_no_token_short), palette.error)
            statusBar.text = str(R.string.ha_no_token_hint)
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
                    flash(btn, b, "✓ " + b.label, palette.ok)
                    if (config.ttsEnabled) speakResult(b, before)
                    if (HaApi.isToggleable(b.entityId)) {
                        main.postDelayed({ if (panelOpen) refreshStatus() }, 700)
                    } else {
                        main.postDelayed({ if (panelOpen) refreshStatus() }, 1500)
                    }
                } else {
                    flash(btn, b, "✕ " + HaTexts.message(uiContext, res), palette.error)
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
        btn.setTextColor(HaTheme.textOn(color, palette))
        btn.background = rounded(color, 14f, HaTheme.withAlpha(palette.text, 0x33))
        main.postDelayed({
            flashing -= btn
            btn.text = b.label
            applyButtonStates()
        }, 1800)
    }

    private fun runButtonHeadless(b: HaButton) {
        if (!config.hasToken || io.isShutdown) return
        val base = config.url
        val token = config.token
        val before = lastStates[b.entityId]?.state
        io.execute {
            val res = HaApi.callButton(base, token, b.entityId, b.action, before)
            main.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (res.ok) {
                    if (config.ttsEnabled) speakResult(b, before)
                    main.postDelayed({ if (panelOpen) refreshStatus() }, 700)
                } else {
                    Toast.makeText(activity, HaTexts.message(uiContext, res), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ---- Watchdog, memory guard, health dialog, widget & quick access ----

    private fun runWatchdogTick() {
        val nowMs = System.currentTimeMillis()
        if (dashboard.memoryGuard.enabled) {
            val pruned = climateHistory.prune(
                nowMs = nowMs,
                maxEntities = dashboard.memoryGuard.maxHistoryEntities,
                pinnedEntityIds = dashboard.climateSensors.toSet(),
            )
            if (pruned > 0) memoryTrimCount++
            val rt = Runtime.getRuntime()
            if (HaMemoryGuard.isHeapUnderPressure(rt.totalMemory(), rt.freeMemory(), rt.maxMemory())) {
                performAggressiveTrim()
            }
        }

        val realtimeEnabled = HaRealtimePolicy.shouldUseRealtime(dashboard.realtime, config.url)
        val decision = watchdog.evaluate(
            cfg = dashboard.watchdog,
            nowMs = nowMs,
            resumed = resumed,
            hasToken = config.hasToken,
            realtimeEnabled = realtimeEnabled,
            authInvalid = wsAuthInvalid,
            wsConnected = realtimeConnected,
            wsConnecting = wsClient != null && !realtimeConnected,
            wsConnectingSinceMs = wsConnectingSinceMs,
            wsReconnectScheduled = wsReconnectScheduled,
            lastWsEventAtMs = lastAnyWsEventAtMs,
            wsConnectedAtMs = wsConnectedAtMs,
            statusInFlight = statusInFlight,
            statusStartedAtMs = statusStartedAtMs,
        )
        when (decision.action) {
            HaWatchdogAction.REBUILD_WS -> {
                Log.w(TAG, "Watchdog rebuilding WebSocket: ${decision.reason}")
                stopRealtime()
                wsBackoff.reset()
                if (resumed && config.hasToken) startRealtime()
            }
            HaWatchdogAction.RESET_REFRESH -> {
                Log.w(TAG, "Watchdog resetting stuck REST refresh: ${decision.reason}")
                statusInFlight = false
                statusStartedAtMs = 0L
                statusGeneration++
                if (resumed && config.hasToken) refreshStatus()
            }
            HaWatchdogAction.REBUILD_WS_AND_REFRESH -> {
                Log.w(TAG, "Watchdog rebuilding WebSocket and refreshing: ${decision.reason}")
                if (statusInFlight) {
                    statusInFlight = false
                    statusStartedAtMs = 0L
                    statusGeneration++
                }
                stopRealtime()
                wsBackoff.reset()
                if (resumed && config.hasToken) {
                    startRealtime()
                    refreshStatus()
                }
            }
            HaWatchdogAction.NONE -> Unit
        }
        publishHealthSnapshot()
    }

    private fun performAggressiveTrim() {
        val nowMs = System.currentTimeMillis()
        var trimmed = false
        if (lastStates.isNotEmpty()) {
            val before = lastStates.size
            lastStates = HaMemoryGuard.trimStates(lastStates, dashboard, aggressive = true)
            if (lastStates.size < before) trimmed = true
        }
        val histLimit = (dashboard.memoryGuard.maxHistoryEntities / 2)
            .coerceAtLeast(HaMemoryGuard.MIN_MAX_HISTORY_ENTITIES)
        if (climateHistory.prune(nowMs, histLimit, dashboard.climateSensors.toSet()) > 0) {
            trimmed = true
        }
        if (!panelOpen && ::trendsContainer.isInitialized && trendsContainer.childCount > 0) {
            trendsContainer.removeAllViews()
            trendsDirtyWhilePowerSave = true
            trimmed = true
        }
        if (trimmed) {
            memoryTrimCount++
        }
        publishHealthSnapshot()
    }

    private fun buildHealthSnapshot(): HaHealthSnapshot {
        val rt = Runtime.getRuntime()
        val total = rt.totalMemory()
        val free = rt.freeMemory()
        val max = rt.maxMemory()
        val usedMb = ((total - free).coerceAtLeast(0L)) / (1024L * 1024L)
        val maxMb = max / (1024L * 1024L)
        return HaHealthSnapshot(
            wsMode = dashboard.realtime,
            wsConnected = realtimeConnected,
            wsConnecting = wsClient != null && !realtimeConnected,
            wsAuthInvalid = wsAuthInvalid,
            lastEventAtMs = lastAnyWsEventAtMs,
            recoveryCount = watchdog.recoveryCount,
            recentEvents = watchdog.recentEvents(),
            retainedEntities = lastStates.size,
            historyEntities = climateHistory.entities().size,
            trimCount = memoryTrimCount,
            usedMemoryMb = usedMb,
            maxMemoryMb = maxMb,
            memoryPercent = HaMemoryGuard.heapUsagePercent(total, free, max),
        )
    }

    private fun publishHealthSnapshot() {
        HaHealthMonitor.latestSnapshot = buildHealthSnapshot()
    }

    private fun openHealthDialog() {
        if (activity.isFinishing || activity.isDestroyed) return
        armAutoClose()
        val snap = buildHealthSnapshot()
        HaHealthMonitor.latestSnapshot = snap
        HaHealthDialog.show(
            activity = activity,
            snapshot = snap,
            languageConfig = dashboard.language,
            onReconnectNow = { manualReconnect() },
        )
    }

    private fun manualReconnect() {
        watchdog.onManualReconnect(System.currentTimeMillis())
        wsAuthInvalid = false
        statusInFlight = false
        statusStartedAtMs = 0L
        statusGeneration++
        backoff.reset()
        wsBackoff.reset()
        stopRealtime()
        if (resumed && config.hasToken) {
            startRealtime()
            refreshStatus()
        }
        publishHealthSnapshot()
        if (!activity.isFinishing && !activity.isDestroyed) {
            Toast.makeText(activity, str(R.string.ha_health_reconnecting), Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestPinWidget() {
        armAutoClose()
        val ok = HaDashboardWidget.requestPin(activity)
        val msg = if (ok) str(R.string.ha_widget_pin_requested) else str(R.string.ha_widget_pin_unsupported)
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    }

    private fun syncQuickAccessAndWidget(urgent: Boolean) {
        HaQuickAccess.syncNotification(activity, dashboard)
        HaQuickAccess.syncLauncherShortcuts(activity, dashboard)
        updateWidgetSnapshot(
            connected = realtimeConnected || (lastErrorText.isEmpty() && lastStates.isNotEmpty()),
            cfg = dashboard,
            urgent = urgent,
        )
    }

    private fun updateWidgetSnapshot(
        connected: Boolean,
        cfg: HaDashboardConfig,
        urgent: Boolean,
    ) {
        if (io.isShutdown) return
        val nowMs = System.currentTimeMillis()
        val next = HaWidgetSnapshot.build(
            states = lastStates.values.toList(),
            cfg = cfg,
            connected = connected,
            nowMs = nowMs,
            offlineLabel = HaTexts.sensorOffline(uiContext),
            minuteOfDay = currentMinuteOfDay(),
            systemNight = isSystemNight(),
        )
        if (!HaWidgetSnapshot.shouldPushUpdate(lastWidgetSnapshot, next, lastWidgetPushAtMs, nowMs, urgent)) {
            return
        }
        lastWidgetSnapshot = next
        lastWidgetPushAtMs = nowMs
        val appCtx = activity.applicationContext
        val snapFile = HaWidgetSnapshot.file(appCtx)
        io.execute {
            if (!cfg.widget.enabled || cfg.widget.privacy) {
                if (!HaWidgetSnapshot.delete(snapFile)) {
                    Log.w(TAG, "Failed to delete HA widget snapshot")
                }
            } else {
                if (!HaWidgetSnapshot.save(snapFile, next)) {
                    Log.w(TAG, "Failed to save HA widget snapshot")
                }
            }
            HaDashboardWidget.pushUpdate(appCtx)
        }
    }

    /** Test-only entry point to populate deterministic demo state without network I/O or dialogs. */
    internal fun applyDemoStateForTest(
        states: List<HaEntity>,
        historySamples: Map<String, List<HaSample>> = emptyMap(),
        live: Boolean = true,
    ) {
        if (historySamples.isNotEmpty()) {
            climateHistory.merge(historySamples)
        }
        lastStates = states.associateBy { it.entityId }
        realtimeConnected = live
        lastErrorText = ""
        lastErrorTransient = false
        showingCached = false
        panel.visibility = View.VISIBLE
        panel.bringToFront()
        corner.visibility = View.GONE
        dimScrim.visibility = View.GONE
        flushUiRedraw(force = true, cfg = dashboard)
    }

    companion object {
        private const val TAG = "HaOverlay"
        const val IDLE_CLOSE_MS = 60_000L
        const val POLL_MS = 60_000L
        private const val HISTORY_SAVE_INTERVAL_MS = 10L * 60L * 1000L
        private const val BACKFILL_COOLDOWN_MS = 60L * 60L * 1000L
    }
}
