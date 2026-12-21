package com.example.pdfprinter

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.media.MediaScannerConnection
import android.net.Uri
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

    /** 儲存結果：檔名、頁數、檔案 Uri */
    private data class Saved(val name: String, val pages: Int, val uri: Uri)

    companion object {
        private const val MEDIA_ID_FULL_IMAGE = "CUSTOM_FULL_IMAGE"
        private const val MEDIA_ID_BOOKLET = "CUSTOM_BOOKLET"
        private const val MEDIA_ID_2UP = "CUSTOM_2UP"
        private const val MEDIA_ID_4UP = "CUSTOM_4UP"
        private const val RES_ID_NORMAL = "r400"
        private const val RES_ID_CROP = "r400_crop"
        private const val RES_ID_BOOKLET = "r400_booklet"
        private const val RES_ID_2UP = "r400_2up"
        private const val RES_ID_4UP = "r400_4up"

        // 版面模式：1 = 一般，2 = 2 合 1，4 = 4 合 1，-1 = 小冊子
        private const val LAYOUT_BOOKLET = -1

        // 去除頁首頁尾時，每頁上下各裁掉的高度（單位：pt，72pt = 1 吋）
        private const val CROP_TOP_PT = 32f
        private const val CROP_BOTTOM_PT = 32f

        private const val MAX_FULL_IMAGE_HEIGHT = 16000f
        private const val MAX_PAGE_PIXELS = 4000f

        // 列印完成後是否自動開啟檔案
        private const val AUTO_OPEN = true

        private const val NOTIF_CHANNEL = "print_done"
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
        // 單位是 1/1000 吋：寬 A4（8.268 吋），高 30 吋。
        // 讓 Chrome 把整個網頁排在同一張長紙上，不會把卡片切開。
        val fullImageSize = PrintAttributes.MediaSize(MEDIA_ID_FULL_IMAGE, "全圖列印", 8268, 30000)
        // 以下三個頁面大小等同 A4（高度只差 1～3 / 1000 吋，避免系統視為同一尺寸）
        val bookletSize = PrintAttributes.MediaSize(MEDIA_ID_BOOKLET, "小冊子（A4 對折）", 8268, 11696)
        val twoUpSize = PrintAttributes.MediaSize(MEDIA_ID_2UP, "2 合 1（A4）", 8268, 11695)
        val fourUpSize = PrintAttributes.MediaSize(MEDIA_ID_4UP, "4 合 1（A4）", 8268, 11694)
        val caps = PrinterCapabilitiesInfo.Builder(id)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A3, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A2, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A1, false)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A0, false)
            .addMediaSize(fullImageSize, false)
            .addMediaSize(bookletSize, false)
            .addMediaSize(twoUpSize, false)
            .addMediaSize(fourUpSize, false)
            .addResolution(PrintAttributes.Resolution(RES_ID_NORMAL, "400 dpi", 400, 400), true)
            .addResolution(PrintAttributes.Resolution(RES_ID_CROP, "400 dpi（去除頁首頁尾）", 400, 400), false)
            .addResolution(PrintAttributes.Resolution(RES_ID_BOOKLET, "小冊子（雙面對折，橫向）", 400, 400), false)
            .addResolution(PrintAttributes.Resolution(RES_ID_2UP, "2 頁合併 1 張（橫向）", 400, 400), false)
            .addResolution(PrintAttributes.Resolution(RES_ID_4UP, "4 頁合併 1 張", 400, 400), false)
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
        val layout: Int
        try {
            printJob.start()
            val info = printJob.info
            rawName = info.label ?: "document"
            val attrs = info.attributes
            isMono = attrs?.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME
            val resId = attrs?.resolution?.id
            cropHF = resId == RES_ID_CROP
            val mid = attrs?.mediaSize?.id
            layout = when {
                mid == MEDIA_ID_BOOKLET || resId == RES_ID_BOOKLET -> LAYOUT_BOOKLET
                mid == MEDIA_ID_2UP || resId == RES_ID_2UP -> 2
                mid == MEDIA_ID_4UP || resId == RES_ID_4UP -> 4
                else -> 1
            }
            val mediaId = attrs?.mediaSize?.id ?: "ISO_A4"
            isFullImg = (mediaId == MEDIA_ID_FULL_IMAGE)
            sizeText = when {
                isFullImg -> "全圖列印"
                mediaId.startsWith("CUSTOM_") -> "A4"
                else -> mediaId.removePrefix("ISO_")
            }
            pfd = printJob.document.data
        } catch (e: Throwable) {
            CrashLog.save(applicationContext, "讀取列印資料失敗：\n" + Log.getStackTraceString(e))
            try { printJob.fail(e.message ?: "讀取失敗") } catch (_: Throwable) {}
            toast("列印失敗：${e.message}")
            return
        }

        Thread {
            try {
                val saved = processAndSave(pfd, rawName, sizeText, isMono, isFullImg, cropHF, layout)
                runOnMain { printJob.complete() }
                toast(
                    if (saved.pages > 0) "已儲存至 Download：${saved.name}（共 ${saved.pages} 頁）"
                    else "已儲存至 Download：${saved.name}"
                )
                if (AUTO_OPEN) {
                    openSaved(saved, if (isFullImg) "image/png" else "application/pdf")
                }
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

    // ───────────── 自動開啟檔案 ─────────────

    private fun openSaved(saved: Saved, mime: String) {
        if (saved.uri.scheme == "file") {
            // Android 9 以下：先掃描媒體庫，取得 content:// Uri 才能交給其他 App
            val path = saved.uri.path ?: return
            MediaScannerConnection.scanFile(
                applicationContext, arrayOf(path), arrayOf(mime)
            ) { _, scanned ->
                if (scanned != null) launchViewer(scanned, mime, saved.name)
            }
        } else {
            launchViewer(saved.uri, mime, saved.name)
        }
    }

    private fun launchViewer(uri: Uri, mime: String, name: String) {
        runOnMain {
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            try {
                applicationContext.startActivity(view)
            } catch (e: ActivityNotFoundException) {
                toast("找不到可開啟此檔案的 App")
            } catch (e: Throwable) {
                // Android 10 以上限制背景啟動畫面：改發通知，點一下即可開啟
                CrashLog.save(applicationContext, "自動開啟失敗：\n" + Log.getStackTraceString(e))
                postOpenNotification(view, name)
            }
        }
    }

    private fun postOpenNotification(view: Intent, name: String) {
        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(NOTIF_CHANNEL, "列印完成", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = PendingIntent.getActivity(this, 0, view, flags)
            @Suppress("DEPRECATION")
            val builder: Notification.Builder =
                if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, NOTIF_CHANNEL)
                else Notification.Builder(this)
            val n = builder
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("列印完成，點一下開啟")
                .setContentText(name)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(System.currentTimeMillis().toInt(), n)
        } catch (e: Throwable) {
            CrashLog.save(applicationContext, "通知失敗：\n" + Log.getStackTraceString(e))
        }
    }

    // ───────────── 儲存 ─────────────

    private fun processAndSave(
        pfd: ParcelFileDescriptor?,
        rawName: String,
        sizeText: String,
        isMono: Boolean,
        isFullImg: Boolean,
        cropHF: Boolean,
        layout: Int
    ): Saved {
        val source = pfd ?: error("沒有收到列印資料")
        val layoutTag = if (isFullImg) "" else when (layout) {
            LAYOUT_BOOKLET -> "_小冊子"
            2 -> "_2合1"
            4 -> "_4合1"
            else -> ""
        }
        val mode = (if (isMono) "黑白" else "彩色") + (if (cropHF) "_去頁首尾" else "") + layoutTag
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
            val uri = writeToDownloads(fileName, mime) { out ->
                if (!isFullImg && !isMono && !cropHF && layout == 1) {
                    // 彩色、不裁切的 PDF：原樣複製
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.copyTo(out) }
                    return@writeToDownloads
                }
                pageCount = renderDocument(descriptor, out, isMono, isFullImg, cropHF, layout)
            }
            Saved(fileName, pageCount, uri)
        }
    }

    /** 寫入公用「下載」資料夾，回傳檔案 Uri；失敗時會清掉半成品檔案。 */
    private fun writeToDownloads(fileName: String, mime: String, writer: (OutputStream) -> Unit): Uri {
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
            return uri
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
            return Uri.fromFile(file)
        }
    }

    // ───────────── 渲染 ─────────────

    /** 重繪文件並輸出，回傳頁數。 */
    private fun renderDocument(
        sourcePfd: ParcelFileDescriptor,
        out: OutputStream,
        isMono: Boolean,
        isFullImg: Boolean,
        cropHF: Boolean,
        layout: Int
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
                    } else if (layout == LAYOUT_BOOKLET) {
                        renderBooklet(renderer, count, out, paint, cropHF)
                    } else if (layout == 2 || layout == 4) {
                        renderNUp(renderer, count, out, paint, cropHF, layout)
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

    /** 掃描頁面，去掉上下純白邊界。回傳 (上方裁掉的 pt, 保留高度 pt)。 */
    private fun contentRange(page: PdfRenderer.Page, cropHF: Boolean): Pair<Float, Int> {
        val (baseTop, baseH) = visibleRange(page.height, cropHF)
        val s = 0.5f
        val bmp = renderPageBitmap(page, s, baseTop, baseH)
        try {
            val w = bmp.width
            val h = bmp.height
            val row = IntArray(w)
            fun hasInk(y: Int): Boolean {
                bmp.getPixels(row, 0, w, 0, y, w, 1)
                for (p in row) {
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    if (minOf(r, g, b) < 250) return true // 淺灰邊框也算內容
                }
                return false
            }
            var first = 0
            while (first < h && !hasInk(first)) first++
            if (first >= h) return baseTop to baseH // 整頁空白就維持原樣
            var last = h - 1
            while (last > first && !hasInk(last)) last--

            val pad = 3f
            val top = (first / s - pad).coerceAtLeast(0f)
            val bottom = ((last + 1) / s + pad).coerceAtMost(baseH.toFloat())
            return (baseTop + top) to (bottom - top).toInt().coerceAtLeast(1)
        } finally {
            bmp.recycle()
        }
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

    /** 全圖列印：所有頁面由上到下合併成一張 PNG（自動去掉每頁上下空白）。 */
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
                val (topPt, visH) = contentRange(p, cropHF)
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

    /** 把第 idx 頁（0 起算）等比縮放、置中畫進 cell；idx 超出頁數就留白。 */
    private fun placePage(
        canvas: Canvas,
        renderer: PdfRenderer,
        idx: Int,
        count: Int,
        cell: RectF,
        paint: Paint?,
        cropHF: Boolean
    ) {
        if (idx < 0 || idx >= count) return
        renderer.openPage(idx).use { page ->
            val (topPt, visH) = visibleRange(page.height, cropHF)
            val fit = minOf(cell.width() / page.width, cell.height() / visH)
            val renderScale = minOf(fit * 3f, MAX_PAGE_PIXELS / maxOf(page.width, visH))
            val bmp = renderPageBitmap(page, renderScale, topPt, visH)
            try {
                val dw = page.width * fit
                val dh = visH * fit
                val l = cell.left + (cell.width() - dw) / 2f
                val t = cell.top + (cell.height() - dh) / 2f
                val p = Paint(paint ?: Paint()).apply { isFilterBitmap = true }
                canvas.drawBitmap(bmp, null, RectF(l, t, l + dw, t + dh), p)
            } finally {
                bmp.recycle()
            }
        }
    }

    /**
     * 小冊子：頁數補到 4 的倍數，依騎馬釘順序排版，每張紙正反各放 2 頁（橫向）。
     * 例如 8 頁：[8,1] [2,7] [6,3] [4,5]。印出後雙面（短邊翻轉）對折即成冊。
     */
    private fun renderBooklet(
        renderer: PdfRenderer,
        count: Int,
        out: OutputStream,
        paint: Paint?,
        cropHF: Boolean
    ) {
        val (pw, ph) = renderer.openPage(0).use { it.width to it.height }
        val sheetW = maxOf(pw, ph)
        val sheetH = minOf(pw, ph)
        val total = ((count + 3) / 4) * 4
        val doc = PdfDocument()
        try {
            var pageNo = 1
            for (k in 0 until total / 4) {
                val sides = listOf(
                    (total - 1 - 2 * k) to (2 * k),       // 正面：左、右
                    (2 * k + 1) to (total - 2 - 2 * k)    // 背面：左、右
                )
                for ((left, right) in sides) {
                    val info = PdfDocument.PageInfo.Builder(sheetW, sheetH, pageNo++).create()
                    val pg = doc.startPage(info)
                    val half = sheetW / 2f
                    placePage(pg.canvas, renderer, left, count,
                        RectF(0f, 0f, half, sheetH.toFloat()), paint, cropHF)
                    placePage(pg.canvas, renderer, right, count,
                        RectF(half, 0f, sheetW.toFloat(), sheetH.toFloat()), paint, cropHF)
                    doc.finishPage(pg)
                }
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    /** 多頁合併：perSheet = 2（橫向左右）或 4（直向 2x2），依頁序由左到右、由上到下。 */
    private fun renderNUp(
        renderer: PdfRenderer,
        count: Int,
        out: OutputStream,
        paint: Paint?,
        cropHF: Boolean,
        perSheet: Int
    ) {
        val (pw, ph) = renderer.openPage(0).use { it.width to it.height }
        val cols = 2
        val rows = if (perSheet == 4) 2 else 1
        val sheetW = if (perSheet == 4) pw else maxOf(pw, ph)
        val sheetH = if (perSheet == 4) ph else minOf(pw, ph)
        val cellW = sheetW / cols.toFloat()
        val cellH = sheetH / rows.toFloat()
        val doc = PdfDocument()
        try {
            val sheets = (count + perSheet - 1) / perSheet
            for (s in 0 until sheets) {
                val info = PdfDocument.PageInfo.Builder(sheetW, sheetH, s + 1).create()
                val pg = doc.startPage(info)
                for (i in 0 until perSheet) {
                    val col = i % cols
                    val row = i / cols
                    val cell = RectF(col * cellW, row * cellH, (col + 1) * cellW, (row + 1) * cellH)
                    placePage(pg.canvas, renderer, s * perSheet + i, count, cell, paint, cropHF)
                }
                doc.finishPage(pg)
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
