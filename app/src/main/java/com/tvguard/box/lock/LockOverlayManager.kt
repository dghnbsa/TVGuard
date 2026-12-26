package com.tvguard.box.lock

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.tvguard.box.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LockOverlayManager(
    private val context: Context,
    private val onParentPinVerified: () -> Unit,
    private val pinValidator: (String) -> Boolean
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var lockView: View? = null
    private var titleView: TextView? = null
    private var messageView: TextView? = null
    private var subInfoView: TextView? = null
    private var clockView: TextView? = null
    private var pinContainer: LinearLayout? = null
    private var pinDisplayView: TextView? = null
    private var pinErrorView: TextView? = null
    private var unlockBtn: Button? = null
    private var enteredPin = StringBuilder()

    private var bannerView: View? = null
    private var bannerDismissRunnable: Runnable? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var clockRunnable: Runnable? = null

    val isShowing: Boolean
        get() = lockView != null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun showLock(title: String, message: String, subInfo: String) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post

            if (lockView != null) {
                titleView?.text = title
                messageView?.text = message
                subInfoView?.text = subInfo
                return@post
            }

            requestExclusiveAudioFocus()
            enteredPin.clear()

            val root = buildLockView(title, message, subInfo)
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE
            ).apply {
                gravity = Gravity.CENTER
            }

            try {
                windowManager.addView(root, params)
                lockView = root
                unlockBtn?.requestFocus()
                startClockTicker()
            } catch (_: Exception) {
                lockView = null
            }
        }
    }

    fun hideLock() {
        mainHandler.post {
            stopClockTicker()
            abandonExclusiveAudioFocus()
            lockView?.let { v ->
                try {
                    windowManager.removeViewImmediate(v)
                } catch (_: Exception) {
                    try {
                        windowManager.removeView(v)
                    } catch (_: Exception) {
                    }
                }
            }
            lockView = null
            titleView = null
            messageView = null
            subInfoView = null
            clockView = null
            pinContainer = null
            pinDisplayView = null
            pinErrorView = null
            unlockBtn = null
            enteredPin.clear()
        }
    }

    fun showBannerMessage(text: String, durationMs: Long = 10_000L, isWarning: Boolean = false) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post
            dismissBannerInternal()

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(14), dp(24), dp(14))
                background = GradientDrawable().apply {
                    setColor(if (isWarning) Color.parseColor("#E6B45309") else Color.parseColor("#E60284C7"))
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(2), Color.parseColor("#F8FAFC"))
                }
            }

            val tv = TextView(context).apply {
                this.text = text
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.DEFAULT_BOLD
            }
            container.addView(tv)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(32)
            }

            try {
                windowManager.addView(container, params)
                bannerView = container
                val runnable = Runnable { dismissBannerInternal() }
                bannerDismissRunnable = runnable
                mainHandler.postDelayed(runnable, durationMs)
            } catch (_: Exception) {
            }
        }
    }

    private fun dismissBannerInternal() {
        bannerDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        bannerDismissRunnable = null
        bannerView?.let { v ->
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Exception) {
            }
        }
        bannerView = null
    }

    private fun buildLockView(title: String, message: String, subInfo: String): View {
        val root = object : LinearLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                // Swallow Back/Menu/Escape keys so child cannot dismiss overlay
                if (event.keyCode == KeyEvent.KEYCODE_BACK ||
                    event.keyCode == KeyEvent.KEYCODE_ESCAPE ||
                    event.keyCode == KeyEvent.KEYCODE_MENU
                ) {
                    if (event.action == KeyEvent.ACTION_UP && pinContainer?.visibility == View.VISIBLE) {
                        pinContainer?.visibility = View.GONE
                        enteredPin.clear()
                        updatePinDisplay()
                        unlockBtn?.requestFocus()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(dp(48), dp(36), dp(48), dp(36))
            isFocusable = true
            isFocusableInTouchMode = true
        }

        val clock = TextView(context).apply {
            text = currentClockText()
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
        }
        clockView = clock
        root.addView(clock)

        val icon = TextView(context).apply {
            text = "🔒"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(8))
        }
        root.addView(icon)

        val titleTv = TextView(context).apply {
            text = title
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        titleView = titleTv
        root.addView(titleTv)

        val msgTv = TextView(context).apply {
            text = message
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(10))
        }
        messageView = msgTv
        root.addView(msgTv)

        val subTv = TextView(context).apply {
            text = subInfo
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(24))
        }
        subInfoView = subTv
        root.addView(subTv)

        val pinToggleBtn = Button(context).apply {
            text = "Mở khoá bằng mã PIN phụ huynh"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = ContextCompat.getDrawable(context, R.drawable.bg_tv_button)
            setPadding(dp(24), dp(12), dp(24), dp(12))
            isFocusable = true
            isFocusableInTouchMode = false
            setOnClickListener {
                if (pinContainer?.visibility == View.VISIBLE) {
                    pinContainer?.visibility = View.GONE
                    enteredPin.clear()
                    updatePinDisplay()
                } else {
                    pinContainer?.visibility = View.VISIBLE
                    pinErrorView?.text = ""
                    enteredPin.clear()
                    updatePinDisplay()
                    pinContainer?.getChildAt(2)?.requestFocus()
                }
            }
        }
        unlockBtn = pinToggleBtn
        root.addView(pinToggleBtn)

        // Built-in D-pad PIN keypad (no keyboard needed on TV)
        val pinBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(20), dp(16), dp(20), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(16)
            }
            background = ContextCompat.getDrawable(context, R.drawable.bg_tv_card)
        }
        pinContainer = pinBox

        val pinDisp = TextView(context).apply {
            text = "Nhập mã PIN: _ _ _ _"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        pinDisplayView = pinDisp
        pinBox.addView(pinDisp)

        val pinErr = TextView(context).apply {
            text = ""
            setTextColor(Color.parseColor("#EF4444"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        pinErrorView = pinErr
        pinBox.addView(pinErr)

        val grid = GridLayout(context).apply {
            columnCount = 6
            rowCount = 2
        }

        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "⌫", "OK")
        for (label in keys) {
            val keyBtn = Button(context).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                background = ContextCompat.getDrawable(context, R.drawable.bg_tv_button)
                isFocusable = true
                layoutParams = GridLayout.LayoutParams().apply {
                    width = dp(64)
                    height = dp(48)
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                setOnClickListener {
                    when (label) {
                        "⌫" -> {
                            if (enteredPin.isNotEmpty()) {
                                enteredPin.deleteCharAt(enteredPin.length - 1)
                            }
                            pinErrorView?.text = ""
                            updatePinDisplay()
                        }
                        "OK" -> {
                            val candidate = enteredPin.toString()
                            if (pinValidator(candidate)) {
                                hideLock()
                                onParentPinVerified()
                            } else {
                                pinErrorView?.text = "Sai mã PIN! Vui lòng thử lại."
                                enteredPin.clear()
                                updatePinDisplay()
                            }
                        }
                        else -> {
                            if (enteredPin.length < 8) {
                                enteredPin.append(label)
                                pinErrorView?.text = ""
                                updatePinDisplay()
                            }
                        }
                    }
                }
            }
            grid.addView(keyBtn)
        }
        pinBox.addView(grid)
        root.addView(pinBox)

        return root
    }

    private fun updatePinDisplay() {
        val masked = if (enteredPin.isEmpty()) "_ _ _ _" else "• ".repeat(enteredPin.length).trim()
        pinDisplayView?.text = "Nhập mã PIN: $masked"
    }

    private fun currentClockText(): String {
        val fmt = SimpleDateFormat("HH:mm  •  EEEE, dd/MM/yyyy", Locale("vi", "VN"))
        return fmt.format(Date())
    }

    private fun startClockTicker() {
        stopClockTicker()
        val r = object : Runnable {
            override fun run() {
                clockView?.text = currentClockText()
                mainHandler.postDelayed(this, 15_000L)
            }
        }
        clockRunnable = r
        mainHandler.postDelayed(r, 15_000L)
    }

    private fun stopClockTicker() {
        clockRunnable?.let { mainHandler.removeCallbacks(it) }
        clockRunnable = null
    }

    private fun requestExclusiveAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun abandonExclusiveAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }
}
