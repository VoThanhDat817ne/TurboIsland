package com.turboisland

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class AutoClickController(
    private val ctx: Context,
    private val wm: WindowManager
) {
    private data class TargetHolder(
        val view: TextView,
        val lp: WindowManager.LayoutParams
    )

    private val handler = Handler(Looper.getMainLooper())
    private val targets = mutableListOf<TargetHolder>()
    private var controlBar: LinearLayout? = null
    private var barParams: WindowManager.LayoutParams? = null

    private lateinit var playBtn: TextView
    private lateinit var modeBtn: TextView
    private lateinit var addBtn: TextView
    private lateinit var remBtn: TextView
    private lateinit var speedBtn: TextView

    var isVisible: Boolean = false
        private set
    var isClicking: Boolean = false
        private set

    private var mode: Int = Prefs.AC_MODE_SINGLE
    private var intervalMs: Long = 150L
    private var currentIdx = 0

    private val clickRunnable = object : Runnable {
        override fun run() {
            if (!isClicking || targets.isEmpty()) return
            val holder = targets[currentIdx % targets.size]
            val loc = IntArray(2)
            holder.view.getLocationOnScreen(loc)
            val cx = loc[0] + holder.view.width / 2f
            val cy = loc[1] + holder.view.height / 2f
            TurboAccessibilityService.performTap(cx, cy, 30L)
            currentIdx = (currentIdx + 1) % targets.size
            handler.postDelayed(this, intervalMs)
        }
    }

    fun show() {
        if (isVisible) return
        mode = Prefs.getAutoClickMode(ctx)
        intervalMs = Prefs.getAutoClickIntervalMs(ctx)
        isVisible = true
        buildControlBar()
        addTarget(0)
        if (mode == Prefs.AC_MODE_MULTI) {
            addTarget(1)
        }
        updateControlUi()
        IslandBus.onAutoClickStateChanged?.invoke(true)
    }

    fun hide() {
        stopClicking()
        targets.forEach { runCatching { wm.removeView(it.view) } }
        targets.clear()
        controlBar?.let { runCatching { wm.removeView(it) } }
        controlBar = null
        barParams = null
        isVisible = false
        IslandBus.onAutoClickStateChanged?.invoke(false)
    }

    fun getPrimaryTargetCenter(): Pair<Float, Float>? {
        val first = targets.firstOrNull() ?: return null
        val loc = IntArray(2)
        first.view.getLocationOnScreen(loc)
        return (loc[0] + first.view.width / 2f) to (loc[1] + first.view.height / 2f)
    }

    private fun buildControlBar() {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundBg("#E60B0F17", 18, "#00E5A0", 1)
            setPadding(dp(7), dp(8), dp(7), dp(8))
        }

        val dragHandle = TextView(ctx).apply {
            text = "≡"
            textSize = 14f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), dp(4))
        }

        playBtn = barIconBtn("▶", "#00E5A0") { toggleClicking() }
        modeBtn = barSmallBtn("1Đ") { toggleMode() }
        addBtn = barIconBtn("+", "#FFFFFF") {
            if (!isClicking && targets.size < 10) {
                addTarget(targets.size)
            }
        }
        remBtn = barIconBtn("−", "#CBD5E1") {
            if (!isClicking && targets.size > 1) {
                val last = targets.removeAt(targets.lastIndex)
                runCatching { wm.removeView(last.view) }
            }
        }
        speedBtn = barSmallBtn("${intervalMs}ms") { cycleSpeed() }
        val closeBtn = barIconBtn("✕", "#FF4D6A") { hide() }

        bar.addView(dragHandle)
        bar.addView(playBtn, lpTop(2))
        bar.addView(modeBtn, lpTop(6))
        bar.addView(addBtn, lpTop(4))
        bar.addView(remBtn, lpTop(2))
        bar.addView(speedBtn, lpTop(6))
        bar.addView(closeBtn, lpTop(6))

        val lp = WindowManager.LayoutParams(
            WRAP_CONTENT,
            WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(10)
            y = (ctx.resources.displayMetrics.heightPixels / 3).coerceAtLeast(dp(80))
        }

        attachDrag(dragHandle, lp, bar)
        wm.addView(bar, lp)
        controlBar = bar
        barParams = lp
    }

    private fun addTarget(index: Int) {
        val dm = ctx.resources.displayMetrics
        val size = dp(44)
        val offset = index * dp(54)
        val startX = ((dm.widthPixels / 2) - (size / 2) + offset - dp(26)).coerceIn(dp(20), dm.widthPixels - size - dp(20))
        val startY = ((dm.heightPixels / 2) - (size / 2)).coerceIn(dp(60), dm.heightPixels - size - dp(40))

        val tv = TextView(ctx).apply {
            text = "${index + 1}"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = targetCircleBg(false)
        }

        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        attachDrag(tv, lp, tv)
        wm.addView(tv, lp)
        targets.add(TargetHolder(tv, lp))
    }

    private fun toggleMode() {
        if (isClicking) {
            Toast.makeText(ctx, "Hãy dừng Auto Click trước khi đổi chế độ", Toast.LENGTH_SHORT).show()
            return
        }
        mode = if (mode == Prefs.AC_MODE_SINGLE) Prefs.AC_MODE_MULTI else Prefs.AC_MODE_SINGLE
        Prefs.setAutoClickMode(ctx, mode)
        if (mode == Prefs.AC_MODE_SINGLE) {
            while (targets.size > 1) {
                val last = targets.removeAt(targets.lastIndex)
                runCatching { wm.removeView(last.view) }
            }
        } else if (targets.size < 2) {
            addTarget(targets.size)
        }
        updateControlUi()
    }

    private fun cycleSpeed() {
        val steps = longArrayOf(60L, 100L, 150L, 300L, 600L, 1000L, 2000L)
        val next = steps.firstOrNull { it > intervalMs } ?: steps.first()
        intervalMs = next
        Prefs.setAutoClickIntervalMs(ctx, intervalMs)
        updateControlUi()
    }

    private fun toggleClicking() {
        if (isClicking) {
            stopClicking()
        } else {
            if (!TurboAccessibilityService.isConnected) {
                Toast.makeText(ctx, "Hãy bật dịch vụ Trợ năng (Accessibility) cho TurboIsland để Auto Click", Toast.LENGTH_LONG).show()
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            if (targets.isEmpty()) addTarget(0)
            isClicking = true
            currentIdx = 0
            setTargetsTouchable(false)
            updateControlUi()
            handler.post(clickRunnable)
        }
    }

    private fun stopClicking() {
        isClicking = false
        handler.removeCallbacks(clickRunnable)
        setTargetsTouchable(true)
        if (isVisible) updateControlUi()
    }

    private fun setTargetsTouchable(touchable: Boolean) {
        targets.forEach { holder ->
            holder.lp.flags = if (touchable) {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            } else {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            }
            holder.view.alpha = if (touchable) 1.0f else 0.45f
            holder.view.background = targetCircleBg(!touchable)
            runCatching { wm.updateViewLayout(holder.view, holder.lp) }
        }
    }

    private fun updateControlUi() {
        if (!isVisible) return
        playBtn.text = if (isClicking) "⏸" else "▶"
        playBtn.setTextColor(Color.parseColor(if (isClicking) "#FBBF24" else "#00E5A0"))
        val multi = mode == Prefs.AC_MODE_MULTI
        modeBtn.text = if (multi) "N-Đ" else "1-Đ"
        addBtn.visibility = if (multi) View.VISIBLE else View.GONE
        remBtn.visibility = if (multi) View.VISIBLE else View.GONE
        speedBtn.text = if (intervalMs >= 1000L) "${intervalMs / 1000}s" else "${intervalMs}m"
    }

    private fun attachDrag(handle: View, lp: WindowManager.LayoutParams, root: View) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val slop = dp(4)

        handle.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) {
                        val dm = ctx.resources.displayMetrics
                        val w = root.width.coerceAtLeast(dp(40))
                        val h = root.height.coerceAtLeast(dp(40))
                        lp.x = (startX + dx).coerceIn(0, (dm.widthPixels - w).coerceAtLeast(0))
                        lp.y = (startY + dy).coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(root, lp) }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun targetCircleBg(active: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor(if (active) "#4400E5A0" else "#66111827"))
        setStroke(dp(2), Color.parseColor(if (active) "#00E5A0" else "#38BDF8"))
    }

    private fun barIconBtn(symbol: String, color: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = symbol
        textSize = 17f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.parseColor(color))
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setOnClickListener { onClick() }
    }

    private fun barSmallBtn(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 10f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.parseColor("#CBD5E1"))
        gravity = Gravity.CENTER
        background = roundBg("#1E293B", 8, "#334155", 1)
        setPadding(dp(6), dp(4), dp(6), dp(4))
        setOnClickListener { onClick() }
    }

    private fun roundBg(fill: String, radiusDp: Int, stroke: String, strokeDp: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(fill))
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), Color.parseColor(stroke))
    }

    private fun lpTop(topDp: Int) = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
        topMargin = dp(topDp)
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
}
