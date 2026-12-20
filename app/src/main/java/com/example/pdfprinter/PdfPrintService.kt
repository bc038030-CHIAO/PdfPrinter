package com.example.pdfprinter

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLog {
    private const val PREF = "crashlog"
    private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            save(app, "當機：\n" + Log.getStackTraceString(e))
            prev?.uncaughtException(t, e)
        }
    }

    fun save(ctx: Context, text: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("last", text).commit()
    }

    fun read(ctx: Context): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("last", null)

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().commit()
    }
}

class PdfPrintService : PrintService() {

    private val printerKey = "zhiqiao_pdf_printer"

    companion object {
        private const val MEDIA_ID_FULL_IMAGE = "CUSTOM_FULL_IMAGE"
    }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(applicationContext)
    }

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession =
        object : PrinterDiscoverySession() {
            override fun onStartPrinterDiscovery(priorityList: List<PrinterId>) {
                try {
                    addPrinters(listOf(buildPrinter()))
                } catch (e: Throwable) {
                    CrashLog.save(applicationContext, "建立印表機失敗：\n" + Log.getStackTraceString(e))
                }
            }
            override fun onValidatePrinters(printerIds: List<PrinterId>) {}
            override fun onStopPrinterDiscovery() {}
            override fun onStartPrinterStateTracking(printerId: PrinterId) {}
            override fun onStopPrinterStateTracking(printerId: PrinterId) {}
            override fun onDestroy() {}
        }

    private fun buildPrinter(): PrinterInfo {
        val id = generatePrinterId(printerKey)
        val fullImageSize = PrintAttributes.MediaSize(MEDIA_ID_FULL_IMAGE, "全圖列印", 8268, 11693)
        val caps = PrinterCapabilitiesInfo.Builder(id)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A3, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A2, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A1, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A0, false)
            .addMediaSize(fullImageSize, false)
            .addResolution(PrintAttributes.Resolution("r400", "400 dpi", 400, 400), true)
            .setColorModes(
                PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME,
                PrintAttributes.COLOR_MODE_COLOR
            )
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        return PrinterInfo.Builder(id, "治喬開發APP（儲存為 PDF）", PrinterInfo.STATUS_IDLE)
            .setCapabilities(caps)
            .build()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val pfd: ParcelFileDescriptor?
        val rawName: String
        val isMono: Boolean
        val sizeText: String
        val isFullImg: Boolean
        try {
            printJob.start()
            val info = printJob.info
            rawName = info.label ?: "document"
            val attrs = info.attributes
            isMono = attrs?.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME
            val mediaId = attrs?.mediaSize?.id ?: "ISO_A4"
            isFullImg = (mediaId == MEDIA_ID_FULL_IMAGE)
            sizeText = if (isFullImg) "全圖列印" else mediaId.removePrefix("ISO_")
            pfd = printJob.document.data
        } catch (e: Throwable) {
            CrashLog.save(applicationContext, "讀取列印資料失敗：\n" + Log.getStackTraceString(e))
            try { printJob.fail(e.message ?: "讀取失敗") } catch (_: Throwable) {}
            toast("列印失敗：${e.message}")
            return
        }

        Thread {
            try {
                val saved = processAndSave(pfd, rawName, sizeText, isMono, isFullImg)
                runOnMain { printJob.complete() }
                toast("已儲存至 Download：$saved")
            } catch (e: Throwable) {
                CrashLog.save(applicationContext, "寫入檔案失敗：\n" + Log.getStackTraceString(e))
                runOnMain { try { printJob.fail(e.message ?: "儲存失敗") } catch (_: Throwable) {} }
                toast("列印失敗：${e.message}")
            }
        }.start()
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.cancel()
    }

    private fun processAndSave(
        pfd: ParcelFileDescriptor?,
        rawName: String,
        sizeText: String,
        isMono: Boolean,
        isFullImg: Boolean
    ): String {
        val source = pfd ?: error("沒有收到列印資料")
        val mode = if (isMono) "黑白" else "彩色"
        val ext = if (isFullImg) "png" else "pdf"
        val mime = if (isFullImg) "image/png" else "application/pdf"

        return source.use { descriptor ->
            val invalid = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
            val safe = rawName.map { if (it in invalid) '_' else it }.joinToString("").ifBlank { "document" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = listOf(safe, sizeText, mode, stamp).joinToString("_") + "." + ext

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Files.getContentUri("external")
            }

            val uri = contentResolver.insert(collection, values) ?: error("無法建立檔案")
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    if (!isFullImg && !isMono) {
                        FileInputStream(descriptor.fileDescriptor).use { it.copyTo(out) }
                    } else {
                        renderDocument(descriptor, out, isMono, isFullImg)
                    }
                } ?: error("無法開啟輸出串流")

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                }
            } catch (e: Throwable) {
                contentResolver.delete(uri, null, null)
                throw e
            }
            fileName
        }
    }

    private fun renderDocument(
        sourcePfd: ParcelFileDescriptor,
        out: OutputStream,
        isMono: Boolean,
        isFullImg: Boolean
    ) {
        val tempFile = File.createTempFile("print_tmp_", ".pdf", cacheDir)
        try {
            FileInputStream(sourcePfd.fileDescriptor).use { input ->
                FileOutputStream(tempFile).use { input.copyTo(it) }
            }
            ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { seekable ->
                PdfRenderer(seekable).use { renderer ->
                    val count = renderer.pageCount
                    if (count <= 0) error("沒有可列印的頁面")
                    val paint = if (isMono) Paint().apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                    } else null

                    if (isFullImg) {
                        var maxW = 0
                        var totalH = 0
                        val sizes = (0 until count).map { idx ->
                            renderer.openPage(idx).use { p ->
                                if (p.width > maxW) maxW = p.width
                                totalH += p.height
                                p.width to p.height
                            }
                        }
                        val scale = if (totalH * 2f > 16000f) (16000f / totalH).coerceAtLeast(0.5f) else 2.0f
                        val finalW = (maxW * scale).toInt().coerceAtLeast(1)
                        val finalH = (totalH * scale).toInt().coerceAtLeast(1)
                        val merged = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
                        try {
                            val canvas = Canvas(merged)
                            canvas.drawColor(Color.WHITE)
