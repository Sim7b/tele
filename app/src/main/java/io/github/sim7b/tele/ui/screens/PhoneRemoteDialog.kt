package io.github.sim7b.tele.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import io.github.sim7b.tele.R
import io.github.sim7b.tele.data.remotecontrol.RemoteControl
import io.github.sim7b.tele.ui.components.QrCode
import io.github.sim7b.tele.ui.components.dialogWidth
import io.github.sim7b.tele.ui.components.requestFocusWithRetry
import io.github.sim7b.tele.ui.theme.SurfaceDark
import io.github.sim7b.tele.ui.theme.TextPrimary
import io.github.sim7b.tele.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * The QR code a phone scans to pair (its code works while this dialog is open, ten minutes at most), and the
 * phones already paired, each one unpaired here.
 */
@Composable
internal fun PhoneRemoteDialog(onDismiss: () -> Unit) {
    var url by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        url = withContext(Dispatchers.IO) { RemoteControl.pairingUrl() }
        loaded = true
    }
    DisposableEffect(Unit) { onDispose { RemoteControl.closePairing() } }
    val phones by RemoteControl.phones.collectAsState()
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(loaded) { if (loaded) firstFocus.requestFocusWithRetry() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .dialogWidth(760.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(SurfaceDark)
                .padding(horizontal = 30.dp, vertical = 24.dp)
        ) {
            Text(text = stringResource(R.string.settings_remote_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Text(text = stringResource(R.string.settings_remote_description), fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(top = 6.dp))
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.Top) {
                val shown = url
                if (shown != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        QrCode(text = shown, size = 200.dp)
                        Text(text = stringResource(R.string.settings_remote_scan), fontSize = 12.sp, color = TextSecondary, modifier = Modifier.width(220.dp).padding(top = 8.dp))
                    }
                } else if (loaded) {
                    Text(text = stringResource(R.string.settings_remote_offline), fontSize = 13.sp, color = TextSecondary, modifier = Modifier.width(220.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = stringResource(R.string.settings_remote_phones), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
                    if (phones.isEmpty()) {
                        Text(text = stringResource(R.string.settings_remote_none), fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(top = 6.dp))
                    }
                    phones.forEach { phone ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = phone.name, fontSize = 14.sp, color = TextPrimary)
                                Text(
                                    text = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(phone.lastSeen)),
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                            ActionButton(
                                label = stringResource(R.string.settings_remote_revoke),
                                icon = Icons.Filled.Close,
                                onClick = { RemoteControl.revoke(phone.id) }
                            )
                        }
                    }
                    RemoteControl.address()?.takeIf { phones.isNotEmpty() }?.let { address ->
                        Text(text = stringResource(R.string.settings_remote_address, address), fontSize = 12.sp, color = TextSecondary, modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            ActionButton(
                label = stringResource(R.string.settings_back),
                icon = Icons.Filled.Close,
                onClick = onDismiss,
                modifier = Modifier.focusRequester(firstFocus)
            )
        }
    }
}
