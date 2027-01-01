package com.pondok.pengawasan.santri

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.pondok.pengawasan.R

/**
 * Penutup satu layar penuh, muncul sebelum aplikasi terblokir ditutup supaya isinya tidak sempat terlihat.
 * Memakai jendela milik layanan Aksesibilitas, jadi tidak perlu izin tambahan. Panggil dari thread utama.
 */
class BlockCover(private val service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val remove = Runnable { hide() }
    private var view: View? = null
    private var message: TextView? = null
    private var shownAt = 0L

    /** false = HP menolak menampilkan penutup. */
    fun show(text: String): Boolean {
        handler.removeCallbacks(remove)
        if (view == null) {
            val cover = build()
            if (runCatching { windows.addView(cover, layout()) }.isFailure) return false
            view = cover
            shownAt = SystemClock.elapsedRealtime()
        }
        message?.text = text
        handler.postDelayed(remove, MAX_MS) // pengaman: HP tidak boleh tertutup terus
        return true
    }

    /** Hilangkan setelah tampil minimal minMs, supaya tulisannya sempat terbaca. */
    fun hideAfter(minMs: Long) {
        if (view == null) return
        handler.removeCallbacks(remove)
        handler.postDelayed(remove, (shownAt + minMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    fun hide() {
        handler.removeCallbacks(remove)
        view?.let { old -> runCatching { windows.removeViewImmediate(old) } }
        view = null
        message = null
    }

    private fun layout() = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        // Tidak mengambil fokus, supaya tidak dikira aplikasi yang sedang dibuka. Sentuhan tetap tertahan di sini.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.OPAQUE,
    ).apply {
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun build(): View {
        val dp = service.resources.displayMetrics.density
        fun label(size: Float, font: Int) = TextView(service).apply {
            textSize = size
            typeface = runCatching { service.resources.getFont(font) }.getOrNull()
            setTextColor(INK)
            gravity = Gravity.CENTER
            setPadding(0, (12 * dp).toInt(), 0, 0)
        }
        return LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(PAPER)
            setPadding((32 * dp).toInt(), 0, (32 * dp).toInt(), 0)
            isClickable = true
            val icon = ImageView(service).apply { setImageResource(R.drawable.ic_launcher) }
            addView(icon, LinearLayout.LayoutParams((96 * dp).toInt(), (96 * dp).toInt()))
            addView(label(26f, R.font.lilita_one).apply { setText(R.string.cover_title) })
            addView(label(16f, R.font.poppins_regular).also { message = it })
        }
    }

    private companion object {
        const val MAX_MS = 4000L
        val PAPER = Color.parseColor("#FFF6E0") // sama dengan Neo.Paper
        val INK = Color.parseColor("#141414")
    }
}
