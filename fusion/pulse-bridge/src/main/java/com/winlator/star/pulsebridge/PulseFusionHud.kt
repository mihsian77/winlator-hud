package com.winlator.star.pulsebridge

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.winlator.star.container.Container
import com.winlator.star.ui.theme.AppThemeState
import com.winlator.star.widget.FpsCounter
import com.winlator.star.widget.fusionhud.FusionHudView
import com.winlator.star.widget.fusionhud.FusionSize
import kotlin.math.roundToInt

/**
 * Winlator Pulse host bridge for the upstream FusionHUD view.
 *
 * Keeps the GPLv3 FusionHUD library isolated in this repository and gives the Pulse host a
 * drop-in surface shaped like the built-in WinlatorHUD: init / release / recordFrame /
 * setContentView / setFormPreset / setVisibilityGate.  It adds what upstream FusionHUD
 * intentionally leaves to the host: content-rect anchoring, prefs, a drawer visibility gate,
 * and the Winlator frame tick -> FpsCounter.
 *
 * Standalone bridge module for wiring FusionHUD into the Pulse host; not integrated into the Pulse
 * app tree yet.
 */
object PulseFusionHud {
    const val FORM_HANDHELD = 0
    const val FORM_CAPSULE = 1
    const val FORM_RAIL = 2
    const val FORM_DIAGNOSTIC = 3

    const val CREDIT =
        "FusionHUD © The412Banner — https://github.com/The412Banner/FusionHUD (GPL-3.0 + §7(b) attribution)"

    private const val PREFS = "winlator_hud_fusion"
    private const val KEY_SIZE = "hudSize"
    private const val KEY_LOCKED = "hudLocked"
    private const val KEY_POS_USER = "posFromUser"
    private const val KEY_POS_X = "posX"
    private const val KEY_POS_Y = "posY"

    private const val SAMPLE_MS = 500L

    fun interface VisibilityGate {
        fun shouldHide(): Boolean
    }

    private var running = false
    private var activity: Activity? = null
    private var prefs: SharedPreferences? = null
    private var stage: FrameLayout? = null
    private var hud: FusionHudView? = null
    private var fpsCounter: FpsCounter? = null
    private var contentView: View? = null
    private var gate: VisibilityGate? = null

    private var engineLabel = ""
    private var resolutionLabel = ""
    private var wineVersion = ""

    private var sizeToken = FusionSize.FULL.token
    private var locked = false
    private var posFromUser = false
    private var posX = 0f
    private var posY = 0f

    private val contentRect = Rect()
    private var contentRectValid = false

    private val handler = Handler(Looper.getMainLooper())
    private val sampleLoop = object : Runnable {
        override fun run() {
            if (!running) return
            tickLayout()
            handler.postDelayed(this, SAMPLE_MS)
        }
    }

