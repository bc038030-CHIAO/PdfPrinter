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
        // ★ 開發者名稱、開發日期：要改只要改這裡
        const val DEVELOPER_NAME = "治喬開發"
        const val DEV_DATE = "2026-12-20"
        const val APP_TITLE = "治喬開發APP"
        const val PRINTER_NAME = "治喬開發APP（儲存為 PDF）"

        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val REQ_NOTIFY = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        // 標題 + 開發者 + 版本（後面帶開發日期）
        val header = card().apply {
            addView(tv(APP_TITLE, 20f, "#1A237E", bold = true))
            val ver = versionName()
            val verText = if (ver.isNotEmpty()) "版本 $ver（$DEV_DATE）" else "開發日期 $DEV_DATE"
            addView(tv("開發者：$DEVELOPER_NAME　$verText", 13f, "#455A64").apply {
                setPadding(0, dp(2), 0, 0)
            })
        }
        content.addView(header)

        // 印表機視圖
        val printer = card().apply {
            addView(PrinterIconView(this@MainActivity, enabled == true).apply {
                layoutParams = LinearLayout.LayoutParams(MATCH, dp(90))
            })
            addView(tv(PRINTER_NAME, 17f, "#263238", bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(2))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            })

            val (statusLabel, statusColor) = when (enabled) {
                true -> "● 列印服務已啟用" to "#2E7D32"
                false -> "● 尚未啟用，請到列印服務設定開啟" to "#EF6C00"
                null -> "● 無法偵測狀態" to "#78909C"
            }
            addView(tv(statusLabel, 14f, statusColor, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            })

            addView(row("紙張", "A4、A3、A2、A1、A0、全圖列印"))
            addView(row("色彩", "彩色、黑白"))
            addView(row("選項", "400 dpi、400 dpi（去除頁首頁尾）"))
            addView(row("輸出", "Download 資料夾，完成後自動開啟"))
        }
        content.addView(printer)

        // 操作按鈕
        val actions = card().apply {
            addView(button("開啟列印服務設定", "#1565C0") {
                openSafely(Intent(Settings.ACTION_PRINT_SETTINGS))
            })
            addView(button("開啟下載資料夾", "#00796B") {
                openSafely(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
            })
            if (Build.VERSION.SDK_INT >= 33 && !hasNotifyPermission()) {
                addView(button("允許通知（列印完成提示）", "#6A1B9A") {
                    requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), REQ_NOTIFY)
                })
            }
        }
        content.addView(actions)

        // 使用方式（一行摘要）
        val howTo = card().apply {
            addView(tv(
                "使用：啟用服務 → 任何 App 選「列印」→ 選「$PRINTER_NAME」",
                13f, "#455A64"
            ))
        }
        content.addView(howTo)

        // 錯誤紀錄（有才顯示）
        val log = CrashLog.read(this)
        if (!log.isNullOrBlank()) {
            val logCard = card().apply {
                addView(tv("最近一次錯誤紀錄", 16f, "#B71C1C", bold = true))
                addView(tv(log, 12f, "#37474F").apply {
                    setTextIsSelectable(true)
                    setPadding(0, dp(8), 0, 0)
                })
                addView(button("清除紀錄", "#B71C1C") {
                    CrashLog.clear(this@MainActivity)
                    refresh()
                })
            }
            content.addView(logCard)
        }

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
