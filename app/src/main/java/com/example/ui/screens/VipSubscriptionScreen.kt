package com.example.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.VipCodeManager
import com.example.model.UserProfile
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.neonColors
import kotlinx.coroutines.launch

private const val AIRTEL_MONEY_NUMBER = "0992848737"
private const val TNM_MPAMBA_NUMBER = "0886818338"
private const val WHATSAPP_E164 = "265992848737"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VipSubscriptionScreen(
    userProfile: UserProfile,
    isVipActive: Boolean,
    vipExpiresAtEpochMillis: Long,
    activationError: String?,
    activationSuccess: Boolean,
    onActivateCode: (String) -> Unit,
    onBack: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var accessCode by rememberSaveable { mutableStateOf("") }

    val copiedAirtelMsg = stringResource(R.string.vip_copied_airtel)
    val copiedMpambaMsg = stringResource(R.string.vip_copied_mpamba)
    val expiryLabel = remember(vipExpiresAtEpochMillis) {
        VipCodeManager.formatExpiryDate(vipExpiresAtEpochMillis)
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.vip_screen_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("vip_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_navigate_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Single Monthly VIP Plan Hero Card (MWK 10,000 / Month ONLY)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vip_single_plan_card"),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = neon.vipSurface),
                    border = BorderStroke(1.5.dp, neon.neonGlow),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_vip_crest),
                            contentDescription = "VIP crown shield",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(92.dp)
                                .clip(RoundedCornerShape(20.dp)),
                        )

                        Surface(
                            color = neon.neonGlowSoft,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, neon.neonGlow.copy(alpha = 0.6f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = if (isVipActive) Icons.Filled.Verified else Icons.Filled.WorkspacePremium,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = if (isVipActive) {
                                        "VIP ACTIVE UNTIL ${expiryLabel.uppercase()}"
                                    } else {
                                        "SINGLE MONTHLY PLAN"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }

                        Text(
                            text = stringResource(R.string.vip_plan_name),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )

                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.vip_price_mwk),
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 32.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.vip_price_period),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            VipBenefitRow("Unlock every AI-detected 3-0 home win fixture beyond the 3 free tips")
                            VipBenefitRow("Full Head-to-Head, recent form & safety percentage derivation analytics")
                            VipBenefitRow("30-day access bound directly to your registered phone number")
                        }
                    }
                }

                // Payment Numbers Card (Airtel Money Malawi & TNM Mpamba)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, neon.cardBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "Mobile Money Payment Details",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )

                        PaymentNumberRow(
                            networkLabel = stringResource(R.string.vip_airtel_label),
                            number = AIRTEL_MONEY_NUMBER,
                            accentColor = Color(0xFFEF4444),
                            testTag = "copy_airtel_button",
                            onCopy = {
                                clipboard.setText(AnnotatedString(AIRTEL_MONEY_NUMBER))
                                scope.launch { snackbarHostState.showSnackbar(copiedAirtelMsg) }
                            },
                        )

                        PaymentNumberRow(
                            networkLabel = stringResource(R.string.vip_mpamba_label),
                            number = TNM_MPAMBA_NUMBER,
                            accentColor = Color(0xFF10B981),
                            testTag = "copy_mpamba_button",
                            onCopy = {
                                clipboard.setText(AnnotatedString(TNM_MPAMBA_NUMBER))
                                scope.launch { snackbarHostState.showSnackbar(copiedMpambaMsg) }
                            },
                        )

                        Surface(
                            color = neon.neonGlowSoft,
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, neon.neonGlow.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = stringResource(R.string.vip_payment_instruction),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(14.dp),
                            )
                        }

                        Button(
                            onClick = {
                                val namePart = userProfile.fullName.ifBlank { "Member" }
                                val phonePart = userProfile.phoneNumber.ifBlank { "Not provided" }
                                val prefilledText =
                                    "Hello CLM sure wins, I have completed my MWK 10,000 Monthly VIP payment. Name: $namePart, Phone: $phonePart. Here is my payment screenshot for my 30-day VIP code."
                                val whatsappUri = Uri.parse(
                                    "https://wa.me/$WHATSAPP_E164?text=${Uri.encode(prefilledText)}"
                                )
                                val intent = Intent(Intent.ACTION_VIEW, whatsappUri)
                                try {
                                    context.startActivity(intent)
                                } catch (_: ActivityNotFoundException) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("No browser or WhatsApp app found to open link.")
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .testTag("open_whatsapp_button"),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 16.dp,
                                vertical = 14.dp,
                            ),
                            shape = MaterialTheme.shapes.medium,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF16A34A),
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.vip_whatsapp_cta),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }
                }

                // Monthly VIP Code Activation Card
                if (!isVipActive) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, neon.cardBorder),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Activate 30-Day VIP Access",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (vipExpiresAtEpochMillis > 0L) {
                                    "Your previous VIP expired on $expiryLabel. Enter a new code bound to ${userProfile.phoneNumber} to renew."
                                } else {
                                    "Enter the 30-day VIP code sent on WhatsApp (bound to your phone: ${userProfile.phoneNumber})."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = accessCode,
                                onValueChange = { accessCode = it },
                                label = { Text("VIP Code (CLM-YYMMDD-XXXXXX)") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Key, contentDescription = null)
                                },
                                isError = activationError != null,
                                supportingText = activationError?.let { err -> { Text(err) } },
                                singleLine = true,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("vip_code_input"),
                            )
                            OutlinedButton(
                                onClick = { onActivateCode(accessCode) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("activate_vip_code_button"),
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                Text("Verify & Unlock VIP")
                            }
                        }
                    }
                } else if (activationSuccess) {
                    Surface(
                        color = neon.highConfidence.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, neon.highConfidence),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = neon.highConfidence,
                            )
                            Text(
                                text = "Monthly VIP unlocked until $expiryLabel! Return to the dashboard to view all 3-0 predictions.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun VipBenefitRow(text: String) {
    val neon = MaterialTheme.neonColors
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = neon.highConfidence,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PaymentNumberRow(
    networkLabel: String,
    number: String,
    accentColor: Color,
    testTag: String,
    onCopy: () -> Unit,
) {
    val neon = MaterialTheme.neonColors
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, neon.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = networkLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
                )
                Text(
                    text = number,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            OutlinedButton(
                onClick = onCopy,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag(testTag),
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copy $networkLabel number",
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.vip_copy_label))
            }
        }
    }
}
