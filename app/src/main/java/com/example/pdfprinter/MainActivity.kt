package com.example.pdfprinter

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(applicationContext)

        // Android 13 以上：要求通知權限（列印完成通知用）
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "治喬開發APP（儲存為 PDF）\n\n" +
                "使用方式：在 Chrome 等 App 選「列印」，印表機選「治喬開發APP（儲存為 PDF）」。\n" +
                "檔案會存到「下載」資料夾，完成後自動開啟。"
            textSize = 16f
        })

        root.addView(makeButton("開啟列印服務設定（啟用此印表機）") {
            startActivity(Intent(Settings.ACTION_PRINT_SETTINGS))
        })

        root.addView(makeButton("設定「顯示在其他應用程式上層」（自動開啟檔案）") {
            val i = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(i)
        })

        root.addView(makeButton("通知設定") {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            startActivity(i)
        })

        root.addView(makeButton("清除錯誤紀錄") {
            CrashLog.clear(this)
            refreshLog()
        })

        logView = TextView(this).apply { textSize = 12f }
        root.addView(ScrollView(this).apply { addView(logView) })

        setContentView(root)
        refreshLog()
    }

    override fun onResume() {
        super.onResume()
        refreshLog()
    }

    private fun refreshLog() {
        val log = CrashLog.read(this)
        logView.text = if (log.isNullOrBlank()) "（目前沒有錯誤紀錄）" else log
    }

    private fun makeButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }
}
