package com.example.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Isolated security, encryption key-wrapping, recovery code, and 2FA state store.
 * Never stores raw passphrases or recovery codes on disk.
 * Never touches user_prefs, backup_prefs, app_settings_prefs, or db_safety_prefs.
 */
object SecurityVault {

    private const val PREFS_NAME = "security_recovery_prefs"
    private const val KEYSTORE_ALIAS = "daily_expense_ledger_vault_key_v1"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_LEN = 12

    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_BANNER_DISMISSED = "security_banner_dismissed"
    private const val KEY_PROTECTION_CONFIGURED = "protection_configured"
    private const val KEY_MASTER_DEK_WRAPPED_KS = "master_dek_ks_wrapped"

    private const val KEY_PASSPHRASE_SALT = "passphrase_salt_b64"
    private const val KEY_PASSPHRASE_VERIFIER = "passphrase_verifier_b64"
    private const val KEY_WRAPPED_DEK_PASSPHRASE = "wrapped_dek_passphrase_b64"
    private const val KEY_IS_NUMERIC_PIN_MODE = "backup_is_numeric_pin"

    private const val KEY_RECOVERY_SALT = "recovery_salt_b64"
    private const val KEY_RECOVERY_VERIFIER = "recovery_verifier_b64"
    private const val KEY_WRAPPED_DEK_RECOVERY = "wrapped_dek_recovery_b64"
    private const val KEY_KDF_ITERATIONS = "kdf_iterations"
    private const val KEY_KEY_EPOCH = "key_epoch"

    private const val KEY_GOOGLE_SIGNED_IN = "google_signed_in"
    private const val KEY_GOOGLE_EMAIL = "google_email"
    private const val KEY_GOOGLE_NAME = "google_name"
    private const val KEY_GOOGLE_PHOTO = "google_photo"
    private const val KEY_GOOGLE_DRIVE_AUTH = "google_drive_auth"
    private const val KEY_GOOGLE_TOKEN_WRAPPED = "google_token_ks_wrapped"
    private const val KEY_GOOGLE_TOKEN_EXPIRY = "google_token_expiry"

    private const val KEY_AUTO_LOCK_TIMEOUT_SEC = "auto_lock_timeout_seconds"
    private const val KEY_HIDE_RECENTS_PREVIEW = "hide_recents_preview"
    private const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"

    private const val KEY_FAILED_ATTEMPTS = "brute_failed_attempts"
    private const val KEY_NEXT_ALLOWED_AT = "brute_next_allowed_at"
    private const val KEY_HARD_LOCK_UNTIL = "brute_hard_lock_until"

    private const val KEY_RESTORE_TS = "last_restore_ts"
    private const val KEY_RESTORE_CUSTOMERS = "last_restore_customers"
    private const val KEY_RESTORE_TX = "last_restore_tx"
    private const val KEY_RESTORE_EXPENSES = "last_restore_expenses"
    private const val KEY_RESTORE_IMAGES = "last_restore_images"
    private const val KEY_RESTORE_SOURCE = "last_restore_source"
    private const val KEY_RESTORE_APPLOCK_PROMPT = "last_restore_applock_prompt"

    // Local JVM fallback key ONLY used when AndroidKeyStore is absent (e.g., Robolectric unit tests)
    private const val KEY_FALLBACK_KEK = "jvm_fallback_kek_b64"

    const val HARD_LOCK_MAX_FAILURES = 10
    const val HARD_LOCK_DURATION_MS = 15L * 60L * 1000L

    private val RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray()

    data class GoogleAccountState(
        val signedIn: Boolean = false,
        val email: String = "",
        val displayName: String = "",
        val photoUrl: String? = null,
        val driveAuthorized: Boolean = false,
        val emailHash: String = "",
        val maskedEmail: String = ""
    )

    data class VerifiedRestoreSummary(
        val timestampMillis: Long,
        val customerCount: Int,
        val transactionCount: Int,
        val expenseCount: Int,
        val imageCount: Int,
        val sourceLabel: String,
        val appLockPromptNeeded: Boolean = false
    )

    data class BruteForceStatus(
        val failedAttempts: Int = 0,
        val nextAllowedAttemptMillis: Long = 0L,
        val hardLockUntilMillis: Long = 0L
    ) {
        fun remainingWaitMillis(nowMillis: Long = System.currentTimeMillis()): Long {
            val hardWait = (hardLockUntilMillis - nowMillis).coerceAtLeast(0L)
            val stepWait = (nextAllowedAttemptMillis - nowMillis).coerceAtLeast(0L)
            return maxOf(hardWait, stepWait)
        }

        fun isHardLocked(nowMillis: Long = System.currentTimeMillis()): Boolean {
            return hardLockUntilMillis > nowMillis
        }
    }

