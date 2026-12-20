package com.example.pdfprinter

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
        }
        layout.addView(TextView(this).apply {
            text = "治喬開發APP\n\n1. 點下方按鈕開啟「列印」設定\n2. 找到「治喬開發APP」並開啟\n3. 在任何 App 選擇「列印」→「治喬開發APP（儲存為 PDF）」\n4. 可選紙張 A0~A4、400 dpi、彩色或黑白\n\nPDF 會存到：文件/治喬開發APP"
            textSize = 16f
        })
        layout.addView(Button(this).apply {
            text = "開啟列印設定"
            setOnClickListener { startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) }
        })
        setContentView(layout)
    }
}
