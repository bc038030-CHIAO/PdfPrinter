package com.example.pdfprinter

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(applicationContext)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply {
            text = "治喬開發APP\n\n1. 點下方按鈕開啟「列印」設定\n2. 找到「治喬開發APP」並開啟\n3. 在其他 App 選「列印」→「治喬開發APP（儲存為 PDF）」\n4. 可選紙張 A0~A4、400 dpi、彩色或黑白\n\nPDF 會存到：文件/治喬開發APP"
            textSize = 16f
        })
        layout.addView(Button(this).apply {
            text = "開啟列印設定"
            setOnClickListener { startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) }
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
