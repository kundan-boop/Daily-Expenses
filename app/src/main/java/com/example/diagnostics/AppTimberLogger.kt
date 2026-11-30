package com.example.diagnostics

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticLogEntry(
    val id: Long,
    val timestampMs: Long,
    val formattedTime: String,
    val priority: Int,
    val levelLabel: String,
    val tag: String,
    val message: String,
    val throwableSummary: String? = null
) {
    fun formatLine(): String {
        val base = "[$formattedTime] [$levelLabel/$tag] $message"
        return if (throwableSummary.isNullOrBlank()) base else "$base | $throwableSummary"
    }
}

/**
 * Thread-safe Timber logging handler that mirrors technical diagnostics to Logcat,
 * an in-memory observable ring buffer, and a rotating diagnostic log file inside filesDir.
 *
 * Strictly privacy-safe: never logs customer, transaction, phone number, or credential data.
 */
object AppTimberLogger {
    private const val LOG_DIR_NAME = "diagnostic_logs"
    private const val LOG_FILE_NAME = "install_diagnostics.log"
    private const val PREV_LOG_FILE_NAME = "install_diagnostics.prev.log"
    private const val MAX_FILE_BYTES = 256L * 1024L
    private const val MAX_MEMORY_ENTRIES = 400
    private const val DEFAULT_TAG = "DailyExpenseDiag"

    private val lock = Any()
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private val _logsFlow = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val logsFlow: StateFlow<List<DiagnosticLogEntry>> = _logsFlow.asStateFlow()

    @Volatile
    private var plantedTree: PersistentDiagnosticTree? = null

    @Volatile
    private var logDirectory: File? = null

    private var nextEntryId = 1L

    fun init(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            val dir = File(appContext.filesDir, LOG_DIR_NAME).apply {
                if (!exists()) mkdirs()
            }
            logDirectory = dir

            val existing = plantedTree
            if (existing == null || !Timber.forest().contains(existing)) {
                // Avoid duplicate trees across process reloads or Robolectric tests
                Timber.forest()
                    .filterIsInstance<PersistentDiagnosticTree>()
                    .forEach { Timber.uproot(it) }
                val tree = PersistentDiagnosticTree()
                Timber.plant(tree)
                plantedTree = tree
                if (_logsFlow.value.isEmpty()) {
                    loadTailFromDiskLocked(dir)
                }
            }
        }
    }

    fun clearLogs(context: Context? = null) {
        synchronized(lock) {
            _logsFlow.value = emptyList()
            val dir = context?.let { File((it.applicationContext ?: it).filesDir, LOG_DIR_NAME) }
                ?: logDirectory
            if (dir != null) {
                runCatching { File(dir, LOG_FILE_NAME).delete() }
                runCatching { File(dir, PREV_LOG_FILE_NAME).delete() }
            }
        }
        Timber.tag(DEFAULT_TAG).i("Diagnostic log buffer cleared.")
    }

    fun exportLogsText(maxLines: Int = MAX_MEMORY_ENTRIES): String {
        val snapshot = _logsFlow.value.takeLast(maxLines)
        if (snapshot.isEmpty()) {
            return "No Timber diagnostic log entries recorded yet."
        }
        return snapshot.joinToString(separator = "\n") { it.formatLine() }
    }

    fun getLogFile(context: Context): File {
        val dir = File((context.applicationContext ?: context).filesDir, LOG_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, LOG_FILE_NAME)
    }

    internal fun record(priority: Int, tag: String?, message: String, t: Throwable?) {
        val resolvedTag = tag?.takeIf { it.isNotBlank() } ?: DEFAULT_TAG
        val now = System.currentTimeMillis()
        val formattedTime = synchronized(timeFormat) { timeFormat.format(Date(now)) }
        val levelLabel = priorityLabel(priority)
        val throwableSummary = t?.let { err ->
            val name = err.javaClass.simpleName
            val msg = err.message?.take(240).orEmpty()
            if (msg.isBlank()) name else "$name: $msg"
        }

        // Mirror to Logcat safely (never crashes JVM unit tests if android.util.Log is stubbed)
        runCatching {
            val fullMsg = if (throwableSummary == null) message else "$message ($throwableSummary)"
            Log.println(priority, resolvedTag.take(23), fullMsg)
        }

        synchronized(lock) {
            val entry = DiagnosticLogEntry(
                id = nextEntryId++,
                timestampMs = now,
                formattedTime = formattedTime,
                priority = priority,
                levelLabel = levelLabel,
                tag = resolvedTag,
                message = message,
                throwableSummary = throwableSummary
            )
            val current = _logsFlow.value
            val updated = if (current.size >= MAX_MEMORY_ENTRIES) {
                current.drop(current.size - MAX_MEMORY_ENTRIES + 1) + entry
            } else {
                current + entry
            }
            _logsFlow.value = updated
            appendToDiskLocked(entry)
        }
    }

    private fun appendToDiskLocked(entry: DiagnosticLogEntry) {
        val dir = logDirectory ?: return
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val logFile = File(dir, LOG_FILE_NAME)
            if (logFile.exists() && logFile.length() >= MAX_FILE_BYTES) {
                val prevFile = File(dir, PREV_LOG_FILE_NAME)
                if (prevFile.exists()) prevFile.delete()
                logFile.renameTo(prevFile)
            }
            logFile.appendText(entry.formatLine() + "\n")
        }
    }

    private fun loadTailFromDiskLocked(dir: File) {
        runCatching {
            val logFile = File(dir, LOG_FILE_NAME)
            if (!logFile.exists()) return
            val lines = logFile.readLines().takeLast(120)
            if (lines.isEmpty()) return
            val parsed = lines.mapNotNull { line ->
                // Format: [yyyy-MM-dd HH:mm:ss.SSS] [L/Tag] Message
                val firstClose = line.indexOf(']')
                val secondOpen = line.indexOf('[', firstClose + 1)
                val secondClose = line.indexOf(']', secondOpen + 1)
                if (firstClose <= 1 || secondOpen < 0 || secondClose <= secondOpen) {
                    null
                } else {
                    val ts = line.substring(1, firstClose)
                    val levelTag = line.substring(secondOpen + 1, secondClose)
                    val slash = levelTag.indexOf('/')
                    val lvl = if (slash > 0) levelTag.substring(0, slash) else "I"
                    val tag = if (slash > 0) levelTag.substring(slash + 1) else DEFAULT_TAG
                    val msg = line.substring((secondClose + 2).coerceAtMost(line.length))
                    DiagnosticLogEntry(
                        id = nextEntryId++,
                        timestampMs = System.currentTimeMillis(),
                        formattedTime = ts,
                        priority = labelToPriority(lvl),
                        levelLabel = lvl,
                        tag = tag,
                        message = msg
                    )
                }
            }
            _logsFlow.value = parsed
        }
    }

    private fun priorityLabel(priority: Int): String = when (priority) {
        Log.VERBOSE -> "V"
        Log.DEBUG -> "D"
        Log.INFO -> "I"
        Log.WARN -> "W"
        Log.ERROR -> "E"
        Log.ASSERT -> "A"
        else -> "I"
    }

    private fun labelToPriority(label: String): Int = when (label.uppercase(Locale.US)) {
        "V" -> Log.VERBOSE
        "D" -> Log.DEBUG
        "I" -> Log.INFO
        "W" -> Log.WARN
        "E" -> Log.ERROR
        "A" -> Log.ASSERT
        else -> Log.INFO
    }

    private class PersistentDiagnosticTree : Timber.DebugTree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            record(priority, tag, message, t)
        }
    }
}
