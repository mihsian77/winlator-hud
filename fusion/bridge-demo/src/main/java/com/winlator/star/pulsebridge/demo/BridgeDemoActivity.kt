package com.winlator.star.pulsebridge.demo

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.winlator.star.pulsebridge.PulseFusionHud

/**
 * Standalone harness for pulse-bridge: a fake XServerView with getRenderer().getContentRect(Rect)
 * (16:9-ish content rect inside the physical screen), tiny Choreographer game loop feeding
 * PulseFusionHud.recordFrame(), and the bridge's init / prefs restore path.
 */
class BridgeDemoActivity : Activity() {
    private lateinit var game: FakeGameView
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            PulseFusionHud.recordFrame()
            game.invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        game = FakeGameView(this)
        val root = FrameLayout(this)
        root.addView(game, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        PulseFusionHud.setGameInfo("DXVK 2.4", "1280x720", "Wine 10.10 (Custom)")
        PulseFusionHud.setContentView(game)
        // No unconditional setFormPreset() here: init() restores the size/lock/position saved
        // by tap-cycling in the previous session (the host calls setFormPreset only to seed a
        // container's configured HUD mode).
        PulseFusionHud.init(this)
    }

    override fun onResume() {
        super.onResume()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onPause() {
        super.onPause()
        Choreographer.getInstance().removeFrameCallback(frame)
    }

    override fun onDestroy() {
        PulseFusionHud.release()
        super.onDestroy()
    }

    /** Fake XServerView: public getRenderer() -> Renderer.getContentRect(Rect). */
    class FakeGameView(context: android.content.Context) : View(context) {
        private val renderer = Renderer()
        private val bg = Paint()
        private val content = Paint()
        private val bar = Paint().apply { color = Color.BLACK }
        private val t0 = SystemClock.uptimeMillis()

        fun getRenderer(): Renderer = renderer

        inner class Renderer {
            fun getContentRect(out: Rect) {
                val h = height
                val w = width
                if (w <= 0 || h <= 0) { out.setEmpty(); return }
                val cw = (h * 16f / 9f).toInt().coerceAtMost(w)
                val left = (w - cw) / 2
                out.set(left, 0, left + cw, h)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val t = ((SystemClock.uptimeMillis() - t0) % 8000L) / 8000f
            bg.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                Color.rgb(22, 34, 58), Color.rgb(56, 26, 70), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
            val r = Rect()
            renderer.getContentRect(r)
            canvas.drawRect(0f, 0f, r.left.toFloat(), height.toFloat(), bar)
            canvas.drawRect(r.right.toFloat(), 0f, width.toFloat(), height.toFloat(), bar)
            content.color = Color.rgb((40 + 40 * t).toInt(), (80 + 30 * t).toInt(), 130)
            canvas.drawRect(r.left + 8f, r.top + 8f, r.right - 8f, r.bottom - 8f, content)
            content.color = Color.argb(220, 255, 255, 255)
            content.textSize = 44f
            canvas.drawText("FAKE CONTENT RECT ${r.width()}x${r.height()}", r.left + 48f, r.bottom - 48f, content)
        }
    }
}
