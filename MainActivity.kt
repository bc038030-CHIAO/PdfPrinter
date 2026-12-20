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
            text = "內部 PDF 印表機\n\n1. 點下方按鈕開啟「列印」設定\n2. 找到「內部 PDF 印表機」並開啟\n3. 之後在任何 App 選擇「列印」→「儲存為 PDF（內部印表機）」\n\nPDF 會存到：文件/內部PDF印表機"
            textSize = 16f
        })
        layout.addView(Button(this).apply {
            text = "開啟列印設定"
            setOnClickListener { startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) }
        })
        setContentView(layout)
    }
}
