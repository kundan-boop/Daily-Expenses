package com.example.ui.screens.security

import android.animation.ValueAnimator
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.security.SecurityVault
import com.example.ui.AuthViewModel
import com.example.ui.theme.LedgerTheme
import com.example.utils.AppPreferencesManager

data class TrustClaimRow(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val active: Boolean
)

/**
 * Cold-start 3-second security trust screen shown on Frame 1 before lock / home.
 * Never reads customer or transaction tables, and reflects only live verified security settings.
 */
@Composable
fun StartupTrustScreen(
    authViewModel: AuthViewModel,
    remainingSeconds: Int,
    onTapToContinue: () -> Unit
) {
    val userProfile by authViewModel.userProfile.collectAsStateWithLifecycle()
    val encryptionOn by SecurityVault.protectionConfiguredFlow.collectAsStateWithLifecycle()
    val googleAccount by SecurityVault.googleAccountFlow.collectAsStateWithLifecycle()
    val driveAutoBackup by AppPreferencesManager.driveAutoBackupEnabledFlow.collectAsStateWithLifecycle()

    val twoFactorActive = googleAccount.signedIn && encryptionOn
    val appLockActive = userProfile.isPinEnabled || userProfile.isBiometricLockEnabled
    val cloudBackupActive = googleAccount.signedIn && googleAccount.driveAuthorized && driveAutoBackup

    val claims = listOf(
        TrustClaimRow(
            title = stringResource(R.string.trust_2fa_title),
            subtitle = stringResource(
                if (twoFactorActive) R.string.trust_2fa_active else R.string.trust_2fa_off
            ),
            icon = Icons.Default.VerifiedUser,
            active = twoFactorActive
        ),
        TrustClaimRow(
            title = stringResource(R.string.trust_enc_title),
            subtitle = stringResource(
                if (encryptionOn) R.string.trust_enc_active else R.string.trust_enc_off
            ),
            icon = Icons.Default.EnhancedEncryption,
            active = encryptionOn
        ),
        TrustClaimRow(
            title = stringResource(R.string.trust_lock_title),
            subtitle = stringResource(
                if (appLockActive) R.string.trust_lock_active else R.string.trust_lock_off
            ),
            icon = Icons.Default.Lock,
            active = appLockActive
        ),
        TrustClaimRow(
            title = stringResource(
                if (cloudBackupActive) R.string.trust_backup_title_cloud else R.string.trust_backup_title_local
            ),
            subtitle = stringResource(
                if (cloudBackupActive) R.string.trust_backup_active_cloud else R.string.trust_backup_active_local
            ),
            icon = if (cloudBackupActive) Icons.Default.CloudDone else Icons.Default.Save,
            active = true
        )
    )

    StartupTrustContent(
        claims = claims,
        remainingSeconds = remainingSeconds,
        onTapToContinue = onTapToContinue
    )
}