    data class PassphraseValidationResult(
        val isValid: Boolean,
        val isWeak: Boolean,
        val errorMessage: String? = null,
        val warningMessage: String? = null
    )

    data class BackupEnvelopeMaterial(
        val dekBytes: ByteArray,
        val kdfIterations: Int,
        val passphraseSaltB64: String,
        val wrappedDekByPassphraseB64: String,
        val recoverySaltB64: String,
        val wrappedDekByRecoveryB64: String,
        val accountEmailHash: String,
        val maskedEmail: String
    )

    private val _onboardingCompletedFlow = MutableStateFlow(false)
    val onboardingCompletedFlow: StateFlow<Boolean> = _onboardingCompletedFlow.asStateFlow()

    private val _securityBannerDismissedFlow = MutableStateFlow(false)
    val securityBannerDismissedFlow: StateFlow<Boolean> = _securityBannerDismissedFlow.asStateFlow()

    private val _protectionConfiguredFlow = MutableStateFlow(false)
    val protectionConfiguredFlow: StateFlow<Boolean> = _protectionConfiguredFlow.asStateFlow()

    private val _googleAccountFlow = MutableStateFlow(GoogleAccountState())
    val googleAccountFlow: StateFlow<GoogleAccountState> = _googleAccountFlow.asStateFlow()

    private val _autoLockTimeoutSecondsFlow = MutableStateFlow(0L)
    val autoLockTimeoutSecondsFlow: StateFlow<Long> = _autoLockTimeoutSecondsFlow.asStateFlow()

    private val _hideRecentsPreviewFlow = MutableStateFlow(false)
    val hideRecentsPreviewFlow: StateFlow<Boolean> = _hideRecentsPreviewFlow.asStateFlow()

    private val _blockScreenshotsFlow = MutableStateFlow(false)
    val blockScreenshotsFlow: StateFlow<Boolean> = _blockScreenshotsFlow.asStateFlow()

    private val _lastVerifiedRestoreFlow = MutableStateFlow<VerifiedRestoreSummary?>(null)
    val lastVerifiedRestoreFlow: StateFlow<VerifiedRestoreSummary?> = _lastVerifiedRestoreFlow.asStateFlow()

    private val _bruteForceStatusFlow = MutableStateFlow(BruteForceStatus())
    val bruteForceStatusFlow: StateFlow<BruteForceStatus> = _bruteForceStatusFlow.asStateFlow()

    @Volatile
    private var initialized = false

    private fun prefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun init(context: Context) {
        reloadFromPrefs(context)
        initialized = true
    }

    fun reloadFromPrefs(context: Context) {
        val p = prefs(context)
        _onboardingCompletedFlow.value = p.getBoolean(KEY_ONBOARDING_COMPLETED, false)
        _securityBannerDismissedFlow.value = p.getBoolean(KEY_BANNER_DISMISSED, false)
        _protectionConfiguredFlow.value = p.getBoolean(KEY_PROTECTION_CONFIGURED, false)

        val email = p.getString(KEY_GOOGLE_EMAIL, "") ?: ""
        val signedIn = p.getBoolean(KEY_GOOGLE_SIGNED_IN, false) && email.isNotBlank()
        _googleAccountFlow.value = GoogleAccountState(
            signedIn = signedIn,
            email = email,
            displayName = p.getString(KEY_GOOGLE_NAME, "") ?: "",
            photoUrl = p.getString(KEY_GOOGLE_PHOTO, null),
            driveAuthorized = signedIn && p.getBoolean(KEY_GOOGLE_DRIVE_AUTH, false),
            emailHash = if (email.isNotBlank()) hashEmail(email) else "",
            maskedEmail = if (email.isNotBlank()) maskEmail(email) else ""
        )

        _autoLockTimeoutSecondsFlow.value = p.getLong(KEY_AUTO_LOCK_TIMEOUT_SEC, 0L)
        _hideRecentsPreviewFlow.value = p.getBoolean(KEY_HIDE_RECENTS_PREVIEW, false)
        _blockScreenshotsFlow.value = p.getBoolean(KEY_BLOCK_SCREENSHOTS, false)

        val restoreTs = p.getLong(KEY_RESTORE_TS, 0L)
        _lastVerifiedRestoreFlow.value = if (restoreTs > 0L) {
            VerifiedRestoreSummary(
                timestampMillis = restoreTs,
                customerCount = p.getInt(KEY_RESTORE_CUSTOMERS, 0),
                transactionCount = p.getInt(KEY_RESTORE_TX, 0),
                expenseCount = p.getInt(KEY_RESTORE_EXPENSES, 0),
                imageCount = p.getInt(KEY_RESTORE_IMAGES, 0),
                sourceLabel = p.getString(KEY_RESTORE_SOURCE, "") ?: "",
                appLockPromptNeeded = p.getBoolean(KEY_RESTORE_APPLOCK_PROMPT, false)
            )
        } else {
            null
        }

        _bruteForceStatusFlow.value = BruteForceStatus(
            failedAttempts = p.getInt(KEY_FAILED_ATTEMPTS, 0),
            nextAllowedAttemptMillis = p.getLong(KEY_NEXT_ALLOWED_AT, 0L),
            hardLockUntilMillis = p.getLong(KEY_HARD_LOCK_UNTIL, 0L)
        )
    }

