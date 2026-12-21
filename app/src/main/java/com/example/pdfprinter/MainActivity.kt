package com.example.pdfprinter

import android.app.Activity
import android.app.DownloadManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        // ★ 開發者名稱：要改只要改這裡
        const val DEVELOPER_NAME = "治喬開發"
        const val APP_TITLE = "治喬開發APP"
        const val PRINTER_NAME = "治喬開發APP（儲存為 PDF）"

        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val REQ_NOTIFY = 1001

        // ★ 畫面縮放：1.0 = 原大小，0.9 = 縮小 10%，0.8 = 更小
        private const val UI_SCALE = 0.9f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide() // 隱藏上方標題列，讓內容擠進一頁
        CrashLog.install(applicationContext)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        // 從系統設定或權限視窗回來時，重新整理狀態
        refresh()
    }

    private fun refresh() {
        setContentView(buildUi())
    }

    // ───────────── 畫面 ─────────────

    private fun buildUi(): View {
        val enabled = isServiceEnabled()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(10))
        }

        // 標題 + 版本 + 開發者（同一張卡片）
        val header = card().apply {
            val titleRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(tv(APP_TITLE, 20f, "#1A237E", bold = true).apply {
                    layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
                })
                val ver = versionLabel()
                if (ver.isNotEmpty()) {
                    addView(tv(ver, 15f, "#1565C0", bold = true))
                }
            }
            addView(titleRow)
            addView(tv("開發者：$DEVELOPER_NAME", 13f, "#455A64").apply {
                setPadding(0, dp(2), 0, 0)
            })
        }
        content.addView(header)

        // 印表機視圖
        val printer = card().apply {
            addView(PrinterIconView(this@MainActivity, enabled == true).apply {
                layoutParams = LinearLayout.LayoutParams(MATCH, dp(100))
            })
            addView(tv(PRINTER_NAME, 16f, "#263238", bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(2))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            })

            val (statusLabel, statusColor) = when (enabled) {
                true -> "● 列印服務已啟用" to "#2E7D32"
                false -> "● 尚未啟用，請按下方「列印設定」開啟" to "#EF6C00"
                null -> "● 無法偵測狀態" to "#78909C"
            }
            addView(tv(statusLabel, 13f, statusColor, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            })

            addView(row("紙張", "A4、A3、A2、A1、A0、全圖列印"))
            addView(row("色彩", "彩色、黑白"))
            addView(row("合併", "紙張尺寸選「小冊子」「2 合 1」「4 合 1」"))
            addView(row("輸出", "Download，完成後自動開啟"))
        }
        content.addView(printer)

        // 操作按鈕（同一排）
        val actions = card().apply {
            val btnRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(rowButton("列印設定", "#1565C0") {
                    openSafely(Intent(Settings.ACTION_PRINT_SETTINGS))
                })
                addView(rowButton("下載資料夾", "#00796B") {
                    openSafely(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                })
                if (Build.VERSION.SDK_INT >= 33 && !hasNotifyPermission()) {
                    addView(rowButton("允許通知", "#6A1B9A") {
                        this@MainActivity.requestPermissions(
                            arrayOf("android.permission.POST_NOTIFICATIONS"), REQ_NOTIFY
                        )
                    })
                }
            }
            addView(btnRow)
        }
        content.addView(actions)

        // 使用方式（精簡）
        val howTo = card().apply {
            addView(tv(
                "使用方式：① 按「列印設定」開啟本服務　" +
                    "② 在任何 App 選「列印」，印表機選本服務　" +
                    "③ 選紙張與色彩後列印，檔案存到 Download 並自動開啟。",
                12f, "#546E7A"
            ))
        }
        content.addView(howTo)

        // 錯誤紀錄（有才顯示）
        val log = CrashLog.read(this)
        if (!log.isNullOrBlank()) {
            val logCard = card().apply {
                addView(tv("最近一次錯誤紀錄", 14f, "#B71C1C", bold = true))
                addView(tv(log, 11f, "#37474F").apply {
                    setTextIsSelectable(true)
                    setPadding(0, dp(6), 0, 0)
                })
                addView(button("清除紀錄", "#B71C1C") {
                    CrashLog.clear(this@MainActivity)
                    refresh()
                })
            }
            content.addView(logCard)
        }

        // 頁尾
        content.addView(tv("© $DEVELOPER_NAME", 11f, "#90A4AE").apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        })

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F4F6F8"))
            addView(content)
        }
    }

    // ───────────── 狀態與動作 ─────────────

    /** 列印服務是否已在系統中啟用；無法判斷時回傳 null。 */
    private fun isServiceEnabled(): Boolean? {
        return try {
            val value = Settings.Secure.getString(contentResolver, "enabled_print_services")
                ?: return false
            val cn = ComponentName(this, PdfPrintService::class.java)
            value.contains(cn.flattenToString()) || value.contains(cn.flattenToShortString())
        } catch (e: Throwable) {
            null
        }
    }

    private fun hasNotifyPermission(): Boolean =
        checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED

    private fun openSafely(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Throwable) {
            Toast.makeText(this, "無法開啟：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Throwable) {
        ""
    }

    /** 顯示用版本號：versionName 為 1.03 時顯示 V1.03。 */
    private fun versionLabel(): String {
        val v = versionName().trim()
        if (v.isEmpty()) return ""
        return if (v.startsWith("V") || v.startsWith("v")) v else "V$v"
    }

    // ───────────── 小工具 ─────────────

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density * UI_SCALE).toInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.parseColor("#DDE3E8"))
        }
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) }
    }

    private fun tv(text: String, sp: Float, color: String, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sp * UI_SCALE
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun row(label: String, value: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(3), 0, dp(3))
        addView(tv(label, 13f, "#78909C").apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), WRAP)
        })
        addView(tv(value, 13f, "#263238").apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
    }

    /** 整排按鈕用：平均分配寬度。 */
    private fun rowButton(label: String, color: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f * UI_SCALE
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(4), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) }
            setOnClickListener { onClick() }
        }

    /** 整行寬的按鈕。 */
    private fun button(label: String, color: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f * UI_SCALE
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(44)).apply { topMargin = dp(8) }
            setOnClickListener { onClick() }
        }
}