@Composable
fun StartupTrustContent(
    claims: List<TrustClaimRow>,
    remainingSeconds: Int,
    onTapToContinue: () -> Unit
) {
    val c = LedgerTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val animationsEnabled = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ValueAnimator.areAnimatorsEnabled()
        } else {
            runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                ) > 0f
            }.getOrDefault(true)
        }
    }
    val scaleFactor: Float
    val haloAlpha: Float

    if (animationsEnabled) {
        val transition = rememberInfiniteTransition(label = "trust_shield_pulse")
        val animatedScale by transition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.055f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "shield_scale"
        )
        val animatedAlpha by transition.animateFloat(
            initialValue = 0.14f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "shield_halo_alpha"
        )
        scaleFactor = animatedScale
        haloAlpha = animatedAlpha
    } else {
        scaleFactor = 1.0f
        haloAlpha = 0.18f
    }

    val trustTitle = stringResource(R.string.trust_title)
    val trustSubtitle = stringResource(R.string.trust_subtitle)
    val tapContinueText = stringResource(R.string.trust_tap_continue)
    val appName = stringResource(R.string.app_name)
    val fullA11ySummary = "$trustTitle. $trustSubtitle. " +
        claims.joinToString(". ") { "${it.title}: ${it.subtitle}" }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(c.background, c.surfaceSubtle)
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .semantics {
                contentDescription = fullA11ySummary
                liveRegion = LiveRegionMode.Polite
            }
            .testTag("startup_trust_screen"),
        contentAlignment = Alignment.Center
    ) {
        val compactScreen = maxWidth < 360.dp || maxHeight < 620.dp
        val ultraCompact = maxHeight < 540.dp
        val outerPaddingH = if (compactScreen) 14.dp else 22.dp
        val outerPaddingV = if (ultraCompact) 6.dp else if (compactScreen) 10.dp else 18.dp
        val shieldOuterSize = if (ultraCompact) 48.dp else if (compactScreen) 66.dp else 88.dp
        val shieldInnerSize = if (ultraCompact) 38.dp else if (compactScreen) 50.dp else 66.dp
        val shieldIconSize = if (ultraCompact) 21.dp else if (compactScreen) 28.dp else 36.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 520.dp)
                .padding(horizontal = outerPaddingH, vertical = outerPaddingV),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            if (!ultraCompact) {
                Spacer(modifier = Modifier.height(if (compactScreen) 4.dp else 12.dp))
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.size(shieldOuterSize),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(shieldOuterSize)
                            .graphicsLayer {
                                scaleX = scaleFactor
                                scaleY = scaleFactor
                            }
                            .background(
                                color = c.greenPrimary.copy(alpha = haloAlpha),
                                shape = CircleShape
                            )
                    )
                    Surface(
                        shape = CircleShape,
                        color = c.greenPrimary,
                        shadowElevation = 6.dp,
                        modifier = Modifier.size(shieldInnerSize)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = stringResource(R.string.trust_shield_desc),
                                tint = Color.White,
                                modifier = Modifier.size(shieldIconSize)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(if (ultraCompact) 6.dp else if (compactScreen) 10.dp else 14.dp))

                Text(
                    text = trustTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontSize = if (ultraCompact) 17.sp else if (compactScreen) 19.sp else 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = c.textPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (!ultraCompact) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = trustSubtitle,
                        fontSize = if (compactScreen) 12.sp else 13.sp,
                        color = c.textMuted,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = c.card),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .padding(vertical = if (ultraCompact) 4.dp else 8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (compactScreen) 12.dp else 16.dp,
                            vertical = if (ultraCompact) 8.dp else if (compactScreen) 10.dp else 14.dp
                        ),
                    verticalArrangement = Arrangement.spacedBy(if (ultraCompact) 6.dp else if (compactScreen) 8.dp else 12.dp)
                ) {
                    claims.forEach { claim ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (claim.active) c.greenTint else c.cardElevated,
                                modifier = Modifier.size(if (ultraCompact) 28.dp else if (compactScreen) 32.dp else 36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = claim.icon,
                                        contentDescription = null,
                                        tint = if (claim.active) c.greenPrimary else c.textSecondary,
                                        modifier = Modifier.size(if (ultraCompact) 15.dp else if (compactScreen) 17.dp else 19.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = claim.title,
                                    fontSize = if (ultraCompact) 12.5.sp else if (compactScreen) 13.sp else 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = c.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = claim.subtitle,
                                    fontSize = if (ultraCompact) 10.5.sp else if (compactScreen) 11.sp else 11.5.sp,
                                    color = if (claim.active) c.textSecondary else c.textMuted,
                                    maxLines = if (ultraCompact) 1 else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (ultraCompact) 2.dp else 4.dp)
            ) {
                if (remainingSeconds > 0 && !ultraCompact) {
                    Text(
                        text = stringResource(R.string.trust_continuing_in, remainingSeconds),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = c.textMuted,
                        modifier = Modifier.testTag("trust_countdown_text")
                    )
                }

                TextButton(
                    onClick = onTapToContinue,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("trust_tap_to_continue")
                ) {
                    Text(
                        text = tapContinueText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = c.greenPrimary
                    )
                }

                val footerText = if (ultraCompact && remainingSeconds > 0) {
                    "$appName • v${BuildConfig.VERSION_NAME} • ${stringResource(R.string.trust_continuing_in, remainingSeconds)}"
                } else {
                    "$appName • v${BuildConfig.VERSION_NAME}"
                }
                Text(
                    text = footerText,
                    fontSize = 11.sp,
                    color = c.textMuted,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
