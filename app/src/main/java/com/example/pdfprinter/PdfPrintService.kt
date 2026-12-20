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
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putString("last", text).commit()
    }

    fun read(ctx: Context): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("last", null)

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().commit()
    }
}

class PdfPrintService : PrintService() {

    private val printerKey = "zhiqiao_pdf_printer"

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
        val caps = PrinterCapabilitiesInfo.Builder(id)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A3, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A2, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A1, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A0, false)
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
        // PrintJob 的資料只能在主執行緒讀取，所以先在這裡全部取出
        val pfd: ParcelFileDescriptor?
        val rawName: String
        val isMonochrome: Boolean
        val sizeText: String
        try {
            printJob.start()
            val info = printJob.info
            rawName = info.label ?: "document"
            val attrs = info.attributes
            isMonochrome = attrs?.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME
            sizeText = attrs?.mediaSize?.id?.removePrefix("ISO_") ?: "A4"
            pfd = printJob.document.data
        } catch (e: Throwable) {
            CrashLog.save(applicationContext, "讀取列印資料失敗：\n" + Log.getStackTraceString(e))
            try { printJob.fail(e.message ?: "讀取失敗") } catch (_: Throwable) {}
            toast("列印失敗：${e.message}")
            return
        }

        Thread {
            try {
                val saved = savePdf(pfd, rawName, sizeText, isMonochrome)
                runOnMain { printJob.complete() }
                toast("已儲存至 Download：$saved")
            } catch (e: Throwable) {
                CrashLog.save(applicationContext, "寫入 PDF 失敗：\n" + Log.getStackTraceString(e))
                runOnMain { try { printJob.fail(e.message ?: "儲存失敗") } catch (_: Throwable) {} }
                toast("列印失敗：${e.message}")
            }
        }.start()
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.cancel()
    }

    private fun savePdf(
        pfd: ParcelFileDescriptor?,
        rawName: String,
        sizeText: String,
        isMonochrome: Boolean
    ): String {
        val source = pfd ?: error("沒有收到列印資料")
        val mode = if (isMonochrome) "黑白" else "彩色"

        return source.use { descriptor ->
            val safe = rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "document" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = "${safe}_${sizeText}_${mode}_$stamp.pdf"

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }

            // Android 10 (API 29) 以上優先使用 MediaStore.Downloads，相容性最佳
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Files.getContentUri("external")
            }

            val uri = contentResolver.insert(collection, values) ?: error("無法建立檔案")

            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    if (isMonochrome) {
                        // 選擇「黑白」時：逐頁渲染並轉為灰階 PDF
                        writeGrayscalePdf(descriptor, out)
                    } else {
                        // 選擇「彩色」時：直接複製原始檔案
                        FileInputStream(descriptor.fileDescriptor).use { input ->
                            input.copyTo(out)
                        }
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

    private fun writeGrayscalePdf(sourcePfd: ParcelFileDescriptor, out: OutputStream) {
        val tempFile = File.createTempFile("temp_print_", ".pdf", cacheDir)
        try {
            FileInputStream(sourcePfd.fileDescriptor).use { input ->
                FileOutputStream(tempFile).use { tempOut ->
                    input.copyTo(tempOut)
                }
            }

            ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { seekablePfd ->
                PdfRenderer(seekablePfd).use { renderer ->
                    val pdfDoc = PdfDocument()
                    val grayPaint = Paint().apply {
                        val cm = ColorMatrix().apply { setSaturation(0f) }
                        colorFilter = ColorMatrixColorFilter(cm)
                    }
                    val scale = 2.0f

                    for (i in 0 until renderer.pageCount) {
                        renderer.openPage(i).use { page ->
                            val w = page.width
                            val h = page.height
                            val bmpW = (w * scale).toInt().coerceAtLeast(1)
                            val bmpH = (h * scale).toInt().coerceAtLeast(1)

                            val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                            val pageInfo = PdfDocument.PageInfo.Builder(w, h, i + 1).create()
                            val newPage = pdfDoc.startPage(pageInfo)
                            newPage.canvas.save()
                            newPage.canvas.scale(1f / scale, 1f / scale)
                            newPage.canvas.drawBitmap(bitmap, 0f, 0f, grayPaint)
                            newPage.canvas.restore()
                            pdfDoc.finishPage(newPage)

                            bitmap.recycle()
                        }
                    }

                    pdfDoc.writeTo(out)
                    pdfDoc.close()
                }
            }
        } finally {
            tempFile.delete()
        }
    }