/** 簡易印表機圖示：綠燈表示服務已啟用，橘燈表示未啟用。 */
private class PrinterIconView(ctx: Context, private val active: Boolean) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val bw = minOf(w * 0.7f, h * 2.0f)
        val left = cx - bw / 2f
        val right = cx + bw / 2f
        val edge = Color.parseColor("#B0BEC5")

        // 後方進紙
        val paperW = bw * 0.55f
        val paperRect = RectF(cx - paperW / 2f, h * 0.04f, cx + paperW / 2f, h * 0.46f)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawRoundRect(paperRect, 6f * d, 6f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * d
        paint.color = edge
        canvas.drawRoundRect(paperRect, 6f * d, 6f * d, paint)
        for (i in 0..2) {
            val y = paperRect.top + paperRect.height() * (0.3f + 0.22f * i)
            val endX = if (i == 2) paperRect.right - 30f * d else paperRect.right - 12f * d
            canvas.drawLine(paperRect.left + 12f * d, y, endX, y, paint)
        }

        // 機身
        val body = RectF(left, h * 0.40f, right, h * 0.80f)
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#455A64")
        canvas.drawRoundRect(body, 14f * d, 14f * d, paint)

        // 出紙口
        paint.color = Color.parseColor("#263238")
        val slot = RectF(left + bw * 0.08f, h * 0.48f, right - bw * 0.08f, h * 0.54f)
        canvas.drawRoundRect(slot, 3f * d, 3f * d, paint)

        // 前方出紙
        val outW = bw * 0.6f
        val out = RectF(cx - outW / 2f, h * 0.62f, cx + outW / 2f, h * 0.95f)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawRoundRect(out, 4f * d, 4f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * d
        paint.color = edge
        canvas.drawRoundRect(out, 4f * d, 4f * d, paint)

        // 狀態燈
        paint.style = Paint.Style.FILL
        paint.color = if (active) Color.parseColor("#4CAF50") else Color.parseColor("#FF9800")
        canvas.drawCircle(right - bw * 0.1f, h * 0.70f, 5f * d, paint)
    }
}
