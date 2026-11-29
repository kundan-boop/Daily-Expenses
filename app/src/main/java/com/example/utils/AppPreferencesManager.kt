package com.example.utils

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ThemeMode(val label: String) {
    SYSTEM("System Default"),
    LIGHT("Light Mode"),
    DARK("Dark Mode")
}

/**
 * Isolated SharedPreferences manager ("app_settings_prefs") for new settings & toggles
 * so existing "user_prefs" and "backup_prefs" files and keys remain 100% untouched on upgrade.
 */
object AppPreferencesManager {
    private const val PREFS_NAME = "app_settings_prefs"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_LANGUAGE = "app_language"
    private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
    private const val KEY_DUE_REMINDER_HOUR = "due_reminder_hour"
    private const val KEY_DUE_REMINDER_MINUTE = "due_reminder_minute"
    private const val KEY_AUTO_DUE_SMS_ENABLED = "auto_due_sms_enabled"
    private const val KEY_SMS_SENT_DATE_PREFIX = "due_sms_sent_date_"
    private const val KEY_DRIVE_AUTO_BACKUP = "drive_auto_backup_enabled"

    private val _themeModeFlow = MutableStateFlow(ThemeMode.SYSTEM)
    val themeModeFlow: StateFlow<ThemeMode> = _themeModeFlow.asStateFlow()

    private val _languageFlow = MutableStateFlow("English")
    val languageFlow: StateFlow<String> = _languageFlow.asStateFlow()

    private val _notificationsEnabledFlow = MutableStateFlow(true)
    val notificationsEnabledFlow: StateFlow<Boolean> = _notificationsEnabledFlow.asStateFlow()
    val dueReminderEnabledFlow: StateFlow<Boolean> = _notificationsEnabledFlow.asStateFlow()

    private val _dueReminderHourFlow = MutableStateFlow(9)
    val dueReminderHourFlow: StateFlow<Int> = _dueReminderHourFlow.asStateFlow()

    private val _dueReminderMinuteFlow = MutableStateFlow(0)
    val dueReminderMinuteFlow: StateFlow<Int> = _dueReminderMinuteFlow.asStateFlow()

    private val _autoDueSmsEnabledFlow = MutableStateFlow(false)
    val autoDueSmsEnabledFlow: StateFlow<Boolean> = _autoDueSmsEnabledFlow.asStateFlow()

    private val _driveAutoBackupEnabledFlow = MutableStateFlow(true)
    val driveAutoBackupEnabledFlow: StateFlow<Boolean> = _driveAutoBackupEnabledFlow.asStateFlow()

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedTheme = prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        _themeModeFlow.value = runCatching { ThemeMode.valueOf(savedTheme ?: ThemeMode.SYSTEM.name) }
            .getOrDefault(ThemeMode.SYSTEM)
        _languageFlow.value = prefs.getString(KEY_LANGUAGE, "English") ?: "English"
        _notificationsEnabledFlow.value = prefs.getBoolean(KEY_NOTIFICATIONS_ENABLED, true)
        _dueReminderHourFlow.value = prefs.getInt(KEY_DUE_REMINDER_HOUR, 9).coerceIn(0, 23)
        _dueReminderMinuteFlow.value = prefs.getInt(KEY_DUE_REMINDER_MINUTE, 0).coerceIn(0, 59)
        _autoDueSmsEnabledFlow.value = prefs.getBoolean(KEY_AUTO_DUE_SMS_ENABLED, false)
        _driveAutoBackupEnabledFlow.value = prefs.getBoolean(KEY_DRIVE_AUTO_BACKUP, true)
    }

    fun setThemeMode(context: Context, mode: ThemeMode) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.name)
            .apply()
        _themeModeFlow.value = mode
    }

    fun setLanguage(context: Context, language: String) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE, language)
            .apply()
        _languageFlow.value = language
    }

    fun isDueReminderEnabled(context: Context): Boolean {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_NOTIFICATIONS_ENABLED, true)
    }

    fun getDueReminderHour(context: Context): Int {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_DUE_REMINDER_HOUR, 9).coerceIn(0, 23)
    }

    fun getDueReminderMinute(context: Context): Int {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_DUE_REMINDER_MINUTE, 0).coerceIn(0, 59)
    }

    fun setNotificationsEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled)
            .apply()
        _notificationsEnabledFlow.value = enabled
        if (enabled) {
            DueReminderHelper.scheduleDailyDueReminder(
                context = context,
                hour = _dueReminderHourFlow.value,
                minute = _dueReminderMinuteFlow.value
            )
        } else {
            DueReminderHelper.cancelDueReminder(context)
        }
    }

    fun setDueReminderEnabled(context: Context, enabled: Boolean) {
        setNotificationsEnabled(context, enabled)
    }

    fun setDueReminderTime(context: Context, hour: Int, minute: Int) {
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DUE_REMINDER_HOUR, safeHour)
            .putInt(KEY_DUE_REMINDER_MINUTE, safeMinute)
            .apply()
        _dueReminderHourFlow.value = safeHour
        _dueReminderMinuteFlow.value = safeMinute
        if (isDueReminderEnabled(context)) {
            DueReminderHelper.scheduleDailyDueReminder(context, safeHour, safeMinute)
        }
    }

    fun isAutoDueSmsEnabled(context: Context): Boolean {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_DUE_SMS_ENABLED, false)
    }

    fun setAutoDueSmsEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_DUE_SMS_ENABLED, enabled)
            .apply()
        _autoDueSmsEnabledFlow.value = enabled
    }

    fun getLocalDateKey(nowMillis: Long = System.currentTimeMillis()): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMillis))
    }

    fun getDueSmsSentDate(context: Context, customerId: Long): String? {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("$KEY_SMS_SENT_DATE_PREFIX$customerId", null)
    }

    fun wasDueSmsSentToday(
        context: Context,
        customerId: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val lastSent = getDueSmsSentDate(context, customerId) ?: return false
        return lastSent == getLocalDateKey(nowMillis)
    }

    fun markDueSmsSentToday(
        context: Context,
        customerId: Long,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("$KEY_SMS_SENT_DATE_PREFIX$customerId", getLocalDateKey(nowMillis))
            .apply()
    }

    fun isDriveAutoBackupEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DRIVE_AUTO_BACKUP, true)
    }

    fun setDriveAutoBackupEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DRIVE_AUTO_BACKUP, enabled)
            .apply()
        _driveAutoBackupEnabledFlow.value = enabled
    }
}
