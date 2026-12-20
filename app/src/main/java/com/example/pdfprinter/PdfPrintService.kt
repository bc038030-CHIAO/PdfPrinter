package com.example.pdfprinter

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.print.PrintJobId
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object CrashLog {
    private const val PREF = "crashlog"

    @Volatile
    private var installed = false

    @Synchronized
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
    private val folderName = "治喬開發APP"

    // 被取消的工作（背景執行緒會讀，所以用 thread-safe 集合）
    private val cancelledJobs: MutableSet<PrintJobId> = ConcurrentHashMap.newKeySet()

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
            // 300 dpi：大尺寸紙張下較不容易記憶體不足
            .addResolution(PrintAttributes.Resolution("r300", "300 dpi", 300, 300), true)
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
        val jobId: PrintJobId
        val rawName: String
        val mode: String
        val sizeText: String
        try {
            printJob.start()
            jobId = printJob.id
            val info = printJob.info
            rawName = info.label ?: "document"
            val attrs = info.attributes
            mode = if (attrs?.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME) "黑白" else "彩色"
            sizeText = attrs?.mediaSize?.id?.removePrefix("ISO_") ?: "A4"
            pfd = printJob.document.data
        } catch (e: Throwable) {
            CrashLog.save(applicationContext, "讀取列印資料失敗：\n" + Log.getStackTraceString(e))
            safely { printJob.fail(e.message ?: "讀取失敗") }
            toast("列印失敗：${e.message}")
            return
        }

        Thread {
            try {
                val saved = savePdf(pfd, rawName, sizeText, mode) { cancelledJobs.contains(jobId) }
                runOnMain {
                    cancelledJobs.remove(jobId)
                    if (saved != null) {
                        safely { printJob.complete() }
                    }
                    // saved == null 代表使用者已取消，工作狀態已是 CANCELED，不要再 complete
                }
                if (saved != null) toast("已儲存：$saved")
            } catch (e: Throwable) {
                CrashLog.save(applicationContext, "寫入 PDF 失敗：\n" + Log.getStackTraceString(e))
                runOnMain {
                    cancelledJobs.remove(jobId)
                    safely { printJob.fail(e.message ?: "儲存失敗") }
                }
                toast("列印失敗：${e.message}")
            }
        }.start()
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        // 先登記取消，背景執行緒複製資料時會檢查並中止
        safely { cancelledJobs.add(printJob.id) }
        safely { printJob.cancel() }
    }

    /**
     * 儲存 PDF。回傳檔名；若中途被取消則回傳 null（並清掉半成品）。
     */
    private fun savePdf(
        pfd: ParcelFileDescriptor?,
        rawName: String,
        sizeText: String,
        mode: String,
        isCancelled: () -> Boolean
    ): String? {
        val source = pfd ?: error("沒有收到列印資料")
        try {
            val safe = rawName
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
                .trim()
                .take(80)
                .ifEmpty { "document" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = "${safe}_${sizeText}_${mode}_$stamp.pdf"

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveWithMediaStore(source, fileName, isCancelled)
            } else {
                saveLegacy(source, fileName, isCancelled)
            }
        } finally {
            try { source.close() } catch (_: Throwable) {}
        }
    }

    /** Android 10+：用 MediaStore，寫入期間設 IS_PENDING，其他 App 看不到半成品。 */
    private fun saveWithMediaStore(
        source: ParcelFileDescriptor,
        fileName: String,
        isCancelled: () -> Boolean
    ): String? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/" + folderName)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri: Uri = contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
            ?: error("無法建立檔案")

        try {
            val out = contentResolver.openOutputStream(uri) ?: error("無法開啟輸出串流")
            val completed = out.use { copy(FileInputStream(source.fileDescriptor), it, isCancelled) }
            if (!completed) {
                contentResolver.delete(uri, null, null)
                return null
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
            return fileName
        } catch (e: Throwable) {
            // 失敗時刪掉半成品，避免留下 0 byte 檔案
            try { contentResolver.delete(uri, null, null) } catch (_: Throwable) {}
            throw e
        }
    }

    /**
     * Android 9 以下：直接寫到 Documents 資料夾。
     * 注意：需要 WRITE_EXTERNAL_STORAGE 權限；PrintService 沒有畫面可以申請，
     * 使用者必須先在設定裡手動授權，否則會寫入失敗。
     */
    @Suppress("DEPRECATION")
    private fun saveLegacy(
        source: ParcelFileDescriptor,
        fileName: String,
        isCancelled: () -> Boolean
    ): String? {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            folderName
        )
        if (!dir.exists() && !dir.mkdirs()) error("無法建立資料夾")
        val file = File(dir, fileName)
        try {
            val completed = FileOutputStream(file).use {
                copy(FileInputStream(source.fileDescriptor), it, isCancelled)
            }
            if (!completed) {
                file.delete()
                return null
            }
            return fileName
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    /** 複製資料，每個區塊檢查是否被取消。回傳 true = 完成，false = 被取消。 */
    private fun copy(input: InputStream, output: OutputStream, isCancelled: () -> Boolean): Boolean {
        input.use {
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (isCancelled()) return false
                val n = input.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
            }
        }
        output.flush()
        return true
    }

    private inline fun safely(block: () -> Unit) {
        try { block() } catch (_: Throwable) {}
    }

    private fun runOnMain(block: () -> Unit) {
        Handler(mainLooper).post(block)
    }

    private fun toast(msg: String) {
        runOnMain {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
        }
    }
}
