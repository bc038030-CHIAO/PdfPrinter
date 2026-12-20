package com.example.pdfprinter

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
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
        private const val RES_ID_NORMAL = "r400"
        private const val RES_ID_CROP = "r400_crop"

        // 去除頁首頁尾時，每頁上下各裁掉的高度（單位：pt，72pt = 1 吋）
        private const val CROP_TOP_PT = 32f
        private const val CROP_BOTTOM_PT = 32f

        private const val MAX_FULL_IMAGE_HEIGHT = 16000f
        private const val MAX_PAGE_PIXELS = 4000f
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
            .addResolution(PrintAttributes.Resolution(RES_ID_NORMAL, "400 dpi", 400, 400), true)
            .addResolution(PrintAttributes.Resolution(RES_ID_CROP, "400 dpi（去除頁首頁尾）", 400, 400), false)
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
        // PrintJob 的資料要在主執行緒先取出
        val pfd: ParcelFileDescriptor?
        val rawName: String
        val isMono: Boolean
        val sizeText: String
        val isFullImg: Boolean
        val cropHF: Boolean
        try {
            printJob.start()
            val info = printJob.info
            rawName = info.label ?: "document"
            val attrs = info.attributes
            isMono = attrs?.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME
            cropHF = attrs?.resolution?.id == RES_ID_CROP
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
                val (saved, pages) = processAndSave(pfd, rawName, sizeText, isMono, isFullImg, cropHF)
                runOnMain { printJob.complete() }
                toast(
                    if (pages > 0) "已儲存至 Download：$saved（共 $pages 頁）"
                    else "已儲存至 Download：$saved"
                )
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

    /** 回傳 (檔名, 頁數)；原樣複製 PDF 時頁數為 0。 */
    private fun processAndSave(
        pfd: ParcelFileDescriptor?,
        rawName: String,
        sizeText: String,
        isMono: Boolean,
        isFullImg: Boolean,
        cropHF: Boolean
    ): Pair<String, Int> {
        val source = pfd ?: error("沒有收到列印資料")
        val mode = (if (isMono) "黑白" else "彩色") + (if (cropHF) "_去頁首尾" else "")
        val ext = if (isFullImg) "png" else "pdf"
        val mime = if (isFullImg) "image/png" else "application/pdf"

        return source.use { descriptor ->
            val invalid = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
            val safe = rawName.map { if (it in invalid) '_' else it }
                .joinToString("")
                .ifBlank { "document" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = listOf(safe, sizeText, mode, stamp).joinToString("_") + "." + ext

            var pageCount = 0
            writeToDownloads(fileName, mime) { out ->
                if (!isFullImg && !isMono && !cropHF) {
                    // 彩色、不裁切的 PDF：原樣複製
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.copyTo(out) }
                    return@writeToDownloads
                }
                pageCount = renderDocument(descriptor, out, isMono, isFullImg, cropHF)
            }
            fileName to pageCount
        }
    }

    /** 寫入公用「下載」資料夾；失敗時會清掉半成品檔案。 */
    private fun writeToDownloads(fileName: String, mime: String, writer: (OutputStream) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = contentResolver.insert(collection, values) ?: error("無法建立檔案")
            try {
                val out = contentResolver.openOutputStream(uri) ?: error("無法開啟輸出串流")
                out.use { writer(it) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            } catch (e: Throwable) {
                try { contentResolver.delete(uri, null, null) } catch (_: Throwable) {}
                throw e
            }
        } else {
            // Android 9 以下：直接寫入下載資料夾（需要 WRITE_EXTERNAL_STORAGE 權限）
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            try {
                FileOutputStream(file).use { writer(it) }
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
        }
    }

    /** 重繪文件並輸出，回傳頁數。 */
    private fun renderDocument(
        sourcePfd: ParcelFileDescriptor,
        out: OutputStream,
        isMono: Boolean,
        isFullImg: Boolean,
        cropHF: Boolean
    ): Int {
        // PdfRenderer 需要可 seek 的檔案，所以先複製到暫存檔
        val tempFile = File.createTempFile("print_tmp_", ".pdf", cacheDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(sourcePfd).use { input ->
                FileOutputStream(tempFile).use { input.copyTo(it) }
            }
            return ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { seekable ->
                PdfRenderer(seekable).use { renderer ->
                    val count = renderer.pageCount
                    if (count <= 0) error("沒有可列印的頁面")
                    val paint = if (isMono) Paint().apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                    } else null

                    if (isFullImg) {
                        renderFullImage(renderer, count, out, paint, cropHF)
                    } else {
                        renderPdf(renderer, count, out, paint, cropHF)
                    }
                    count
                }
            }
        } finally {
            tempFile.delete()
        }
    }

    /** 回傳 (上方裁掉的 pt, 保留的高度 pt)。 */
    private fun visibleRange(pageH: Int, cropHF: Boolean): Pair<Float, Int> {
        if (!cropHF) return 0f to pageH
        val vis = pageH - CROP_TOP_PT - CROP_BOTTOM_PT
        if (vis < pageH * 0.3f) return 0f to pageH // 頁面太小就不裁，避免整頁被裁光
        return CROP_TOP_PT to vis.toInt()
    }

    /** 把一頁（扣掉上方 topPt）畫成 Bitmap，高度為 visH * scale。 */
    private fun renderPageBitmap(
        page: PdfRenderer.Page,
        scale: Float,
        topPt: Float,
        visH: Int
    ): Bitmap {
        val w = (page.width * scale).toInt().coerceAtLeast(1)
        val h = (visH * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(Color.WHITE)
            val m = Matrix().apply {
                setScale(scale, scale)
                postTranslate(0f, -topPt * scale)
            }
            page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        } catch (e: Throwable) {
            bmp.recycle()
            throw e
        }
        return bmp
    }

    /** 全圖列印：所有頁面由上到下合併成一張 PNG。 */
    private fun renderFullImage(
        renderer: PdfRenderer,
        count: Int,
        out: OutputStream,
        paint: Paint?,
        cropHF: Boolean
    ) {
        var maxW = 0
        var totalH = 0
        // Triple(寬, 保留高度, 上方裁切量)
        val sizes = (0 until count).map { idx ->
            renderer.openPage(idx).use { p ->
                val (topPt, visH) = visibleRange(p.height, cropHF)
                if (p.width > maxW) maxW = p.width
                totalH += visH
                Triple(p.width, visH, topPt)
            }
        }
        val scale = minOf(2.0f, MAX_FULL_IMAGE_HEIGHT / totalH).coerceAtLeast(0.2f)
        val heights = sizes.map { (it.second * scale).toInt().coerceAtLeast(1) }
        val finalW = (maxW * scale).toInt().coerceAtLeast(1)
        val finalH = heights.sum().coerceAtLeast(1)

        val merged = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(merged)
            canvas.drawColor(Color.WHITE)
            var top = 0
            for (i in 0 until count) {
                renderer.openPage(i).use { page ->
                    val bmp = renderPageBitmap(page, scale, sizes[i].third, sizes[i].second)
                    try {
                        canvas.drawBitmap(bmp, 0f, top.toFloat(), paint)
                        top += bmp.height
                    } finally {
                        bmp.recycle()
                    }
                }
            }
            merged.compress(Bitmap.CompressFormat.PNG, 100, out)
        } finally {
            merged.recycle()
        }
    }

    /** 黑白或去頁首頁尾的 PDF：逐頁轉成圖片後重建 PDF（文字會變成圖片）。 */
    private fun renderPdf(
        renderer: PdfRenderer,
        count: Int,
        out: OutputStream,
        paint: Paint?,
        cropHF: Boolean
    ) {
        val doc = PdfDocument()
        try {
            for (i in 0 until count) {
                renderer.openPage(i).use { page ->
                    val pw = page.width
                    val (topPt, visH) = visibleRange(page.height, cropHF)
                    val scale = minOf(3f, MAX_PAGE_PIXELS / maxOf(pw, visH))
                    val bmp = renderPageBitmap(page, scale, topPt, visH)
                    try {
                        val pageInfo = PdfDocument.PageInfo.Builder(pw, visH, i + 1).create()
                        val pdfPage = doc.startPage(pageInfo)
                        pdfPage.canvas.drawBitmap(bmp, null, Rect(0, 0, pw, visH), paint)
                        doc.finishPage(pdfPage)
                    } finally {
                        bmp.recycle()
                    }
                }
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        Handler(Looper.getMainLooper()).post(block)
    }

    private fun toast(msg: String) {
        runOnMain { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }
}
