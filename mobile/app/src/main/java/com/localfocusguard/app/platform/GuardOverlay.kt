package com.localfocusguard.app.platform

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.localfocusguard.app.R

/**
 * Overlay toàn màn hình khi ở PENALIZED (cần quyền SYSTEM_ALERT_WINDOW).
 * Thiếu quyền hoặc WindowManager lỗi → bỏ qua an toàn, không crash; coordinator chuyển sang
 * fallback notification/Home.
 */
object GuardOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var container: LinearLayout? = null
    private var titleView: TextView? = null
    private var messageView: TextView? = null
    private var windowManager: WindowManager? = null

    @Volatile
    var isShowing: Boolean = false
        private set

    fun show(context: Context, title: String, message: String, onReturn: () -> Unit) {
        val app = context.applicationContext
        mainHandler.post {
            try {
                if (!Settings.canDrawOverlays(app)) {
                    isShowing = false
                    return@post
                }
                if (container != null) {
                    titleView?.text = title
                    messageView?.text = message
                    isShowing = true
                    return@post
                }
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
                val density = app.resources.displayMetrics.density
                fun dp(value: Int): Int = (value * density).toInt()

                val root = LinearLayout(app).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setBackgroundColor(Color.parseColor("#FA050505"))
                    setPadding(dp(32), dp(48), dp(32), dp(48))
                    isClickable = true
                    contentDescription = "Local Focus Guard overlay"
                }

                val icon = ImageView(app).apply {
                    setImageResource(R.drawable.ic_focus_guard)
                    layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
                }
                root.addView(icon)

                val titleTv = TextView(app).apply {
                    text = title
                    setTextColor(Color.parseColor("#FF5C5C"))
                    textSize = 26f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(0, dp(20), 0, dp(12))
                }
                root.addView(titleTv)

                val messageTv = TextView(app).apply {
                    text = message
                    setTextColor(Color.parseColor("#E8E8EA"))
                    textSize = 16f
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.2f)
                    setPadding(0, 0, 0, dp(28))
                }
                root.addView(messageTv)

                val button = Button(app).apply {
                    text = "Quay lại phiên"
                    textSize = 16f
                    setTextColor(Color.parseColor("#04150B"))
                    isAllCaps = false
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(Color.parseColor("#7CFFB2"))
                    }
                    setPadding(dp(28), dp(14), dp(28), dp(14))
                    setOnClickListener {
                        hide()
                        onReturn()
                    }
                }
                root.addView(button)

                val hint = TextView(app).apply {
                    text = "Local Focus Guard đang giữ phiên tập trung. Quay lại ứng dụng được phép để tiếp tục."
                    setTextColor(Color.parseColor("#8A8A93"))
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(20), 0, 0)
                }
                root.addView(hint)

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.CENTER
                }
                wm.addView(root, params)
                windowManager = wm
                container = root
                titleView = titleTv
                messageView = messageTv
                isShowing = true
            } catch (_: Exception) {
                isShowing = false
                container = null
                titleView = null
                messageView = null
            }
        }
    }

    fun hide() {
        mainHandler.post {
            try {
                container?.let { view ->
                    windowManager?.removeView(view)
                }
            } catch (_: Exception) {
                // View có thể đã bị hệ thống gỡ (ví dụ user thu hồi quyền overlay).
            } finally {
                container = null
                titleView = null
                messageView = null
                windowManager = null
                isShowing = false
            }
        }
    }
}
