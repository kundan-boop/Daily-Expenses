package com.example.security

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.BuildConfig
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Handles Google Sign-In via Jetpack Credential Manager and Google Drive OAuth 2.0 scopes
 * via Play Services Identity AuthorizationClient.
 */
object GoogleIdentityManager {

    private const val TAG = "GoogleIdentityManager"
    const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
    const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"

    sealed class SignInOutcome {
        data class Success(
            val email: String,
            val displayName: String,
            val photoUrl: String?
        ) : SignInOutcome()

        data object Cancelled : SignInOutcome()
        data object MissingClientId : SignInOutcome()
        data object NoAccountFound : SignInOutcome()
        data class Error(val message: String) : SignInOutcome()
    }

    sealed class DriveAuthOutcome {
        data class Authorized(val accessToken: String) : DriveAuthOutcome()
        data class ResolutionRequired(val pendingIntentSender: android.app.PendingIntent) : DriveAuthOutcome()
        data class Error(val message: String) : DriveAuthOutcome()
    }

    fun getConfiguredWebClientId(): String {
        return try {
            val raw = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim()
            if (raw.isBlank() ||
                raw.equals("YOUR_GOOGLE_WEB_CLIENT_ID", ignoreCase = true) ||
                raw.equals("MY_GOOGLE_WEB_CLIENT_ID", ignoreCase = true)
            ) {
                ""
            } else {
                raw
            }
        } catch (_: Throwable) {
            ""
        }
    }

    fun isWebClientIdConfigured(): Boolean = getConfiguredWebClientId().isNotBlank()

    suspend fun signInWithGoogle(activity: Activity): SignInOutcome {
        val webClientId = getConfiguredWebClientId()
        if (webClientId.isBlank()) {
            return SignInOutcome.MissingClientId
        }

        return try {
            val credentialManager = CredentialManager.create(activity)
            val option = GetSignInWithGoogleOption.Builder(webClientId).build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build()

            val response = credentialManager.getCredential(
                context = activity,
                request = request
            )
            val cred = response.credential
            if (cred is CustomCredential &&
                cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCred = GoogleIdTokenCredential.createFrom(cred.data)
                val email = googleCred.id
                val displayName = googleCred.displayName ?: email.substringBefore('@')
                val photoUrl = googleCred.profilePictureUri?.toString()
                SecurityVault.setGoogleAccountState(
                    context = activity.applicationContext,
                    email = email,
                    displayName = displayName,
                    photoUrl = photoUrl,
                    driveAuthorized = SecurityVault.getGoogleAccountState(activity).driveAuthorized
                )
                SignInOutcome.Success(email = email, displayName = displayName, photoUrl = photoUrl)
            } else {
                SignInOutcome.Error("Unexpected credential type received.")
            }
        } catch (_: GetCredentialCancellationException) {
            SignInOutcome.Cancelled
        } catch (_: NoCredentialException) {
            SignInOutcome.NoAccountFound
        } catch (e: GoogleIdTokenParsingException) {
            Log.e(TAG, "Failed parsing Google ID token", e)
            SignInOutcome.Error("Could not verify Google sign-in token.")
        } catch (e: GetCredentialException) {
            Log.e(TAG, "Credential Manager sign-in failed", e)
            SignInOutcome.Error(e.errorMessage?.toString() ?: "Google sign-in failed.")
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected sign-in error", e)
            SignInOutcome.Error(e.localizedMessage ?: "Google sign-in failed.")
        }
    }

    suspend fun authorizeDriveScopes(context: Context): DriveAuthOutcome {
        val cached = SecurityVault.getValidAccessToken(context)
        if (!cached.isNullOrBlank()) {
            return DriveAuthOutcome.Authorized(cached)
        }

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(
                listOf(
                    Scope(SCOPE_DRIVE_APPDATA),
                    Scope(SCOPE_DRIVE_FILE)
                )
            )
            .build()

        return suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(context)
                .authorize(request)
                .addOnSuccessListener { result ->
                    if (result.hasResolution()) {
                        val pending = result.pendingIntent
                        if (pending != null) {
                            cont.resume(DriveAuthOutcome.ResolutionRequired(pending))
                        } else {
                            cont.resume(DriveAuthOutcome.Error("Google Drive permission consent required."))
                        }
                    } else {
                        val token = result.accessToken
                        if (!token.isNullOrBlank()) {
                            SecurityVault.saveAccessToken(context, token)
                            val acct = SecurityVault.getGoogleAccountState(context)
                            if (acct.signedIn) {
                                SecurityVault.setGoogleAccountState(
                                    context = context,
                                    email = acct.email,
                                    displayName = acct.displayName,
                                    photoUrl = acct.photoUrl,
                                    driveAuthorized = true
                                )
                            }
                            cont.resume(DriveAuthOutcome.Authorized(token))
                        } else {
                            cont.resume(DriveAuthOutcome.Error("Failed to obtain Google Drive access token."))
                        }
                    }
                }
                .addOnFailureListener { e ->
                    Log.e(TAG, "Drive scope authorization error", e)
                    cont.resume(DriveAuthOutcome.Error(e.localizedMessage ?: "Google Drive authorization failed."))
                }
        }
    }

    fun handleAuthorizationResultIntent(context: Context, data: Intent?): DriveAuthOutcome {
        if (data == null) return DriveAuthOutcome.Error("Authorization cancelled.")
        return try {
            val result: AuthorizationResult = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            val token = result.accessToken
            if (!token.isNullOrBlank()) {
                SecurityVault.saveAccessToken(context, token)
                val acct = SecurityVault.getGoogleAccountState(context)
                if (acct.signedIn) {
                    SecurityVault.setGoogleAccountState(
                        context = context,
                        email = acct.email,
                        displayName = acct.displayName,
                        photoUrl = acct.photoUrl,
                        driveAuthorized = true
                    )
                }
                DriveAuthOutcome.Authorized(token)
            } else {
                DriveAuthOutcome.Error("Google Drive access was not granted.")
            }
        } catch (e: Exception) {
            DriveAuthOutcome.Error(e.localizedMessage ?: "Failed to read Google Drive authorization result.")
        }
    }

    suspend fun getFreshDriveAccessToken(context: Context): String? {
        val cached = SecurityVault.getValidAccessToken(context)
        if (!cached.isNullOrBlank()) return cached
        return when (val res = authorizeDriveScopes(context)) {
            is DriveAuthOutcome.Authorized -> res.accessToken
            else -> null
        }
    }

    suspend fun signOut(context: Context) {
        try {
            val credentialManager = CredentialManager.create(context)
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        } catch (e: Exception) {
            Log.w(TAG, "clearCredentialState warning: ${e.message}")
        }
        SecurityVault.clearAccessToken(context)
        SecurityVault.clearGoogleAccountState(context)
    }
}
