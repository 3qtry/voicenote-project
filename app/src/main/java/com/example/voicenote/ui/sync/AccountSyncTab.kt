package com.example.voicenote.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.voicenote.R
import com.example.voicenote.shared.ServerInfoResponse
import com.example.voicenote.shared.SessionDto
import com.example.voicenote.shared.StorageUsageDto
import com.example.voicenote.sync.AccountSessionState
import com.example.voicenote.sync.LogoutLocalDataPolicy
import com.example.voicenote.sync.SyncSettings
import com.example.voicenote.sync.SyncState
import com.example.voicenote.ui.components.trackFocusInput
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountSyncTabContent(
    session: AccountSessionState,
    syncSettings: SyncSettings,
    syncState: SyncState,
    storageUsage: StorageUsageDto?,
    serverInfo: ServerInfoResponse?,
    sessions: List<SessionDto>,
    isBusy: Boolean,
    isLoadingSessions: Boolean,
    errorMessage: String?,
    isCompact: Boolean,
    onClearError: () -> Unit,
    onCheckServer: (serverUrl: String) -> Unit,
    onLogin: (serverUrl: String, username: String, password: String) -> Unit,
    onRegister: (serverUrl: String, username: String, password: String, inviteCode: String?) -> Unit,
    onSyncNow: () -> Unit,
    onRefreshSessions: () -> Unit,
    onRevokeSession: (sessionId: String) -> Unit,
    onLogout: (LogoutLocalDataPolicy) -> Unit,
    onToggleAutoTranscribe: (Boolean) -> Unit,
    onToggleAutoUploadAudio: (Boolean) -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit
) {
    var serverUrlInput by rememberSaveable(session.serverUrl) {
        mutableStateOf(session.serverUrl.ifBlank { "https://" })
    }
    var usernameInput by rememberSaveable { mutableStateOf(session.username.orEmpty()) }
    var passwordInput by remember { mutableStateOf("") }
    var inviteCodeInput by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var isRegisterMode by rememberSaveable { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val dismissFocus = {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    LaunchedEffect(session.isLoggedIn) {
        if (session.isLoggedIn && sessions.isEmpty()) {
            onRefreshSessions()
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("Выйти из аккаунта?") },
            text = {
                Text(
                    "Выберите, что сделать с заметками на этом устройстве. " +
                        "В любом случае копии текстов и конспектов останутся на сервере."
                )
            },
            confirmButton = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = {
                            showLogoutDialog = false
                            onLogout(LogoutLocalDataPolicy.KEEP_LOCALLY)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Оставить заметки на устройстве")
                    }
                    OutlinedButton(
                        onClick = {
                            showLogoutDialog = false
                            onLogout(LogoutLocalDataPolicy.CLEAR_LOCAL_ACCOUNT_DATA)
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Очистить заметки аккаунта с устройства")
                    }
                    TextButton(
                        onClick = { showLogoutDialog = false },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Отмена")
                    }
                }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!errorMessage.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_ci_warning),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onClearError,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_ci_close),
                            contentDescription = "Скрыть",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }

        if (session.requiresReauth) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Сессия истекла или была отозвана. Войдите снова — все локальные заметки сохранены.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (!session.isLoggedIn) {
            AccountSectionTitle("Синхронизация и сервер")
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Аккаунт необязателен — без входа VoiceNote полностью офлайн. " +
                            "При входе тексты и конспекты синхронизируются между устройствами, а сжатое аудио можно передавать через временный буфер.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = serverUrlInput,
                        onValueChange = {
                            serverUrlInput = it
                            onClearError()
                        },
                        label = { Text("Адрес сервера (свой VPS или self-host)") },
                        placeholder = { Text("https://sync.example.com или http://192.168.1.10:8080") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { dismissFocus() }
                        ),
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .trackFocusInput()
                    )

                    if (serverUrlInput.trim().startsWith("http://", ignoreCase = true)) {
                        Text(
                            text = "Внимание: используется незашифрованный HTTP. Рекомендуется только для локальной сети Wi-Fi.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { onCheckServer(serverUrlInput) },
                            enabled = !isBusy && serverUrlInput.trim().length > 8,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_reload),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Проверить сервер", style = MaterialTheme.typography.labelMedium)
                        }

                        if (serverInfo != null) {
                            val ttlDays = (serverInfo.audioTtlHours / 24L).coerceAtLeast(1L)
                            val quotaMb = serverInfo.maxUserAudioBufferBytes / (1024L * 1024L)
                            Text(
                                text = "v${serverInfo.serverVersion} • буфер ${quotaMb} МБ (${ttlDays} дн.)",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF3E9C60)
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!isRegisterMode) {
                            Button(
                                onClick = { isRegisterMode = false },
                                modifier = Modifier.weight(1f).height(34.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text("Вход", style = MaterialTheme.typography.labelMedium) }
                            OutlinedButton(
                                onClick = { isRegisterMode = true },
                                modifier = Modifier.weight(1f).height(34.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text("Регистрация", style = MaterialTheme.typography.labelMedium) }
                        } else {
                            OutlinedButton(
                                onClick = { isRegisterMode = false },
                                modifier = Modifier.weight(1f).height(34.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text("Вход", style = MaterialTheme.typography.labelMedium) }
                            Button(
                                onClick = { isRegisterMode = true },
                                modifier = Modifier.weight(1f).height(34.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text("Регистрация", style = MaterialTheme.typography.labelMedium) }
                        }
                    }

                    OutlinedTextField(
                        value = usernameInput,
                        onValueChange = {
                            usernameInput = it
                            onClearError()
                        },
                        label = { Text("Логин") },
                        placeholder = { Text("a-z, 0-9, ., _, - (от 3 символов)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = { dismissFocus() }
                        ),
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .trackFocusInput()
                    )

                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = {
                            passwordInput = it
                            onClearError()
                        },
                        label = { Text("Пароль") },
                        placeholder = { Text("Минимум 8 символов") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { dismissFocus() }
                        ),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_ci_eye),
                                    contentDescription = "Показать пароль",
                                    tint = if (passwordVisible) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .trackFocusInput()
                    )

                    if (isRegisterMode && (serverInfo == null || serverInfo.inviteCodeRequired)) {
                        OutlinedTextField(
                            value = inviteCodeInput,
                            onValueChange = { inviteCodeInput = it },
                            label = {
                                Text(
                                    if (serverInfo?.inviteCodeRequired == true) "Инвайт-код (обязательно)"
                                    else "Инвайт-код (если требуется сервером)"
                                )
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = { dismissFocus() }
                            ),
                            enabled = !isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .trackFocusInput()
                        )
                    }

                    if (isRegisterMode) {
                        Text(
                            text = "Запомните пароль: регистрация не требует email, поэтому сбросить пароль сможет только администратор сервера.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (isBusy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    Button(
                        onClick = {
                            if (isRegisterMode) {
                                onRegister(serverUrlInput, usernameInput, passwordInput, inviteCodeInput)
                            } else {
                                onLogin(serverUrlInput, usernameInput, passwordInput)
                            }
                        },
                        enabled = !isBusy &&
                            serverUrlInput.trim().length > 8 &&
                            usernameInput.trim().length >= 3 &&
                            passwordInput.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = when {
                                isBusy -> "Подключение..."
                                isRegisterMode -> "Создать аккаунт и синхронизировать"
                                else -> "Войти и синхронизировать"
                            }
                        )
                    }
                }
            }
        } else {
            // Авторизованный профиль
            AccountSectionTitle("Аккаунт")
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "@${session.username.orEmpty()}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = session.serverUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = onSyncNow,
                            enabled = syncState !is SyncState.Syncing && !isBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_ci_reload),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (syncState is SyncState.Syncing) "Синк..." else "Синхронизировать",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    if (syncState is SyncState.Syncing) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    val syncStatusLine = remember(syncState, session.lastSyncAtMs) {
                        val sdf = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.forLanguageTag("ru"))
                        when (syncState) {
                            is SyncState.Syncing -> "Идёт синхронизация заметок..."
                            is SyncState.Error -> "Ошибка синка: ${syncState.message}"
                            is SyncState.Success -> "Синхронизировано: ${sdf.format(Date(syncState.syncedAtMs))}"
                            SyncState.Idle -> if (session.lastSyncAtMs > 0L) {
                                "Последняя синхронизация: ${sdf.format(Date(session.lastSyncAtMs))}"
                            } else {
                                "Готово к синхронизации"
                            }
                        }
                    }
                    Text(
                        text = syncStatusLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (syncState is SyncState.Error) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (storageUsage != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                        val usedMb = storageUsage.usedAudioBytes.toDouble() / (1024.0 * 1024.0)
                        val maxMb = (storageUsage.maxAudioBufferBytes.toDouble() / (1024.0 * 1024.0)).coerceAtLeast(1.0)
                        val fraction = (usedMb / maxMb).toFloat().coerceIn(0f, 1f)
                        val ttlDays = (storageUsage.audioTtlHours / 24L).coerceAtLeast(1L)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Транзитный буфер аудио (${storageUsage.activeAudioCount} ф.)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f / %.0f МБ • TTL %d дн.", usedMb, maxMb, ttlDays),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Настройки записи и передачи аудио
        AccountSectionTitle("Запись и передача аудио")
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SyncToggleRow(
                    title = "Автоматическая расшифровка при записи",
                    subtitle = "Если выключить, телефон просто запишет аудио без нагрузки на CPU и без ASR-модели — удобно для передачи на планшет или ПК.",
                    checked = syncSettings.autoTranscribeAfterRecording,
                    onCheckedChange = onToggleAutoTranscribe
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                SyncToggleRow(
                    title = "Авто-отправка нерасшифрованных записей",
                    subtitle = "После записи без расшифровки автоматически сжимать аудио (.m4a) и отправлять в транзитный буфер.",
                    checked = syncSettings.autoUploadUntranscribedAudio,
                    enabled = session.isLoggedIn,
                    onCheckedChange = onToggleAutoUploadAudio
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                SyncToggleRow(
                    title = "Авто-выгрузка аудио только по Wi-Fi",
                    subtitle = "Фоновая отправка сжатого аудио ждёт подключения к Wi-Fi, чтобы не тратить мобильный трафик.",
                    checked = syncSettings.audioSyncWifiOnly,
                    enabled = session.isLoggedIn,
                    onCheckedChange = onToggleWifiOnly
                )
            }
        }

        if (session.isLoggedIn) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AccountSectionTitle("Подключённые устройства (${sessions.size})")
                TextButton(
                    onClick = onRefreshSessions,
                    enabled = !isLoadingSessions,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text(
                        text = if (isLoadingSessions) "Обновление..." else "Обновить",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            if (sessions.isEmpty()) {
                Text(
                    text = if (isLoadingSessions) "Загрузка списка устройств..." else "Нет данных об активных устройствах",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val sdf = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.forLanguageTag("ru")) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    sessions.forEach { dev ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column {
                                    Text(
                                        text = if (dev.isCurrent) "${dev.deviceName} (это устройство)" else dev.deviceName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (dev.isCurrent) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    Text(
                                        text = "Активность: ${sdf.format(Date(dev.lastUsedAt))}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!dev.isCurrent) {
                                    OutlinedButton(
                                        onClick = { onRevokeSession(dev.id) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        ),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text("Отключить", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = { showLogoutDialog = true },
                enabled = !isBusy,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Выйти из аккаунта")
            }
        }
    }
}

@Composable
private fun AccountSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun SyncToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.6f)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}
