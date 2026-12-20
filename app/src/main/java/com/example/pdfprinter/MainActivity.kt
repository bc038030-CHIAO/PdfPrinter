package com.example.pdfprinter

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(applicationContext)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply {
            text = "治喬開發APP\n\n" +
                "1. 點下方按鈕開啟手機「設定」\n" +
                "2. 進入「連線與共享」→「列印」→ 開啟「治喬開發APP」\n" +
                "3. 在其他 App 選「列印」→「治喬開發APP（儲存為 PDF）」\n" +
                "4. 可選紙張 A0~A4、400 dpi、彩色或黑白\n\n" +
                "PDF 會存到：Download（下載資料夾）"
            textSize = 16f
        })
        layout.addView(Button(this).apply {
            text = "開啟手機設定"
            setOnClickListener {
                try {
                    // 避開部分手機系統不支援 ACTION_PRINT_SETTINGS 導致「設定」閃退的問題
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                    Toast.makeText(
                        this@MainActivity,
                        "請點選「連線與共享」→「列印」→ 開啟「治喬開發APP」",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(
                        this@MainActivity,
                        "請手動前往手機「設定」搜尋「列印」",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        })

        val log = CrashLog.read(this)
        if (log != null) {
            layout.addView(TextView(this).apply {
                text = "【上次錯誤紀錄，請截圖】"
                textSize = 15f
                setPadding(0, 32, 0, 8)
            })
            layout.addView(ScrollView(this).apply {
                addView(TextView(this@MainActivity).apply {
                    text = log.take(3000)
                    textSize = 11f
                    setTextIsSelectable(true)
                })
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            layout.addView(Button(this).apply {
                text = "清除錯誤紀錄"
                setOnClickListener { CrashLog.clear(this@MainActivity); recreate() }
            })
        }
        setContentView(layout)
    }
}
