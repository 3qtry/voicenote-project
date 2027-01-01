package com.example.voicenote.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.voicenote.R
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SessionDto
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.sync.AccountSessionState
import com.example.voicenote.sync.LogoutLocalDataPolicy
import com.example.voicenote.sync.ServerCheckStatus
import com.example.voicenote.sync.SyncState
import com.example.voicenote.ui.components.FocusDismissHost

@Composable
fun AccountDialog(
    isCompact: Boolean,
    session: AccountSessionState,
    syncState: SyncState,
    storageUsage: StorageUsageDto?,
    serverInfo: ServerInfoResponse?,
    serverCheckStatus: ServerCheckStatus,
    sessions: List<SessionDto>,
    isBusy: Boolean,
    isLoadingSessions: Boolean,
    errorMessage: String?,
    onClearError: () -> Unit,
    onResetServerCheckStatus: () -> Unit,
    onCheckServer: (serverUrl: String) -> Unit,
    onLogin: (serverUrl: String, username: String, password: String) -> Unit,
    onRegister: (serverUrl: String, username: String, password: String, inviteCode: String?) -> Unit,
    onSyncNow: () -> Unit,
    onRefreshSessions: () -> Unit,
    onRevokeSession: (sessionId: String) -> Unit,
    onLogout: (LogoutLocalDataPolicy) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        FocusDismissHost(
            modifier = Modifier
                .fillMaxWidth(if (isCompact) 0.95f else 0.90f)
                .widthIn(max = 640.dp)
                .heightIn(max = 800.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(if (isCompact) 16.dp else 24.dp)
                ) {
                    val subtitle = remember(session.isLoggedIn, session.username) {
                        if (session.isLoggedIn) {
                            "@${session.username.orEmpty()} • Синхронизация заметок и буфер аудио"
                        } else {
                            "Синхронизация между устройствами • Опционально, работает с вашим VPS"
                        }
                    }

                    if (isCompact) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Аккаунт",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(
                                    onClick = onDismiss,
                                    enabled = !isBusy,
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ci_close),
                                        contentDescription = "Закрыть",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Аккаунт",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = onDismiss,
                                enabled = !isBusy
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_close),
                                    contentDescription = "Закрыть",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Закрыть")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        AccountSyncTabContent(
                            session = session,
                            syncState = syncState,
                            storageUsage = storageUsage,
                            serverInfo = serverInfo,
                            serverCheckStatus = serverCheckStatus,
                            sessions = sessions,
                            isBusy = isBusy,
                            isLoadingSessions = isLoadingSessions,
                            errorMessage = errorMessage,
                            isCompact = isCompact,
                            onClearError = onClearError,
                            onResetServerCheckStatus = onResetServerCheckStatus,
                            onCheckServer = onCheckServer,
                            onLogin = onLogin,
                            onRegister = onRegister,
                            onSyncNow = onSyncNow,
                            onRefreshSessions = onRefreshSessions,
                            onRevokeSession = onRevokeSession,
                            onLogout = onLogout
                        )
                    }
                }
            }
        }
    }
}