    /** Attach the FusionHUD to the Activity decor. Safe to call repeatedly. */
    @JvmStatic
    fun init(activity: Activity): Boolean {
        if (running) return false
        val decor = activity.window?.decorView as? FrameLayout ?: return false
        this.activity = activity
        prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { sp ->
            sizeToken = normalizeToken(sp.getString(KEY_SIZE, FusionSize.FULL.token))
            locked = sp.getBoolean(KEY_LOCKED, false)
            posFromUser = sp.getBoolean(KEY_POS_USER, false)
            posX = sp.getFloat(KEY_POS_X, 0f)
            posY = sp.getFloat(KEY_POS_Y, 0f)
        }
        val counter = FpsCounter()
        fpsCounter = counter
        val view = FusionHudView(activity)
        view.setFpsCounter(counter)
        view.setOnSizeCycledListener { token ->
            sizeToken = normalizeToken(token)
            // The single-line Bar size needs ~70% scale to fit a 2240px-wide 16:9 content rect
            // on a 560dpi screen; the other sizes stay at 100%.
            applyConfig()
            savePrefs()
            view.post { settlePosition() }
        }
        view.setOnLockChangedListener { isLocked ->
            locked = isLocked
            savePrefs()
        }
        view.setOnMovedListener { x, y ->
            if (locked) return@setOnMovedListener
            posX = x
            posY = y
            posFromUser = true
            clampIntoContent()
            applyPos()
            savePrefs()
        }
        view.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) view.post { settlePosition() }
        }
        val overlay = FrameLayout(activity)
        overlay.clipChildren = false
        overlay.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        decor.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        stage = overlay
        hud = view
        running = true
        applyLabels()
        applyConfig()
        handler.post(sampleLoop)
        view.post { tickLayout() }
        return true
    }

    @JvmStatic
    fun release() {
        if (!running && hud == null && stage == null) return
        running = false
        handler.removeCallbacks(sampleLoop)
        hud?.let { v ->
            v.setOnSizeCycledListener(null)
            v.setOnLockChangedListener(null)
            v.setOnMovedListener(null)
        }
        stage?.let { s ->
            (s.parent as? ViewGroup)?.removeView(s)
        }
        stage = null
        hud = null
        fpsCounter = null
        contentView = null
        gate = null
        activity = null
        prefs = null
        contentRectValid = false
        contentRect.setEmpty()
    }

    @JvmStatic
    fun isRunning(): Boolean = running

    /** Tick once per presented frame from the renderer thread. */
    @JvmStatic
    fun recordFrame() {
        fpsCounter?.tick()
    }

    @JvmStatic
    fun setGameInfo(engine: String?, resolution: String?, wine: String?) {
        engineLabel = engine ?: ""
        resolutionLabel = resolution ?: ""
        wineVersion = wine ?: ""
        applyLabels()
    }

    /** XServerView: the renderer's content rect is read by reflection, like WinlatorHUD does. */
    @JvmStatic
    fun setContentView(v: View?) {
        contentView = v
        contentRectValid = false
        if (running) hud?.post { tickLayout() }
    }

    @JvmStatic
    fun setVisibilityGate(gate: VisibilityGate?) {
        this.gate = gate
        if (running) tickLayout()
    }

    /** Pulse container HUD modes 3..6 -> closest FusionHUD size preset (tap still cycles all six). */
    @JvmStatic
    fun setFormPreset(form: Int) {
        sizeToken = when (form) {
            FORM_CAPSULE -> FusionSize.PILL.token
            FORM_RAIL -> FusionSize.BAR.token
            FORM_DIAGNOSTIC -> FusionSize.MEGA.token
            else -> FusionSize.FULL.token
        }
        applyConfig()
        savePrefs()
        hud?.post { settlePosition() }
    }

    @JvmStatic
    fun setAccent(argb: Int) {
        AppThemeState.setCurrentAccentArgb(argb)
        hud?.invalidate()
    }

    @JvmStatic
    fun getSizeToken(): String = sizeToken

    private fun applyLabels() {
        val v = hud ?: return
        v.setEngineLabel(engineLabel)
        v.setWineVersion(wineVersion)
    }

    private fun applyConfig() {
        val v = hud ?: return
        val scale = if (sizeToken == FusionSize.BAR.token) 70 else 100
        val cfg = Container.DEFAULT_FPS_COUNTER_CONFIG
            .replace(Regex("hudSize=[^,]*"), "hudSize=" + sizeToken)
            .replace(Regex("hudScale=[^,]*"), "hudScale=" + scale)
            .replace(Regex("hudLocked=[^,]*"), "hudLocked=" + if (locked) "1" else "0") +
            ",showGpuTemp=1,showFPSGraph=1,showBatteryTemp=1"
        v.applyConfig(cfg)
    }

    private fun tickLayout() {
        val v = hud ?: return
        val hide = gate?.shouldHide() == true
        val wanted = if (hide) View.INVISIBLE else View.VISIBLE
        if (v.visibility != wanted) v.visibility = wanted
        val changed = computeContentRect()
        if (changed) {
            if (!posFromUser) anchorDefault() else {
                clampIntoContent()
                applyPos()
            }
        } else if (posFromUser) {
            clampIntoContent()
            applyPos()
        } else if (contentRectValid) {
            // First measure may complete after the first content-rect pass.
            if (posX == 0f && posY == 0f) anchorDefault()
        }
    }

    private fun computeContentRect(): Boolean {
        val cv = contentView ?: return false
        if (cv.width <= 0 || cv.height <= 0) return false
        val local = Rect()
        try {
            val renderer = cv.javaClass.getMethod("getRenderer").invoke(cv)
            if (renderer != null) {
                renderer.javaClass.getMethod("getContentRect", Rect::class.java).invoke(renderer, local)
            }
        } catch (_: Throwable) {
        }
        if (local.width() <= 0 || local.height() <= 0) local.set(0, 0, cv.width, cv.height)
        val cvLoc = IntArray(2)
        cv.getLocationOnScreen(cvLoc)
        val st = stage ?: return false
        val stLoc = IntArray(2)
        st.getLocationOnScreen(stLoc)
        val next = Rect(
            cvLoc[0] - stLoc[0] + local.left,
            cvLoc[1] - stLoc[1] + local.top,
            cvLoc[0] - stLoc[0] + local.right,
            cvLoc[1] - stLoc[1] + local.bottom
        )
        if (next.width() <= 0 || next.height() <= 0) return false
        val changed = !contentRectValid || contentRect != next
        contentRect.set(next)
        contentRectValid = true
        return changed
    }

    private fun settlePosition() {
        if (!contentRectValid) computeContentRect()
        if (!contentRectValid) return
        if (!posFromUser) anchorDefault() else {
            clampIntoContent()
            applyPos()
        }
    }

    private fun anchorDefault() {
        val v = hud ?: return
        if (!contentRectValid || v.width <= 0 || v.height <= 0) return
        val w = v.width.toFloat()
        val h = v.height.toFloat()
        val margin = dp(12)
        when (sizeToken) {
            FusionSize.PILL.token -> {
                posX = contentRect.left + (contentRect.width() - w) / 2f
                posY = contentRect.top + dp(10)
            }
            FusionSize.BAR.token -> {
                posX = contentRect.left + (contentRect.width() - w) / 2f
                posY = contentRect.bottom - h - margin
            }
            else -> {
                posX = contentRect.left + margin
                posY = contentRect.top + margin
            }
        }
        clampIntoContent()
        applyPos()
    }

    private fun clampIntoContent() {
        val v = hud ?: return
        if (!contentRectValid || v.width <= 0 || v.height <= 0) return
        val minX = contentRect.left.toFloat()
        val maxX = maxOf(minX, contentRect.right - v.width.toFloat())
        val minY = contentRect.top.toFloat()
        val maxY = maxOf(minY, contentRect.bottom - v.height.toFloat())
        posX = posX.coerceIn(minX, maxX)
        posY = posY.coerceIn(minY, maxY)
    }

    private fun applyPos() {
        val v = hud ?: return
        v.translationX = posX
        v.translationY = posY
    }

    private fun dp(v: Int): Float = v * (activity?.resources?.displayMetrics?.density ?: 1f)

    private fun savePrefs() {
        prefs?.edit()
            ?.putString(KEY_SIZE, sizeToken)
            ?.putBoolean(KEY_LOCKED, locked)
            ?.putBoolean(KEY_POS_USER, posFromUser)
            ?.putFloat(KEY_POS_X, posX)
            ?.putFloat(KEY_POS_Y, posY)
            ?.apply()
    }

    private fun normalizeToken(token: String?): String =
        FusionSize.from(token).token
}
