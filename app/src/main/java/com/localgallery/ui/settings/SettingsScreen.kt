package com.localgallery.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localgallery.data.remote.CertificateInfo
import com.localgallery.ui.theme.GalleryColors
import com.localgallery.ui.theme.GalleryIcons
import java.text.DateFormat
import java.util.Date

/** NAS connection settings: address, login, security choices and a Test connection button. */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    allFilesApplicable: Boolean,
    allFilesGranted: Boolean,
    bottomInset: Dp,
    onBack: () -> Unit,
    onUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onTogglePasswordVisible: () -> Unit,
    onAllowCleartextChange: (Boolean) -> Unit,
    onForgetCertificate: () -> Unit,
    onTest: () -> Unit,
    onSave: () -> Unit,
    onTrustCertificate: () -> Unit,
    onDismissCertificate: () -> Unit,
    onOpenAllFilesSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
        Row(Modifier.padding(start = 4.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(GalleryIcons.Back, contentDescription = "Back") }
            Text("NAS connection", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = bottomInset),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Point this at the folder your NAS login can use (for example https://192.168.1.50:5001/YourShare/). " +
                    "Nothing is changed on the NAS until syncing arrives in a later update.",
                color = GalleryColors.Dim,
                fontSize = 13.sp,
            )
            OutlinedTextField(
                value = state.url,
                onValueChange = onUrlChange,
                label = { Text("NAS address") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                isError = state.urlHint?.isError == true,
                supportingText = state.urlHint?.let { hint -> { Text(hint.text) } },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.username,
                onValueChange = onUsernameChange,
                label = { Text("User name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            // The secure field is state-based; bridge it to the view-model's string. Seeded with the current value so
            // opening the screen never reports a spurious edit.
            val passwordField = rememberTextFieldState(state.password)
            LaunchedEffect(state.password) {
                if (passwordField.text.toString() != state.password) passwordField.edit { replace(0, length, state.password) }
            }
            LaunchedEffect(Unit) { snapshotFlow { passwordField.text.toString() }.collect(onPasswordChange) }
            OutlinedSecureTextField(
                state = passwordField,
                label = { Text("Password") },
                textObfuscationMode = if (state.showPassword) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                trailingIcon = { TextButton(onClick = onTogglePasswordVisible) { Text(if (state.showPassword) "Hide" else "Show") } },
                modifier = Modifier.fillMaxWidth(),
            )

            SwitchRow(
                title = "Allow unencrypted connection",
                subtitle = "Lets http:// addresses work. Your password would travel unencrypted on your home network.",
                checked = state.allowCleartext,
                onCheckedChange = onAllowCleartextChange,
            )
            state.trustedFingerprint?.let { TrustedCertificateRow(it, onForgetCertificate) }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onTest, enabled = !state.testing, modifier = Modifier.weight(1f)) {
                    if (state.testing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                        Text("Testing…")
                    } else {
                        Text("Test connection")
                    }
                }
                Button(onClick = onSave, enabled = !state.testing, modifier = Modifier.weight(1f)) { Text("Save") }
            }
            state.testResult?.let { TestResultCard(it) }
            if (state.localNetworkBlocked) {
                OutlinedButton(onClick = onOpenAppSettings, modifier = Modifier.fillMaxWidth()) { Text("Open app settings") }
            }
            state.message?.let { Text(it, color = if (it == "Saved.") GalleryColors.Ok else GalleryColors.Warn, fontSize = 14.sp) }

            if (allFilesApplicable) {
                Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("All files access", fontSize = 16.sp)
                            Text(
                                if (allFilesGranted) "Granted" else "Not granted. Deletes from the NAS will ask for confirmation.",
                                fontSize = 13.sp,
                                color = if (allFilesGranted) GalleryColors.Ok else GalleryColors.Warn,
                            )
                        }
                        TextButton(onClick = onOpenAllFilesSettings) { Text(if (allFilesGranted) "Manage" else "Grant") }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    state.certificatePrompt?.let { prompt ->
        CertificateDialog(prompt.certificate, prompt.changed, onTrust = onTrustCertificate, onCancel = onDismissCertificate)
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 18.dp, top = 12.dp, end = 14.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, fontSize = 16.sp)
                Text(subtitle, fontSize = 13.sp, color = GalleryColors.Dim)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun TrustedCertificateRow(fingerprint: String, onForget: () -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = GalleryColors.Card, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 18.dp, top = 12.dp, end = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Trusted certificate", fontSize = 16.sp)
                Text(fingerprint, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = GalleryColors.Dim)
            }
            TextButton(onClick = onForget) { Text("Forget") }
        }
    }
}

@Composable
private fun TestResultCard(outcome: TestOutcome) {
    val ok = outcome is TestOutcome.Success
    Surface(shape = RoundedCornerShape(16.dp), color = GalleryColors.CardHigh, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (outcome is TestOutcome.Failed) outcome.message else "Connected. The NAS accepted your login.",
            color = if (ok) GalleryColors.Ok else GalleryColors.Error,
            fontSize = 14.sp,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun CertificateDialog(certificate: CertificateInfo, changed: Boolean, onTrust: () -> Unit, onCancel: () -> Unit) {
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (changed) "Certificate changed" else "Trust this NAS?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (changed) {
                    Text(
                        "This is a different certificate from the one you trusted before. Only continue if you replaced it on the NAS.",
                        color = GalleryColors.Warn,
                    )
                } else {
                    Text(
                        "The NAS didn't prove who it is with a certificate this device already trusts. That is normal for a " +
                            "home NAS with its own certificate. Compare the fingerprint below with the one in your NAS " +
                            "settings, then trust it.",
                    )
                }
                Text("Fingerprint (SHA-256)", fontSize = 12.sp, color = GalleryColors.Dim)
                Text(certificate.sha256, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                Text(
                    "Valid ${date.format(Date(certificate.notBeforeMillis))} to ${date.format(Date(certificate.notAfterMillis))}",
                    fontSize = 13.sp,
                )
                if (certificate.expired) {
                    Text("This certificate is outside its valid dates.", color = GalleryColors.Warn, fontSize = 13.sp)
                }
                if (!certificate.selfSigned) {
                    Text("It was issued by another authority this phone does not trust.", color = GalleryColors.Dim, fontSize = 13.sp)
                }
                Text("Only this exact certificate will be trusted, not others.", color = GalleryColors.Dim, fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton(onClick = onTrust) { Text("Trust this certificate") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