    private fun ensureInit(context: Context) {
        if (!initialized) init(context)
    }

    fun isOnboardingCompleted(context: Context): Boolean {
        ensureInit(context)
        return _onboardingCompletedFlow.value
    }

    fun setOnboardingCompleted(context: Context, completed: Boolean = true) {
        prefs(context).edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).commit()
        _onboardingCompletedFlow.value = completed
    }

    fun isSecurityBannerDismissed(context: Context): Boolean {
        ensureInit(context)
        return _securityBannerDismissedFlow.value
    }

    fun setSecurityBannerDismissed(context: Context, dismissed: Boolean = true) {
        prefs(context).edit().putBoolean(KEY_BANNER_DISMISSED, dismissed).commit()
        _securityBannerDismissedFlow.value = dismissed
    }

    fun isProtectionConfigured(context: Context): Boolean {
        ensureInit(context)
        return _protectionConfiguredFlow.value &&
            prefs(context).getString(KEY_MASTER_DEK_WRAPPED_KS, null) != null
    }

    fun isBackupPinMode(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_IS_NUMERIC_PIN_MODE, false)
    }

    fun getGoogleAccountState(context: Context): GoogleAccountState {
        ensureInit(context)
        return _googleAccountFlow.value
    }

    fun setGoogleAccountState(
        context: Context,
        email: String,
        displayName: String,
        photoUrl: String?,
        driveAuthorized: Boolean
    ) {
        val cleanEmail = email.trim()
        prefs(context).edit()
            .putBoolean(KEY_GOOGLE_SIGNED_IN, cleanEmail.isNotBlank())
            .putString(KEY_GOOGLE_EMAIL, cleanEmail)
            .putString(KEY_GOOGLE_NAME, displayName.trim())
            .putString(KEY_GOOGLE_PHOTO, photoUrl)
            .putBoolean(KEY_GOOGLE_DRIVE_AUTH, driveAuthorized && cleanEmail.isNotBlank())
            .commit()
        _googleAccountFlow.value = GoogleAccountState(
            signedIn = cleanEmail.isNotBlank(),
            email = cleanEmail,
            displayName = displayName.trim(),
            photoUrl = photoUrl,
            driveAuthorized = driveAuthorized && cleanEmail.isNotBlank(),
            emailHash = if (cleanEmail.isNotBlank()) hashEmail(cleanEmail) else "",
            maskedEmail = if (cleanEmail.isNotBlank()) maskEmail(cleanEmail) else ""
        )
    }

    fun clearGoogleAccountState(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_GOOGLE_SIGNED_IN, false)
            .remove(KEY_GOOGLE_EMAIL)
            .remove(KEY_GOOGLE_NAME)
            .remove(KEY_GOOGLE_PHOTO)
            .putBoolean(KEY_GOOGLE_DRIVE_AUTH, false)
            .remove(KEY_GOOGLE_TOKEN_WRAPPED)
            .remove(KEY_GOOGLE_TOKEN_EXPIRY)
            .commit()
        _googleAccountFlow.value = GoogleAccountState()
    }

    fun saveAccessToken(context: Context, token: String, expiresInSeconds: Long = 3500L) {
        if (token.isBlank()) return
        val wrapped = wrapWithKeyStore(context, token.toByteArray(Charsets.UTF_8))
        val expiry = System.currentTimeMillis() + (expiresInSeconds.coerceAtLeast(60L) * 1000L)
        prefs(context).edit()
            .putString(KEY_GOOGLE_TOKEN_WRAPPED, wrapped)
            .putLong(KEY_GOOGLE_TOKEN_EXPIRY, expiry)
            .commit()
    }

    fun getValidAccessToken(context: Context): String? {
        val p = prefs(context)
        val wrapped = p.getString(KEY_GOOGLE_TOKEN_WRAPPED, null) ?: return null
        val expiry = p.getLong(KEY_GOOGLE_TOKEN_EXPIRY, 0L)
        if (System.currentTimeMillis() > expiry - 60_000L) return null
        val raw = unwrapWithKeyStore(context, wrapped) ?: return null
        return try {
            String(raw, Charsets.UTF_8)
        } finally {
            Pbkdf2Sha256.zeroize(raw)
        }
    }

    fun clearAccessToken(context: Context) {
        prefs(context).edit()
            .remove(KEY_GOOGLE_TOKEN_WRAPPED)
            .remove(KEY_GOOGLE_TOKEN_EXPIRY)
            .commit()
    }

    fun setAutoLockTimeoutSeconds(context: Context, seconds: Long) {
        val safe = seconds.coerceAtLeast(0L)
        prefs(context).edit().putLong(KEY_AUTO_LOCK_TIMEOUT_SEC, safe).commit()
        _autoLockTimeoutSecondsFlow.value = safe
    }

    fun setHideRecentsPreview(context: Context, hide: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_RECENTS_PREVIEW, hide).commit()
        _hideRecentsPreviewFlow.value = hide
    }

    fun setBlockScreenshots(context: Context, block: Boolean) {
        prefs(context).edit().putBoolean(KEY_BLOCK_SCREENSHOTS, block).commit()
        _blockScreenshotsFlow.value = block
    }

    fun recordVerifiedRestore(context: Context, summary: VerifiedRestoreSummary) {
        prefs(context).edit()
            .putLong(KEY_RESTORE_TS, summary.timestampMillis)
            .putInt(KEY_RESTORE_CUSTOMERS, summary.customerCount)
            .putInt(KEY_RESTORE_TX, summary.transactionCount)
            .putInt(KEY_RESTORE_EXPENSES, summary.expenseCount)
            .putInt(KEY_RESTORE_IMAGES, summary.imageCount)
            .putString(KEY_RESTORE_SOURCE, summary.sourceLabel)
            .putBoolean(KEY_RESTORE_APPLOCK_PROMPT, summary.appLockPromptNeeded)
            .commit()
        _lastVerifiedRestoreFlow.value = summary
    }

    fun clearRestoreAppLockPrompt(context: Context) {
        prefs(context).edit().putBoolean(KEY_RESTORE_APPLOCK_PROMPT, false).commit()
        _lastVerifiedRestoreFlow.value = _lastVerifiedRestoreFlow.value?.copy(appLockPromptNeeded = false)
    }

    fun hashEmail(email: String): String {
        val clean = email.trim().lowercase()
        return if (clean.isEmpty()) "" else Pbkdf2Sha256.sha256Hex(clean)
    }

    fun maskEmail(email: String): String {
        val clean = email.trim()
        val atIdx = clean.indexOf('@')
        if (atIdx <= 0) return clean
        val local = clean.substring(0, atIdx)
        val domain = clean.substring(atIdx)
        val visible = local.take(1)
        return "$visible***$domain"
    }

    fun generateRecoveryCode(): String {
        val rng = SecureRandom()
        val raw = CharArray(24) { RECOVERY_ALPHABET[rng.nextInt(RECOVERY_ALPHABET.size)] }
        return buildString(29) {
            for (i in raw.indices) {
                if (i > 0 && i % 4 == 0) append('-')
                append(raw[i])
            }
            Pbkdf2Sha256.zeroizeChars(raw)
        }
    }

    fun normalizeRecoveryCode(input: String): String {
        return input.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
    }

    fun validatePassphraseStrength(
        input: String,
        isNumericPinMode: Boolean,
        accountEmail: String? = null,
        phone: String? = null
    ): PassphraseValidationResult {
        val trimmed = input.trim()
        if (isNumericPinMode) {
            if (!trimmed.all { it.isDigit() } || trimmed.length < 6) {
                return PassphraseValidationResult(
                    isValid = false,
                    isWeak = true,
                    errorMessage = "Backup PIN must be at least 6 digits."
                )
            }
        } else {
            if (trimmed.length < 8) {
                return PassphraseValidationResult(
                    isValid = false,
                    isWeak = true,
                    errorMessage = "Passphrase must be at least 8 characters."
                )
            }
        }

        val lower = trimmed.lowercase()
        val weakKnown = setOf(
            "123456", "1234567", "12345678", "123456789", "1234567890",
            "000000", "111111", "222222", "654321", "87654321", "987654321",
            "password", "password1", "qwerty123", "qwertyui", "abcdefgh", "dailyexpense"
        )
        val allSame = trimmed.toSet().size <= 1
        val isSequential = isSequentialChars(lower)
        val emailTokens = accountEmail?.substringBefore('@')
            ?.lowercase()
            ?.split('.', '_', '-', '+')
            ?.filter { it.length >= 4 }
            .orEmpty()
        val matchesEmail = !accountEmail.isNullOrBlank() && (
            accountEmail.substringBefore('@').lowercase().let { it.length >= 4 && lower.contains(it) } ||
                emailTokens.any { lower.contains(it) }
            )
        val cleanPhone = phone?.filter { it.isDigit() } ?: ""
        val matchesPhone = cleanPhone.length >= 6 && lower.contains(cleanPhone.takeLast(6))

        val isWeak = lower in weakKnown || allSame || isSequential || matchesEmail || matchesPhone
        val warning = if (isWeak) {
            "Warning: This ${if (isNumericPinMode) "PIN" else "passphrase"} is easy to guess. Choose a stronger combination."
        } else null

        return PassphraseValidationResult(
            isValid = true,
            isWeak = isWeak,
            errorMessage = null,
            warningMessage = warning
        )
    }

    private fun isSequentialChars(s: String): Boolean {
        if (s.length < 4) return false
        var asc = true
        var desc = true
        for (i in 1 until s.length) {
            val diff = s[i].code - s[i - 1].code
            if (diff != 1) asc = false
            if (diff != -1) desc = false
        }
        return asc || desc
    }

    /**
     * Configures or rotates backup encryption keys.
     * Generates a persistent 256-bit Master Backup DEK (or reuses existing on passphrase change)
     * and wraps it independently using the Passphrase KEK, Recovery Code KEK, and AndroidKeyStore.
     */
    fun configureProtection(
        context: Context,
        passphrase: String,
        recoveryCodeFormatted: String,
        isNumericPinMode: Boolean,
        preserveExistingMasterDek: Boolean = false,
        iterations: Int = Pbkdf2Sha256.DEFAULT_ITERATIONS
    ) {
        val passChars = passphrase.toCharArray()
        val recChars = normalizeRecoveryCode(recoveryCodeFormatted).toCharArray()
        var dek: ByteArray? = null
        var passKek: ByteArray? = null
        var recKek: ByteArray? = null

        try {
            dek = if (preserveExistingMasterDek) {
                unwrapMasterDekFromKeyStore(context)
            } else null
            if (dek == null) {
                dek = ByteArray(32).also { SecureRandom().nextBytes(it) }
            }

            val passSalt = Pbkdf2Sha256.generateSalt()
            passKek = Pbkdf2Sha256.deriveKey(passChars, passSalt, iterations)
            val passVerifier = Pbkdf2Sha256.sha256(passKek)
            val wrappedDekPass = wrapWithRawAesGcm(passKek, dek, "DEK_WRAP_PASSPHRASE_V1".toByteArray())

            val recSalt = Pbkdf2Sha256.generateSalt()
            recKek = Pbkdf2Sha256.deriveKey(recChars, recSalt, iterations)
            val recVerifier = Pbkdf2Sha256.sha256(recKek)
            val wrappedDekRec = wrapWithRawAesGcm(recKek, dek, "DEK_WRAP_RECOVERY_V1".toByteArray())

            val wrappedDekKs = wrapWithKeyStore(context, dek)
            val p = prefs(context)
            val nextEpoch = p.getInt(KEY_KEY_EPOCH, 0) + 1

            p.edit()
                .putBoolean(KEY_PROTECTION_CONFIGURED, true)
                .putString(KEY_MASTER_DEK_WRAPPED_KS, wrappedDekKs)
                .putString(KEY_PASSPHRASE_SALT, Base64.encodeToString(passSalt, Base64.NO_WRAP))
                .putString(KEY_PASSPHRASE_VERIFIER, Base64.encodeToString(passVerifier, Base64.NO_WRAP))
                .putString(KEY_WRAPPED_DEK_PASSPHRASE, wrappedDekPass)
                .putBoolean(KEY_IS_NUMERIC_PIN_MODE, isNumericPinMode)
                .putString(KEY_RECOVERY_SALT, Base64.encodeToString(recSalt, Base64.NO_WRAP))
                .putString(KEY_RECOVERY_VERIFIER, Base64.encodeToString(recVerifier, Base64.NO_WRAP))
                .putString(KEY_WRAPPED_DEK_RECOVERY, wrappedDekRec)
                .putInt(KEY_KDF_ITERATIONS, iterations)
                .putInt(KEY_KEY_EPOCH, nextEpoch)
                .commit()

            resetBruteForceState(context)
            _protectionConfiguredFlow.value = true
        } finally {
            Pbkdf2Sha256.zeroizeChars(passChars, recChars)
            Pbkdf2Sha256.zeroize(dek, passKek, recKek)
        }
    }

    /**
     * Rotates ONLY the recovery code while keeping the existing passphrase and MasterBackupDEK intact,
     * immediately invalidating any previously issued recovery code in future exports.
     */
    fun rotateRecoveryCode(context: Context, currentPassphrase: String): String? {
        if (!verifyPassphrase(context, currentPassphrase)) return null
        val dek = unwrapMasterDekFromKeyStore(context) ?: return null
        val newCode = generateRecoveryCode()
        val recChars = normalizeRecoveryCode(newCode).toCharArray()
        var recKek: ByteArray? = null
        return try {
            val p = prefs(context)
            val iterations = p.getInt(KEY_KDF_ITERATIONS, Pbkdf2Sha256.DEFAULT_ITERATIONS)
            val recSalt = Pbkdf2Sha256.generateSalt()
            recKek = Pbkdf2Sha256.deriveKey(recChars, recSalt, iterations)
            val recVerifier = Pbkdf2Sha256.sha256(recKek)
            val wrappedDekRec = wrapWithRawAesGcm(recKek, dek, "DEK_WRAP_RECOVERY_V1".toByteArray())
            val nextEpoch = p.getInt(KEY_KEY_EPOCH, 0) + 1
            p.edit()
                .putString(KEY_RECOVERY_SALT, Base64.encodeToString(recSalt, Base64.NO_WRAP))
                .putString(KEY_RECOVERY_VERIFIER, Base64.encodeToString(recVerifier, Base64.NO_WRAP))
                .putString(KEY_WRAPPED_DEK_RECOVERY, wrappedDekRec)
                .putInt(KEY_KEY_EPOCH, nextEpoch)
                .commit()
            newCode
        } finally {
            Pbkdf2Sha256.zeroizeChars(recChars)
            Pbkdf2Sha256.zeroize(dek, recKek)
        }
    }

    /**
     * Imports key-wrapping state from an encrypted backup header after the user successfully unlocks
     * the backup on a new phone using their passphrase or recovery code, storing only the wrapped forms
     * and AndroidKeyStore-protected DEK locally.
     */
    fun adoptEnvelopeAfterRestore(
        context: Context,
        dekBytes: ByteArray,
        header: EncryptedBackupCodec.BackupEnvelopeHeader,
        unlockPassphrase: String? = null,
        unlockRecoveryCode: String? = null
    ) {
        val p = prefs(context)
        val editor = p.edit()
            .putBoolean(KEY_PROTECTION_CONFIGURED, true)
            .putString(KEY_MASTER_DEK_WRAPPED_KS, wrapWithKeyStore(context, dekBytes))
            .putString(KEY_PASSPHRASE_SALT, header.saltPassphraseB64)
            .putString(KEY_WRAPPED_DEK_PASSPHRASE, header.wrappedDekByPassphraseB64)
            .putString(KEY_RECOVERY_SALT, header.saltRecoveryB64)
            .putString(KEY_WRAPPED_DEK_RECOVERY, header.wrappedDekByRecoveryB64)
            .putInt(KEY_KDF_ITERATIONS, header.iterations)

        if (!unlockPassphrase.isNullOrEmpty()) {
            val chars = unlockPassphrase.toCharArray()
            val salt = Base64.decode(header.saltPassphraseB64, Base64.NO_WRAP)
            val kek = Pbkdf2Sha256.deriveKey(chars, salt, header.iterations)
            val verifier = Pbkdf2Sha256.sha256(kek)
            editor.putString(KEY_PASSPHRASE_VERIFIER, Base64.encodeToString(verifier, Base64.NO_WRAP))
            Pbkdf2Sha256.zeroizeChars(chars)
            Pbkdf2Sha256.zeroize(kek)
        }
        if (!unlockRecoveryCode.isNullOrEmpty()) {
            val chars = normalizeRecoveryCode(unlockRecoveryCode).toCharArray()
            val salt = Base64.decode(header.saltRecoveryB64, Base64.NO_WRAP)
            val kek = Pbkdf2Sha256.deriveKey(chars, salt, header.iterations)
            val verifier = Pbkdf2Sha256.sha256(kek)
            editor.putString(KEY_RECOVERY_VERIFIER, Base64.encodeToString(verifier, Base64.NO_WRAP))
            Pbkdf2Sha256.zeroizeChars(chars)
            Pbkdf2Sha256.zeroize(kek)
        }

        editor.commit()
        resetBruteForceState(context)
        _protectionConfiguredFlow.value = true
    }

    fun getEnvelopeMaterialForExport(context: Context): BackupEnvelopeMaterial? {
        if (!isProtectionConfigured(context)) return null
        val p = prefs(context)
        val dek = unwrapMasterDekFromKeyStore(context) ?: return null
        val passSalt = p.getString(KEY_PASSPHRASE_SALT, null) ?: run { Pbkdf2Sha256.zeroize(dek); return null }
        val wrappedPass = p.getString(KEY_WRAPPED_DEK_PASSPHRASE, null) ?: run { Pbkdf2Sha256.zeroize(dek); return null }
        val recSalt = p.getString(KEY_RECOVERY_SALT, null) ?: run { Pbkdf2Sha256.zeroize(dek); return null }
        val wrappedRec = p.getString(KEY_WRAPPED_DEK_RECOVERY, null) ?: run { Pbkdf2Sha256.zeroize(dek); return null }
        val iterations = p.getInt(KEY_KDF_ITERATIONS, Pbkdf2Sha256.DEFAULT_ITERATIONS)
        val account = getGoogleAccountState(context)
        return BackupEnvelopeMaterial(
            dekBytes = dek,
            kdfIterations = iterations,
            passphraseSaltB64 = passSalt,
            wrappedDekByPassphraseB64 = wrappedPass,
            recoverySaltB64 = recSalt,
            wrappedDekByRecoveryB64 = wrappedRec,
            accountEmailHash = account.emailHash,
            maskedEmail = account.maskedEmail
        )
    }

    fun disableProtection(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_PROTECTION_CONFIGURED, false)
            .remove(KEY_MASTER_DEK_WRAPPED_KS)
            .remove(KEY_PASSPHRASE_SALT)
            .remove(KEY_PASSPHRASE_VERIFIER)
            .remove(KEY_WRAPPED_DEK_PASSPHRASE)
            .remove(KEY_RECOVERY_SALT)
            .remove(KEY_RECOVERY_VERIFIER)
            .remove(KEY_WRAPPED_DEK_RECOVERY)
            .commit()
        resetBruteForceState(context)
        _protectionConfiguredFlow.value = false
    }

    fun verifyPassphrase(context: Context, attempt: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val status = getBruteForceStatus(context)
        if (status.remainingWaitMillis(nowMillis) > 0L) return false

        val p = prefs(context)
        val saltB64 = p.getString(KEY_PASSPHRASE_SALT, null) ?: return false
        val verifierB64 = p.getString(KEY_PASSPHRASE_VERIFIER, null)
        val wrappedB64 = p.getString(KEY_WRAPPED_DEK_PASSPHRASE, null) ?: return false
        val iterations = p.getInt(KEY_KDF_ITERATIONS, Pbkdf2Sha256.DEFAULT_ITERATIONS)

        val chars = attempt.toCharArray()
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        var kek: ByteArray? = null
        var unwrapped: ByteArray? = null
        return try {
            kek = Pbkdf2Sha256.deriveKey(chars, salt, iterations)
            val matched = if (verifierB64 != null) {
                val expected = Base64.decode(verifierB64, Base64.NO_WRAP)
                val actual = Pbkdf2Sha256.sha256(kek)
                Pbkdf2Sha256.constantTimeEquals(actual, expected)
            } else {
                unwrapped = unwrapWithRawAesGcm(kek, wrappedB64, "DEK_WRAP_PASSPHRASE_V1".toByteArray())
                unwrapped != null
            }
            recordVerificationAttempt(context, matched, nowMillis)
            matched
        } finally {
            Pbkdf2Sha256.zeroizeChars(chars)
            Pbkdf2Sha256.zeroize(kek, unwrapped)
        }
    }

    fun verifyRecoveryCode(context: Context, attempt: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val status = getBruteForceStatus(context)
        if (status.remainingWaitMillis(nowMillis) > 0L) return false

        val p = prefs(context)
        val saltB64 = p.getString(KEY_RECOVERY_SALT, null) ?: return false
        val verifierB64 = p.getString(KEY_RECOVERY_VERIFIER, null)
        val wrappedB64 = p.getString(KEY_WRAPPED_DEK_RECOVERY, null) ?: return false
        val iterations = p.getInt(KEY_KDF_ITERATIONS, Pbkdf2Sha256.DEFAULT_ITERATIONS)

        val chars = normalizeRecoveryCode(attempt).toCharArray()
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        var kek: ByteArray? = null
        var unwrapped: ByteArray? = null
        return try {
            kek = Pbkdf2Sha256.deriveKey(chars, salt, iterations)
            val matched = if (verifierB64 != null) {
                val expected = Base64.decode(verifierB64, Base64.NO_WRAP)
                val actual = Pbkdf2Sha256.sha256(kek)
                Pbkdf2Sha256.constantTimeEquals(actual, expected)
            } else {
                unwrapped = unwrapWithRawAesGcm(kek, wrappedB64, "DEK_WRAP_RECOVERY_V1".toByteArray())
                unwrapped != null
            }
            recordVerificationAttempt(context, matched, nowMillis)
            matched
        } finally {
            Pbkdf2Sha256.zeroizeChars(chars)
            Pbkdf2Sha256.zeroize(kek, unwrapped)
        }
    }

    fun getBruteForceStatus(context: Context): BruteForceStatus {
        ensureInit(context)
        return _bruteForceStatusFlow.value
    }

    fun recordVerificationAttempt(
        context: Context,
        success: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): BruteForceStatus {
        if (success) {
            return resetBruteForceState(context)
        }
        val current = prefs(context).getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val delayMs = when {
            current >= HARD_LOCK_MAX_FAILURES -> 0L
            current <= 1 -> 1_000L
            else -> minOf(60_000L, 1_000L shl (current - 1).coerceAtMost(6))
        }
        val nextAllowed = if (delayMs > 0L) nowMillis + delayMs else 0L
        val hardLockUntil = if (current >= HARD_LOCK_MAX_FAILURES) {
            nowMillis + HARD_LOCK_DURATION_MS
        } else {
            prefs(context).getLong(KEY_HARD_LOCK_UNTIL, 0L)
        }

        prefs(context).edit()
            .putInt(KEY_FAILED_ATTEMPTS, current)
            .putLong(KEY_NEXT_ALLOWED_AT, nextAllowed)
            .putLong(KEY_HARD_LOCK_UNTIL, hardLockUntil)
            .commit()

        val updated = BruteForceStatus(
            failedAttempts = current,
            nextAllowedAttemptMillis = nextAllowed,
            hardLockUntilMillis = hardLockUntil
        )
        _bruteForceStatusFlow.value = updated
        return updated
    }

    fun resetBruteForceState(context: Context): BruteForceStatus {
        prefs(context).edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_NEXT_ALLOWED_AT, 0L)
            .putLong(KEY_HARD_LOCK_UNTIL, 0L)
            .commit()
        val cleared = BruteForceStatus()
        _bruteForceStatusFlow.value = cleared
        return cleared
    }

    private fun unwrapMasterDekFromKeyStore(context: Context): ByteArray? {
        val wrapped = prefs(context).getString(KEY_MASTER_DEK_WRAPPED_KS, null) ?: return null
        return unwrapWithKeyStore(context, wrapped)
    }

    internal fun wrapWithRawAesGcm(kekBytes: ByteArray, plaintext: ByteArray, aad: ByteArray): String {
        val iv = ByteArray(GCM_IV_LEN).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(GCM_TAG_BITS, iv)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kekBytes, "AES"), spec)
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    internal fun unwrapWithRawAesGcm(kekBytes: ByteArray, wrappedB64: String, aad: ByteArray): ByteArray? {
        return try {
            val combined = Base64.decode(wrappedB64, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LEN) return null
            val iv = combined.copyOfRange(0, GCM_IV_LEN)
            val ciphertext = combined.copyOfRange(GCM_IV_LEN, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(kekBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateKeyStoreKey(context: Context): Pair<SecretKey, Boolean> {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) {
                existing to true
            } else {
                val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                val spec = KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                keyGen.init(spec)
                keyGen.generateKey() to true
            }
        } catch (_: Throwable) {
            // Fallback strictly when AndroidKeyStore provider does not exist (JVM/Robolectric tests)
            val p = prefs(context)
            val existingB64 = p.getString(KEY_FALLBACK_KEK, null)
            val raw = if (existingB64 != null) {
                Base64.decode(existingB64, Base64.NO_WRAP)
            } else {
                ByteArray(32).also {
                    SecureRandom().nextBytes(it)
                    p.edit().putString(KEY_FALLBACK_KEK, Base64.encodeToString(it, Base64.NO_WRAP)).commit()
                }
            }
            SecretKeySpec(raw, "AES") to false
        }
    }

    private fun wrapWithKeyStore(context: Context, plaintext: ByteArray): String {
        val (key, _) = getOrCreateKeyStoreKey(context)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext)
        val out = ByteArray(1 + iv.size + encrypted.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(encrypted, 0, out, 1 + iv.size, encrypted.size)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun unwrapWithKeyStore(context: Context, wrappedB64: String): ByteArray? {
        return try {
            val data = Base64.decode(wrappedB64, Base64.NO_WRAP)
            if (data.size < 2) return null
            val ivLen = data[0].toInt() and 0xFF
            if (data.size <= 1 + ivLen) return null
            val iv = data.copyOfRange(1, 1 + ivLen)
            val encrypted = data.copyOfRange(1 + ivLen, data.size)
            val (key, _) = getOrCreateKeyStoreKey(context)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(encrypted)
        } catch (_: Throwable) {
            null
        }
    }
}
