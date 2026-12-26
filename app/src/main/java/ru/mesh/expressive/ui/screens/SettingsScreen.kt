package ru.mesh.expressive.ui.screens

import androidx.compose.animation.AnimatedVisibility
import ru.mesh.expressive.data.local.GlassStyle
import ru.mesh.expressive.ui.components.cardBackdropBlur
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.MenuOpen
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import ru.mesh.expressive.ui.components.Button
import ru.mesh.expressive.ui.components.FilledTonalButton
import ru.mesh.expressive.ui.components.OutlinedButton
import ru.mesh.expressive.ui.components.TextButton
import ru.mesh.expressive.ui.components.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.mesh.expressive.data.ai.AiEndpoint
import ru.mesh.expressive.data.ai.AiEndpointStore
import ru.mesh.expressive.data.model.PrivacyMaskCategory
import ru.mesh.expressive.ui.components.*
import ru.mesh.expressive.ui.components.searchHighlight
import ru.mesh.expressive.ui.theme.*
import ru.mesh.expressive.ui.viewmodel.MainTab
import ru.mesh.expressive.util.ProfileNameFormatter
import ru.mesh.expressive.ui.viewmodel.MeshMainViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    viewModel: MeshMainViewModel,
    isMonetEnabled: Boolean,
    onToggleMonet: (Boolean) -> Unit,
    onNavigateToAuth: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val activeCampusRegion = ru.mesh.expressive.data.remote.RegionRegistry.currentRegion
    val campusCardOverride = ru.mesh.expressive.data.remote.RegionRegistry.campusCardOverride
    val profile by viewModel.studentProfile.collectAsState()
    val isCompactSchedule by viewModel.isCompactSchedule.collectAsState()
    val showWeightedGpa by viewModel.showWeightedGpa.collectAsState()
    val hideCompletedQuests by viewModel.hideCompletedQuests.collectAsState()
    val enableSpringPhysics by viewModel.enableSpringPhysics.collectAsState()
    val hideEmptyScheduleDays by viewModel.hideEmptyScheduleDays.collectAsState()
    val hideExtraActivities by viewModel.hideExtraActivities.collectAsState()
    val gpaTargetScore by viewModel.gpaTargetScore.collectAsState()
    val autoRefreshMinutes by viewModel.autoRefreshMinutes.collectAsState()
    val gamification by viewModel.gamificationProfile.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val hasAppLock by viewModel.hasAppLock.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val isAmoledDark by viewModel.isAmoledDark.collectAsState()
    val studyPeriodMode by viewModel.studyPeriodMode.collectAsState()
    val startTab by viewModel.startTab.collectAsState()
    val homeworkTabsOrder by viewModel.homeworkTabsOrder.collectAsState()
    val homeworkDefaultTab by viewModel.homeworkDefaultTab.collectAsState()
    val customDisplayName by viewModel.customDisplayName.collectAsState()
    val hapticFeedbackEnabled by viewModel.hapticFeedbackEnabled.collectAsState()
    val hideCompletedHomework by viewModel.hideCompletedHomework.collectAsState()
    val isAutoUpdatesAndCounterEnabled by viewModel.isAutoUpdatesAndCounterEnabled.collectAsState()
    val bypassVpnForNetwork by viewModel.bypassVpnForNetwork.collectAsState()
    val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsState()
    val notifyConfig by viewModel.marksNotifyConfig.collectAsState()
    val dockStyle by viewModel.dockStyle.collectAsState()
    val dockRightAction by viewModel.dockRightAction.collectAsState()
    val menuStyle by viewModel.menuStyle.collectAsState()
    val searchPlacement by viewModel.searchPlacement.collectAsState()
    val eventsFeedPlacement by viewModel.eventsFeedPlacement.collectAsState()
    val accentPresetId by viewModel.accentPresetId.collectAsState()
    val appFontId by viewModel.appFontId.collectAsState()
    val appFontScale by viewModel.appFontScale.collectAsState()
    val appFontWeightDelta by viewModel.appFontWeightDelta.collectAsState()
    val childrenList by viewModel.childrenList.collectAsState()
    val isParentAccount by viewModel.isParentAccount.collectAsState()
    val customAccentArgb by viewModel.customAccentArgb.collectAsState()
    val wallpaperAccentArgb by viewModel.wallpaperAccentArgb.collectAsState()
    val themeReveal = ru.mesh.expressive.ui.components.LocalThemeReveal.current
    val wallpaperPath by viewModel.wallpaperPath.collectAsState()
    val wallpaperDim by viewModel.wallpaperDim.collectAsState()
    val wallpaperBlur by viewModel.wallpaperBlur.collectAsState()
    val glassStyle by viewModel.glassStyle.collectAsState()
    val isTranslucentCards by viewModel.isTranslucentCards.collectAsState()
    val cardOpacity by viewModel.cardOpacity.collectAsState()
    val dockOpacity by viewModel.dockOpacity.collectAsState()
    val dockTabs by viewModel.dockTabs.collectAsState()
    val drawerVisibleTabs by viewModel.drawerVisibleTabs.collectAsState()
    val isCollegeRegion by viewModel.isCollegeRegion.collectAsState()
    val cookieSessionLogin by viewModel.cookieSessionLogin.collectAsState()
    val customClubs by viewModel.customClubs.collectAsState()

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.updateMarksNotifyConfig(context) { it.copy(enabled = true) }
        } else {
            Toast.makeText(context, "Разрешение на уведомления не выдано", Toast.LENGTH_SHORT).show()
        }
    }

    var showTokenDialog by remember { mutableStateOf(false) }
    var showResetConfirmDialog by remember { mutableStateOf(false) }
    var showClassInfoDialog by remember { mutableStateOf(false) }
    var showAvatarDialog by remember { mutableStateOf(false) }
    var isAvatarLoading by remember { mutableStateOf(false) }
    var pendingWallpaperUri by remember { mutableStateOf<Uri?>(null) }
    var showDockTabsDialog by remember { mutableStateOf(false) }
    var showAppFontDialog by remember { mutableStateOf(false) }
    var showDrawerVisibilityDialog by remember { mutableStateOf(false) }
    var showGpaTargetDialog by remember { mutableStateOf(false) }
    var showCustomClubDialog by remember { mutableStateOf(false) }
    var editingClub by remember { mutableStateOf<ru.mesh.expressive.data.model.CustomClubItem?>(null) }
    val aiStore = remember(viewModel) { AiEndpointStore(viewModel.sessionManager) }
    var aiConfig by remember { mutableStateOf(aiStore.load()) }
    var aiEditorVisible by remember { mutableStateOf(false) }
    var aiEditingEndpoint by remember { mutableStateOf<AiEndpoint?>(null) }
    var aiDeletingEndpoint by remember { mutableStateOf<AiEndpoint?>(null) }
    var aiGradualCdzInsert by remember { mutableStateOf(viewModel.sessionManager.aiGradualCdzInsert) }
    var aiGradualCdzMinutes by remember { mutableIntStateOf(viewModel.sessionManager.aiGradualCdzMinutes) }

    val wallpaperPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            pendingWallpaperUri = uri
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    isAvatarLoading = true
                    viewModel.uploadAvatar(bytes, "avatar.jpg") { ok, err ->
                        isAvatarLoading = false
                        android.widget.Toast.makeText(
                            context,
                            if (ok) "Аватар обновлён" else (err ?: "Не удалось обновить аватар"),
                            if (ok) android.widget.Toast.LENGTH_SHORT else android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (_: Exception) {
                isAvatarLoading = false
            }
        }
    }

    val settingsTabs = remember {
        listOf(
            "GENERAL" to "Общее",
            "APPEARANCE" to "Вид",
            "STUDY" to "Учёба",
            "AI" to "ИИ",
            "NOTIFICATIONS" to "Уведомления",
            "WIDGETS" to "Виджеты"
        )
    }
    var selectedSettingsTab by remember { mutableStateOf(settingsTabs.first()) }
    val pendingSettingsTab by viewModel.pendingSettingsTab.collectAsState()
    val pendingSettingsCardKey by viewModel.pendingSettingsCardKey.collectAsState()
    val settingsListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var highlightedSettingKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingSettingsTab) {
        val target = pendingSettingsTab ?: return@LaunchedEffect
        settingsTabs.find { it.first == target }?.let {
            selectedSettingsTab = it
        }
        viewModel.clearPendingSettingsTab()
    }

    LaunchedEffect(pendingSettingsCardKey, selectedSettingsTab) {
        val key = pendingSettingsCardKey ?: return@LaunchedEffect
        highlightedSettingKey = key
        val scrollIdx = when (key) {
            "cfg_theme", "cfg_wallpaper" -> 0
            "cfg_dock", "cfg_drawer" -> 1
            "cfg_gpa" -> 1
            "cfg_notify" -> 0
            "cfg_updates" -> 1
            else -> 0
        }
        kotlinx.coroutines.delay(80)
        settingsListState.animateScrollToItem(scrollIdx)
        viewModel.clearPendingSettingsCardKey()
    }

    LaunchedEffect(highlightedSettingKey) {
        if (highlightedSettingKey != null) {
            kotlinx.coroutines.delay(1600)
            highlightedSettingKey = null
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                items = settingsTabs,
                selectedItem = selectedSettingsTab,
                onItemSelected = { selectedSettingsTab = it },
                label = { it.second },
                showCheckmark = true,
                scrollable = true,
                fillWidth = false
            )
        }

        LazyColumn(
            state = settingsListState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 120.dp)
        ) {
        if (selectedSettingsTab.first == "GENERAL") {
        // 1. Account & Profile Card (M3 Expressive Segmented Hero)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val profileTopShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .cardBackdropBlur(profileTopShape),
                    shape = profileTopShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val display = ProfileNameFormatter.resolve(profile)
                        val openPrivacySheet = LocalOpenPrivacyModeSheet.current
                        val settingsHaptic = LocalHapticFeedback.current
                        Box(
                            modifier = Modifier
                                .size(60.dp)
                                .clickable { showAvatarDialog = true }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .align(Alignment.Center)
                                    .clip(CircleShape)
                                    .privacyCategoryBlur(
                                        category = PrivacyMaskCategory.NAME,
                                        shape = CircleShape,
                                        blurRadius = 10.dp
                                    )
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                if (!profile.avatarUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = profile.avatarUrl,
                                        contentDescription = "Аватар",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    when {
                                        display.initials.isNotBlank() -> Text(
                                            text = display.initials,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        display.isError -> Icon(
                                            imageVector = Icons.Rounded.ErrorOutline,
                                            contentDescription = display.name,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        else -> CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }

                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                shadowElevation = 2.dp,
                                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.surfaceContainerHigh),
                                modifier = Modifier
                                    .size(22.dp)
                                    .align(Alignment.BottomEnd)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.PhotoCamera,
                                        contentDescription = "Сменить аватар",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            val displayName = remember(profile, customDisplayName, viewModel.isLoggedIn) {
                                if (viewModel.isLoggedIn) {
                                    customDisplayName.ifBlank { display.name }
                                } else {
                                    "Демо-режим"
                                }
                            }
                            var showEditNameDialog by remember { mutableStateOf(false) }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .combinedClickable(
                                        onClick = { if (viewModel.isLoggedIn) showEditNameDialog = true },
                                        onDoubleClick = {
                                            settingsHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            openPrivacySheet()
                                        }
                                    )
                            ) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    color = if (viewModel.isLoggedIn && display.isError && customDisplayName.isBlank()) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .privacyCategoryBlur(
                                            category = PrivacyMaskCategory.NAME,
                                            shape = RoundedCornerShape(8.dp),
                                            blurRadius = 10.dp
                                        )
                                )
                                if (viewModel.isLoggedIn) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "Изменить имя",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            if (showEditNameDialog) {
                                var nameDraft by remember(customDisplayName) {
                                    mutableStateOf(customDisplayName.ifBlank { display.name })
                                }
                                AlertDialog(
                                    onDismissRequest = { showEditNameDialog = false },
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
                                    title = { Text("Изменить имя") },
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedTextField(
                                                value = nameDraft,
                                                onValueChange = { nameDraft = it },
                                                label = { Text("Отображаемое имя") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            Text(
                                                text = "Оставьте пустым или нажмите «Сбросить», чтобы вернуть имя из МЭШ.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    confirmButton = {
                                        Button(
                                            onClick = {
                                                viewModel.setCustomDisplayName(nameDraft)
                                                showEditNameDialog = false
                                            },
                                            shape = PillShape
                                        ) {
                                            Text("Сохранить")
                                        }
                                    },
                                    dismissButton = {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (customDisplayName.isNotBlank()) {
                                                TextButton(
                                                    onClick = {
                                                        viewModel.setCustomDisplayName("")
                                                        showEditNameDialog = false
                                                    }
                                                ) {
                                                    Text("Сбросить")
                                                }
                                            }
                                            TextButton(onClick = { showEditNameDialog = false }) {
                                                Text("Отмена")
                                            }
                                        }
                                    }
                                )
                            }
                            Text(
                                text = if (viewModel.isLoggedIn) "${profile.className} • ${profile.schoolName}" else "Локальные демо-данные",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = if (viewModel.isLoggedIn) {
                                    Modifier.privacyCategoryBlur(
                                        category = PrivacyMaskCategory.SCHOOL,
                                        shape = RoundedCornerShape(6.dp),
                                        blurRadius = 9.dp
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            if (viewModel.isLoggedIn && isParentAccount) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Surface(
                                    shape = PillShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = "Родительский аккаунт",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        ru.mesh.expressive.ui.components.ExpressiveIconButton(
                            tooltipText = if (viewModel.isLoggedIn) "Выйти из аккаунта" else "Войти",
                            onClick = {
                                if (viewModel.isLoggedIn) {
                                    viewModel.logout()
                                } else {
                                    onNavigateToAuth()
                                }
                            },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                imageVector = if (viewModel.isLoggedIn) Icons.AutoMirrored.Rounded.Logout else Icons.AutoMirrored.Rounded.Login,
                                contentDescription = if (viewModel.isLoggedIn) "Выйти" else "Войти",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Нижний сегмент: быстрые действия профиля в стиле M3 Connected Group
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val avatarActionShape = RoundedCornerShape(
                        topStart = 6.dp,
                        topEnd = 6.dp,
                        bottomStart = 24.dp,
                        bottomEnd = if (viewModel.isLoggedIn) 6.dp else 24.dp
                    )
                    Surface(
                        onClick = { showAvatarDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .cardBackdropBlur(avatarActionShape),
                        shape = avatarActionShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Аватар", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }

                    if (viewModel.isLoggedIn) {
                        val classActionShape = RoundedCornerShape(6.dp)
                        Surface(
                            onClick = { showClassInfoDialog = true },
                            modifier = Modifier
                                .weight(1f)
                                .cardBackdropBlur(classActionShape),
                            shape = classActionShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Badge, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Данные", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }

                        val tokenActionShape = RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 6.dp, bottomEnd = 24.dp)
                        Surface(
                            onClick = { showTokenDialog = true },
                            modifier = Modifier
                                .weight(1f)
                                .cardBackdropBlur(tokenActionShape),
                            shape = tokenActionShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Токен", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // 1b. Section: Безопасность (скрывается, когда пароль уже установлен)
        if (!hasAppLock) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SettingsSectionHeader("Безопасность")
                    ExpressiveSegmentedCard(index = 0, count = 1) {
                        SettingsActionRow(
                            icon = Icons.Rounded.Lock,
                            title = "Пароль при входе",
                            subtitle = "Защитить дневник паролем из 4 цифр или отпечатком",
                            accentIcon = true,
                            onClick = { viewModel.requestPinSetup() }
                        )
                    }
                }
            }
        }

        // 2. Section: Школьная карта
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Школьная карта")
                ExpressiveSegmentedCard(index = 0, count = 1) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsIconBadge(icon = Icons.Rounded.Badge)
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                "Карта в приложении",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "По умолчанию: ${activeCampusRegion.defaultCampusCardName} • ${activeCampusRegion.shortName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                        items = ru.mesh.expressive.data.remote.CampusCardKind.entries,
                        selectedItem = campusCardOverride,
                        onItemSelected = { viewModel.setCampusCardOverride(it) },
                        label = { it.title },
                        showCheckmark = true,
                        scrollable = false
                    )
                    Text(
                        text = "Сейчас: ${activeCampusRegion.campusCardName}. Выбор применяется к меню, " +
                            "экрану карты и разделу питания. «По региону» возвращает карту по умолчанию.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 2b. Section: Смена пароля (показывается, когда пароль уже установлен)
        if (hasAppLock) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SettingsSectionHeader("Безопасность")
                    ExpressiveSegmentedCard(index = 0, count = 1) {
                        SettingsActionRow(
                            icon = Icons.Rounded.Lock,
                            title = "Сменить пароль",
                            subtitle = "Изменить PIN-код для входа в дневник",
                            accentIcon = true,
                            onClick = { viewModel.requestPinChange() }
                        )
                    }
                }
            }
        }

        if (viewModel.isLoggedIn && (isParentAccount || childrenList.size > 1) && childrenList.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SettingsSectionHeader("Дети (${childrenList.size})")
                    childrenList.forEachIndexed { idx, child ->
                        val isActive = child.id == profile.id
                        ExpressiveSegmentedCard(index = idx, count = childrenList.size) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (!isActive) viewModel.selectChild(child.id)
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SettingsIconBadge(
                                    icon = Icons.Rounded.Person,
                                    accent = isActive
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = child.fullName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.privacyCategoryBlur(
                                            category = PrivacyMaskCategory.NAME,
                                            shape = RoundedCornerShape(6.dp),
                                            blurRadius = 9.dp
                                        )
                                    )
                                    val sub = listOf(child.className, child.schoolName)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" • ")
                                    if (sub.isNotBlank()) {
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.privacyCategoryBlur(
                                                category = PrivacyMaskCategory.SCHOOL,
                                                shape = RoundedCornerShape(6.dp),
                                                blurRadius = 9.dp
                                            )
                                        )
                                    }
                                }
                                if (isActive) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "Выбран",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        } // end GENERAL top

        if (selectedSettingsTab.first == "APPEARANCE") {
        // 3. Section: Внешний вид и интерфейс
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Внешний вид и интерфейс")
                ExpressiveSegmentedCard(index = 0, count = 10) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsIconBadge(icon = Icons.Rounded.DarkMode)
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text("Тема оформления", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Светлый, тёмный или системный режим", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val themeOptions = remember {
                        listOf("SYSTEM" to "Системная", "DARK" to "Тёмная", "LIGHT" to "Светлая")
                    }
                    val selectedThemeOption = themeOptions.find { it.first == themeMode } ?: themeOptions.first()
                    ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                        items = themeOptions,
                        selectedItem = selectedThemeOption,
                        onItemSelected = { viewModel.setThemeMode(it.first) },
                        label = { it.second },
                        showCheckmark = true,
                        scrollable = false
                    )
                }
                ExpressiveSegmentedCard(index = 1, count = 10) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.Contrast,
                        title = "AMOLED чёрный",
                        subtitle = "Чистый чёрный фон (#000000) для OLED-экранов в тёмной теме",
                        isChecked = isAmoledDark,
                        onCheckedChange = { viewModel.toggleAmoledDark(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 2, count = 10, highlighted = highlightedSettingKey == "cfg_theme") {
                    val accentPresets = remember {
                        PRESET_ACCENTS.map { Triple(it.id, it.name, it.seedColor) }
                    }
                    AccentColorPickerCard(
                        selectedAccentId = accentPresetId,
                        customArgb = customAccentArgb,
                        wallpaperAccentArgb = if (!wallpaperPath.isNullOrBlank()) wallpaperAccentArgb else null,
                        wallpaperPath = wallpaperPath,
                        presets = accentPresets,
                        onSelectAccent = { id, customArgb ->
                            viewModel.setAccentPreset(id, customArgb)
                        }
                    )
                }
                ExpressiveSegmentedCard(index = 3, count = 10) {
                    MaterialColorsSettingsContent(viewModel = viewModel)
                }
                ExpressiveSegmentedCard(index = 4, count = 10, highlighted = highlightedSettingKey == "cfg_wallpaper") {
                    WallpaperSettingsCard(
                        hasWallpaper = !wallpaperPath.isNullOrBlank(),
                        dim = wallpaperDim,
                        blur = wallpaperBlur,
                        translucentCards = isTranslucentCards,
                        cardOpacity = cardOpacity,
                        dockOpacity = dockOpacity,
                        glassStyle = glassStyle,
                        onPickWallpaper = { wallpaperPicker.launch("image/*") },
                        onRemoveWallpaper = {
                            if (themeReveal != null) {
                                themeReveal.reveal(null) { viewModel.setWallpaper(null) }
                            } else {
                                viewModel.setWallpaper(null)
                            }
                        },
                        onDimChange = { viewModel.setWallpaperDim(it) },
                        onBlurChange = { viewModel.setWallpaperBlur(it) },
                        onToggleTranslucent = { viewModel.toggleTranslucentCards(it) },
                        onCardOpacityChange = { viewModel.setCardOpacity(it) },
                        onDockOpacityChange = { viewModel.setDockOpacity(it) },
                        onGlassStyleChange = { viewModel.setGlassStyle(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 5, count = 10) {
                    AppIconPickerCard()
                }
                ExpressiveSegmentedCard(index = 6, count = 10) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.TouchApp,
                        title = "Пружинная физика анимаций",
                        subtitle = "Эффект упругости Material Expressive при нажатиях",
                        isChecked = enableSpringPhysics,
                        onCheckedChange = { viewModel.toggleEnableSpringPhysics(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 7, count = 10) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.Vibration,
                        title = "Тактильный отклик (Вибрация)",
                        subtitle = "Мягкий виброотклик при переключении экранов и действий",
                        isChecked = hapticFeedbackEnabled,
                        onCheckedChange = { viewModel.toggleHapticFeedback(it) }
                    )
                }
                SnowSettingsCard(
                    viewModel = viewModel,
                    index = 8,
                    count = 10
                )
                ExpressiveSegmentedCard(index = 9, count = 10, highlighted = highlightedSettingKey == "cfg_theme") {
                    val currentFont = remember(appFontId) {
                        ru.mesh.expressive.ui.theme.findFontOption(appFontId)
                    }
                    val sfProHeadings by ru.mesh.expressive.ui.theme.AppFontPreferences.sfProHeadings.collectAsState()
                    val fontStates by ru.mesh.expressive.ui.theme.DownloadableFontManager.states.collectAsState()
                    val fontVersion by ru.mesh.expressive.ui.theme.DownloadableFontManager.fontVersion.collectAsState()
                    LaunchedEffect(context) {
                        ru.mesh.expressive.ui.theme.AppFontPreferences.init(context)
                        ru.mesh.expressive.ui.theme.DownloadableFontManager.init(context)
                    }
                    val sfProOption = remember {
                        ru.mesh.expressive.ui.theme.findFontOption(ru.mesh.expressive.ui.theme.APP_FONT_SF_PRO)
                    }
                    val sfProDownloadState = fontStates[ru.mesh.expressive.ui.theme.APP_FONT_SF_PRO]
                        ?: ru.mesh.expressive.ui.theme.FontDownloadState.NotDownloaded
                    val currentFontAvailable = remember(appFontId, fontVersion, fontStates) {
                        ru.mesh.expressive.ui.theme.DownloadableFontManager.isFontAvailable(context, appFontId)
                    }
                    val currentFontSubtitle = if (currentFont.isDownloadable && !currentFontAvailable) {
                        "${currentFont.displayName} · Не скачан (${currentFont.approxSizeLabel.orEmpty()})"
                    } else {
                        "${currentFont.displayName} · ${currentFont.subtitle}"
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SettingsActionRow(
                            icon = Icons.Rounded.TextFields,
                            title = "Шрифт приложения",
                            subtitle = currentFontSubtitle,
                            onClick = { showAppFontDialog = true }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        val sfProSubtitle = when (sfProDownloadState) {
                            is ru.mesh.expressive.ui.theme.FontDownloadState.Downloading -> {
                                val pct = if (sfProDownloadState.progress >= 0f) {
                                    " ${(sfProDownloadState.progress * 100f).roundToInt()}%"
                                } else ""
                                "Загрузка SF Pro$pct..."
                            }
                            is ru.mesh.expressive.ui.theme.FontDownloadState.Error ->
                                "Ошибка загрузки SF Pro: ${sfProDownloadState.message}"
                            is ru.mesh.expressive.ui.theme.FontDownloadState.NotDownloaded ->
                                "Потребуется скачать SF Pro (${sfProOption.approxSizeLabel ?: "5.9 МБ"})"
                            is ru.mesh.expressive.ui.theme.FontDownloadState.Downloaded ->
                                "Использовать SF Pro для заголовков поверх основного шрифта"
                        }
                        SettingsToggleRow(
                            icon = Icons.Rounded.Title,
                            title = "SF Pro для заголовков",
                            subtitle = sfProSubtitle,
                            isChecked = sfProHeadings,
                            onCheckedChange = { enabled ->
                                ru.mesh.expressive.ui.theme.AppFontPreferences.setSfProHeadings(context, enabled)
                                if (enabled && sfProDownloadState !is ru.mesh.expressive.ui.theme.FontDownloadState.Downloaded) {
                                    ru.mesh.expressive.ui.theme.DownloadableFontManager.downloadFont(context, sfProOption)
                                }
                            }
                        )
                        if (sfProDownloadState is ru.mesh.expressive.ui.theme.FontDownloadState.Downloading &&
                            sfProDownloadState.progress >= 0f
                        ) {
                            ru.mesh.expressive.ui.components.M3WavyProgressIndicator(
                                progress = sfProDownloadState.progress,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Размер шрифта",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "${(appFontScale * 100f).roundToInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            ru.mesh.expressive.ui.components.M3ExpressiveSlider(
                                value = appFontScale.coerceIn(0.85f, 1.25f),
                                onValueChange = { raw ->
                                    val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.85f, 1.25f)
                                    viewModel.setAppFontScale(snapped)
                                },
                                valueRange = 0.85f..1.25f,
                                steps = 7,
                                valueLabel = { "${(it * 100f).roundToInt()}%" }
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val weightLabel = when {
                                appFontWeightDelta <= -50 -> "Тонкий (-100)"
                                appFontWeightDelta < 50 -> "Обычный (0)"
                                appFontWeightDelta < 150 -> "Средний (+100)"
                                else -> "Жирный (+200)"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Жирность шрифта",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = weightLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            ru.mesh.expressive.ui.components.M3ExpressiveSlider(
                                value = appFontWeightDelta.toFloat().coerceIn(-100f, 200f),
                                onValueChange = { raw ->
                                    val snapped = ((raw / 100f).roundToInt() * 100).coerceIn(-100, 200)
                                    viewModel.setAppFontWeightDelta(snapped)
                                },
                                valueRange = -100f..200f,
                                steps = 2,
                                valueLabel = { v ->
                                    when {
                                        v <= -50f -> "Тонкий"
                                        v < 50f -> "Обычный"
                                        v < 150f -> "Средний"
                                        else -> "Жирный"
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        // Section: Навигация и стартовый экран
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Навигация и экран запуска")
                ExpressiveSegmentedCard(index = 0, count = 5, highlighted = highlightedSettingKey == "cfg_dock") {
                    DockStylePickerCard(
                        dockStyle = dockStyle,
                        rightAction = dockRightAction,
                        onSelectDockStyle = { viewModel.setDockStyle(it) },
                        onSelectRightAction = { viewModel.setDockRightAction(it) },
                        searchPlacement = searchPlacement,
                        onSelectSearchPlacement = { viewModel.setSearchPlacement(it) },
                        eventsFeedPlacement = eventsFeedPlacement,
                        onSelectEventsFeedPlacement = { viewModel.setEventsFeedPlacement(it) },
                        menuStyle = menuStyle,
                        onSelectMenuStyle = { viewModel.setMenuStyle(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 1, count = 5) {
                    SettingsActionRow(
                        icon = Icons.Rounded.ViewWeek,
                        title = "Вкладки нижней панели",
                        subtitle = "Выбрано ${dockTabs.size} из 5 разделов, настройка порядка",
                        onClick = { showDockTabsDialog = true }
                    )
                }
                val isTopMenu = menuStyle != "OLD"
                ExpressiveSegmentedCard(index = 2, count = 5, highlighted = highlightedSettingKey == "cfg_drawer") {
                    SettingsActionRow(
                        icon = Icons.AutoMirrored.Rounded.MenuOpen,
                        title = if (isTopMenu) "Разделы верхнего меню" else "Разделы бокового меню",
                        subtitle = if (isTopMenu) {
                            "Видимость и стиль верхнего меню (плитки сверху)"
                        } else {
                            "Видимость и стиль бокового меню"
                        },
                        onClick = { showDrawerVisibilityDialog = true }
                    )
                }
                ExpressiveSegmentedCard(index = 3, count = 5) {
                    SettingsActionRow(
                        icon = Icons.Rounded.DashboardCustomize,
                        title = "Редактор главной",
                        subtitle = "Порядок блоков, удаление и лента последних оценок",
                        onClick = { viewModel.enterDashboardEditMode() }
                    )
                }
                ExpressiveSegmentedCard(index = 4, count = 5) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsIconBadge(icon = Icons.Rounded.Home)
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text("Стартовый экран", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Какой раздел открывать первым при входе в приложение", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val startTabOptions = remember {
                        listOf(
                            "DASHBOARD" to "Главная",
                            "SCHEDULE" to "Расписание",
                            "HOMEWORK" to "Задания",
                            "MARKS" to "Оценки"
                        )
                    }
                    val selectedStartTabOption = startTabOptions.find { it.first == startTab } ?: startTabOptions.first()
                    ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                        items = startTabOptions,
                        selectedItem = selectedStartTabOption,
                        onItemSelected = { viewModel.setStartTab(it.first) },
                        label = { it.second },
                        showCheckmark = true,
                        scrollable = true
                    )
                }
            }
        }

        } // end APPEARANCE

        if (selectedSettingsTab.first == "STUDY") {
        // Section: Расписание и Домашние задания
        item {
            var showScheduleDisplaySheet by remember { mutableStateOf(false) }
            var showHomeworkTabsDialog by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Расписание и Задания")
                ExpressiveSegmentedCard(index = 0, count = 6, highlighted = highlightedSettingKey == "cfg_dock") {
                    SettingsActionRow(
                        icon = Icons.Rounded.Tune,
                        title = "Отображение расписания",
                        subtitle = "Кабинеты, пары, замены, иконки колледжей, виджеты",
                        accentIcon = true,
                        onClick = { showScheduleDisplaySheet = true }
                    )
                }
                ExpressiveSegmentedCard(index = 1, count = 6) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.ViewAgenda,
                        title = "Компактный вид расписания",
                        subtitle = "Уменьшенные карточки уроков для плотного отображения",
                        isChecked = isCompactSchedule,
                        onCheckedChange = { viewModel.toggleCompactSchedule(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 2, count = 6) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.EventBusy,
                        title = "Скрывать пустые дни",
                        subtitle = "Не показывать в полоске дни без запланированных уроков",
                        isChecked = hideEmptyScheduleDays,
                        onCheckedChange = { viewModel.toggleHideEmptyScheduleDays(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 3, count = 6, highlighted = highlightedSettingKey == "cfg_drawer") {
                    SettingsToggleRow(
                        icon = Icons.Rounded.FilterListOff,
                        title = "Скрывать кружки и внеурочку",
                        subtitle = "Скрыть доп. образование (AE) и внеурочную деятельность (EC)",
                        isChecked = hideExtraActivities,
                        onCheckedChange = { viewModel.toggleHideExtraActivities(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 4, count = 6) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.CheckCircleOutline,
                        title = "Скрывать сделанную домашку",
                        subtitle = "Не показывать уже выполненные домашние задания в списке",
                        isChecked = hideCompletedHomework,
                        onCheckedChange = { viewModel.toggleHideCompletedHomework(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 5, count = 6) {
                    SettingsActionRow(
                        icon = Icons.Rounded.Reorder,
                        title = "Вкладки домашних заданий",
                        subtitle = "Главная: $homeworkDefaultTab · порядок вкладок",
                        onClick = { showHomeworkTabsDialog = true }
                    )
                }
            }
            if (showScheduleDisplaySheet) {
                ru.mesh.expressive.ui.components.ScheduleDisplaySettingsSheet(
                    viewModel = viewModel,
                    onDismiss = { showScheduleDisplaySheet = false }
                )
            }
            if (showHomeworkTabsDialog) {
                AlertDialog(
                    onDismissRequest = { showHomeworkTabsDialog = false },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f),
                    title = { Text("Вкладки домашних заданий") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = "Главная вкладка при открытии ДЗ",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                                items = homeworkTabsOrder,
                                selectedItem = homeworkDefaultTab,
                                onItemSelected = { viewModel.setHomeworkDefaultTab(it) },
                                label = { it },
                                showCheckmark = true,
                                scrollable = true
                            )
                            HorizontalDivider()
                            Text(
                                text = "Порядок вкладок",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                homeworkTabsOrder.forEachIndexed { index, tabName ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 1f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "${index + 1}. $tabName",
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(
                                                onClick = { viewModel.moveHomeworkTab(index, -1) },
                                                enabled = index > 0,
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.ArrowUpward,
                                                    contentDescription = "Выше",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { viewModel.moveHomeworkTab(index, 1) },
                                                enabled = index < homeworkTabsOrder.lastIndex,
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.ArrowDownward,
                                                    contentDescription = "Ниже",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = { showHomeworkTabsDialog = false },
                            shape = PillShape
                        ) {
                            Text("Готово")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { viewModel.resetHomeworkTabsOrder() }) {
                            Text("Сбросить порядок")
                        }
                    }
                )
            }
        }

        // 3.5. Section: Мои кружки и секции
        item {
            CustomClubsSettingsSection(
                clubs = customClubs,
                onAddClub = {
                    editingClub = null
                    showCustomClubDialog = true
                },
                onEditClub = { club ->
                    editingClub = club
                    showCustomClubDialog = true
                },
                onToggleClub = { id, enabled -> viewModel.toggleCustomClubEnabled(id, enabled) },
                onDeleteClub = { id -> viewModel.deleteCustomClub(id) }
            )
        }

        // 4. Section: Оценки и Успеваемость
        item {
            val dashboardGpaScope by viewModel.dashboardGpaScope.collectAsState()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Оценки и Цели успеваемости")
                ExpressiveSegmentedCard(index = 0, count = 4, highlighted = highlightedSettingKey == "cfg_gpa") {
                    SettingsToggleRow(
                        icon = Icons.Rounded.Calculate,
                        title = "Средневзвешенный балл",
                        subtitle = "Учитывать коэффициенты веса контрольных и экзаменов",
                        isChecked = showWeightedGpa,
                        accentIcon = true,
                        onCheckedChange = { viewModel.toggleShowWeightedGpa(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 1, count = 4) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsIconBadge(icon = Icons.Rounded.CalendarMonth)
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text("Оценочные периоды", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Автоопределение по API МЭШ или ручной выбор", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val periodOptions = remember {
                        listOf(
                            "AUTO" to "Авто",
                            "SEMESTERS" to "Полугодия",
                            "QUARTERS" to "Четверти",
                            "TRIMESTERS" to "Триместры",
                            "MODULES" to "Модули"
                        )
                    }
                    val selectedPair = periodOptions.find { it.first == studyPeriodMode } ?: periodOptions.first()
                    ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                        items = periodOptions,
                        selectedItem = selectedPair,
                        onItemSelected = { viewModel.setStudyPeriodMode(it.first) },
                        label = { it.second },
                        scrollable = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ExpressiveSegmentedCard(index = 2, count = 4) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsIconBadge(icon = Icons.Rounded.TrendingUp)
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text("Средний балл на главной", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("За текущий триместр/четверть или за весь год", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val gpaScopeOptions = remember {
                        listOf(
                            "PERIOD" to "Период",
                            "MONTH" to "Месяц",
                            "YEAR" to "За год"
                        )
                    }
                    val selectedScope = gpaScopeOptions.find { it.first == dashboardGpaScope } ?: gpaScopeOptions.first()
                    ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                        items = gpaScopeOptions,
                        selectedItem = selectedScope,
                        onItemSelected = { viewModel.setDashboardGpaScope(it.first) },
                        label = { it.second },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ExpressiveSegmentedCard(index = 3, count = 4) {
                    GpaTargetScoreContent(
                        gpaTargetScore = gpaTargetScore,
                        onValueChange = { viewModel.setGpaTargetScore(it) },
                        onScoreClick = { showGpaTargetDialog = true }
                    )
                }
            }
        }

        // 5. Section: Звезды и Автоматизация
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Звезды и Автоматизация")
                ExpressiveSegmentedCard(index = 0, count = 2, highlighted = highlightedSettingKey == "cfg_updates") {
                    SettingsToggleRow(
                        icon = Icons.Rounded.Star,
                        title = "Режим бесконечных звезд",
                        subtitle = "Разблокирует все визуальные награды профиля (Dev)",
                        isChecked = gamification.infiniteStarsOverride,
                        onCheckedChange = { viewModel.toggleInfiniteStars(it) }
                    )
                }
                ExpressiveSegmentedCard(index = 1, count = 2) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.CheckCircleOutline,
                        title = "Скрывать сданные задания",
                        subtitle = "Оставлять в списке только активные задания за звезды",
                        isChecked = hideCompletedQuests,
                        onCheckedChange = { viewModel.toggleHideCompletedQuests(it) }
                    )
                }
            }
        }

        // 6. Section: Сервисы
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Сервисы")
                ExpressiveSegmentedCard(index = 0, count = 1) {
                    SettingsActionRow(
                        icon = Icons.Rounded.School,
                        title = "Сферум",
                        subtitle = "Учебный профиль, Сферум ID и электронный дневник",
                        accentIcon = true,
                        onClick = { openSferumInMax(context) }
                    )
                }
            }
        }

        } // end STUDY

        if (selectedSettingsTab.first == "NOTIFICATIONS") {
        // 5.5. Section: Уведомления об оценках
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Уведомления об оценках")
                ExpressiveSegmentedCard(index = 0, count = 1, highlighted = highlightedSettingKey == "cfg_notify") {
                    SettingsToggleRow(
                        icon = Icons.Rounded.NotificationsActive,
                        title = "Уведомления об оценках",
                        subtitle = "Фоновый мониторинг выставления, исправлений и точек",
                        isChecked = notifyConfig.enabled,
                        accentIcon = true,
                        onCheckedChange = { enable ->
                            if (enable && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                                !ru.mesh.expressive.util.MarksNotificationManager.hasNotificationPermission(context)
                            ) {
                                notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                viewModel.updateMarksNotifyConfig(context) { it.copy(enabled = enable) }
                            }
                        }
                    )
                }
            }
        }

        if (notifyConfig.enabled) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SettingsSectionHeader("События")
                    ExpressiveSegmentedCard(index = 0, count = 6) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.AddTask,
                            title = "Новые оценки",
                            subtitle = "При выставлении новой оценки в журнал",
                            isChecked = notifyConfig.notifyNew,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(notifyNew = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 1, count = 6) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.EditNote,
                            title = "Исправления и изменения",
                            subtitle = "Когда оценка изменена или закрыта точка (2. → 5*)",
                            isChecked = notifyConfig.notifyChanged,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(notifyChanged = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 2, count = 6) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.FiberManualRecord,
                            title = "Выставление точки",
                            subtitle = "Уведомлять о новой точке и дате её сдачи",
                            isChecked = notifyConfig.notifyPoint,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(notifyPoint = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 3, count = 6) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.Alarm,
                            title = "Истекающие точки",
                            subtitle = "Напоминание за 2 дня до дедлайна сдачи",
                            isChecked = notifyConfig.notifyPointExpiring,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(notifyPointExpiring = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 4, count = 6) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.Verified,
                            title = "Итоговые оценки",
                            subtitle = "При выставлении оценки за четверть или год",
                            isChecked = notifyConfig.notifyFinal,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(notifyFinal = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 5, count = 6) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.Cake,
                            title = "Дни рождения одноклассников",
                            subtitle = "Уведомлять в день рождения учеников класса",
                            isChecked = notifyConfig.notifyBirthdays,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(notifyBirthdays = v) } }
                        )
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SettingsSectionHeader("Фильтр по баллам")
                    ExpressiveSegmentedCard(index = 0, count = 1, highlighted = highlightedSettingKey == "cfg_notify") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(5, 4, 3, 2).forEach { markVal ->
                                val selected = markVal in notifyConfig.notifyValues
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        viewModel.updateMarksNotifyConfig(context) { cfg ->
                                            val updated = if (selected) cfg.notifyValues - markVal else cfg.notifyValues + markVal
                                            cfg.copy(notifyValues = updated)
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = "$markVal",
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                    },
                                    shape = PillShape,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SettingsSectionHeader("Формат и расписание")
                    ExpressiveSegmentedCard(index = 0, count = 5) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.Subject,
                            title = "Детали работы и вес",
                            subtitle = "Показывать форму контроля, тему и вес оценки",
                            isChecked = notifyConfig.showDetails,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(showDetails = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 1, count = 5) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.TrendingUp,
                            title = "Сдвиг среднего балла",
                            subtitle = "Показывать изменение балла предмета (4.33 → 4.50)",
                            isChecked = notifyConfig.showGpaDelta,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(showGpaDelta = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 2, count = 5) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.NightsStay,
                            title = "Тихие часы (22:00 – 08:00)",
                            subtitle = "Не присылать уведомления ночью",
                            isChecked = notifyConfig.quietHours,
                            onCheckedChange = { v -> viewModel.updateMarksNotifyConfig(context) { it.copy(quietHours = v) } }
                        )
                    }
                    ExpressiveSegmentedCard(index = 3, count = 5) {
                        Text(
                            text = "Частота проверки ленты событий МЭШ",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        val intervals = remember {
                            listOf(1 to "1 м", 5 to "5 м", 15 to "15 м", 30 to "30 м")
                        }
                        val selectedInterval = intervals.find { it.first == notifyConfig.intervalMin } ?: intervals[1]
                        ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                            items = intervals,
                            selectedItem = selectedInterval,
                            onItemSelected = { opt ->
                                viewModel.updateMarksNotifyConfig(context) { it.copy(intervalMin = opt.first) }
                            },
                            label = { it.second },
                            showCheckmark = false,
                            scrollable = false
                        )
                    }
                    ExpressiveSegmentedCard(index = 4, count = 5) {
                        FilledTonalButton(
                            onClick = {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                                    !ru.mesh.expressive.util.MarksNotificationManager.hasNotificationPermission(context)
                                ) {
                                    notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    viewModel.sendTestMarksNotification(context)
                                    Toast.makeText(context, "Тестовое уведомление отправлено", Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = PillShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Notifications, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Отправить тестовое уведомление")
                        }
                    }
                }
            }
        }

        } // end NOTIFICATIONS

        if (selectedSettingsTab.first == "WIDGETS") {
            widgetsSettingsItems(
                context = context,
                sessionManager = viewModel.sessionManager
            )
        } // end WIDGETS

        if (selectedSettingsTab.first == "AI") {
            aiSettingsItems(
                config = aiConfig,
                gradualCdzInsert = aiGradualCdzInsert,
                onGradualCdzInsertChange = { enabled ->
                    aiGradualCdzInsert = enabled
                    viewModel.sessionManager.aiGradualCdzInsert = enabled
                },
                gradualCdzMinutes = aiGradualCdzMinutes,
                onGradualCdzMinutesChange = { minutes ->
                    aiGradualCdzMinutes = minutes
                    viewModel.sessionManager.aiGradualCdzMinutes = minutes
                },
                onAdd = {
                    aiEditingEndpoint = null
                    aiEditorVisible = true
                },
                onEdit = { endpoint ->
                    aiEditingEndpoint = endpoint
                    aiEditorVisible = true
                },
                onDelete = { aiDeletingEndpoint = it },
                onActivate = { endpoint ->
                    aiConfig = aiStore.setActive(endpoint.id)
                },
            )
        } // end AI

        if (selectedSettingsTab.first == "GENERAL") {
        // 6. Section: Синхронизация и обновления
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Обновления и синхронизация")
                ExpressiveSegmentedCard(index = 0, count = 2, highlighted = highlightedSettingKey == "cfg_updates") {
                    SettingsActionRow(
                        icon = Icons.Rounded.SystemUpdate,
                        title = if (isCheckingUpdate) "Проверка..." else "Проверить обновления",
                        subtitle = "Свежие сборки и релизы на GitHub",
                        accentIcon = true,
                        onClick = {
                            viewModel.checkForUpdatesManual { _, message ->
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
                ExpressiveSegmentedCard(index = 1, count = 2) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsIconBadge(icon = Icons.Rounded.Sync)
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Text("Период авто-обновления", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text("Оценки: 2 мин • Остальное: $autoRefreshMinutes мин", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        Surface(
                            shape = PillShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = "$autoRefreshMinutes мин",
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    FilledTonalButton(
                        onClick = { viewModel.refreshData() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = PillShape,
                        enabled = !isRefreshing
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isRefreshing) "Обновление..." else "Обновить данные сейчас")
                    }
                }
            }
        }

        // 7. Section: Помощь
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Помощь")
                ExpressiveSegmentedCard(index = 0, count = 1, highlighted = highlightedSettingKey == "cfg_notify") {
                    SettingsActionRow(
                        icon = Icons.Rounded.School,
                        title = "Обучение и подсказки",
                        subtitle = "Пройти интерактивный гид по приложению заново",
                        onClick = {
                            viewModel.restartOnboardingGuide()
                            viewModel.selectTab(ru.mesh.expressive.ui.viewmodel.MainTab.DASHBOARD)
                            Toast.makeText(context, "Интерактивный гид запущен", Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
        }

        // 8. Section: Система и о приложении
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Система")
                ExpressiveSegmentedCard(index = 0, count = 4, highlighted = highlightedSettingKey == "cfg_dock") {
                    SettingsToggleRow(
                        icon = Icons.Rounded.VpnLock,
                        title = "Обход VPN для МЭШ",
                        subtitle = "Прямые запросы. Может не сработать при TUN — лучше добавить в исключения VPN",
                        isChecked = bypassVpnForNetwork,
                        onCheckedChange = { viewModel.toggleBypassVpn(context, it) }
                    )
                }
                ExpressiveSegmentedCard(
                    index = 1,
                    count = 4,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.secondaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.BugReport,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Text(
                                    text = "Логи диагностики",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Ошибки сети и сессии (ФИО скрыто)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        FilledTonalButton(
                            onClick = {
                                val dump = ru.mesh.expressive.util.RegionDiagnosticsLog.dump(viewModel.sessionManager)
                                clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(dump))
                                Toast.makeText(context, "Логи скопированы (ФИО скрыто)", Toast.LENGTH_SHORT).show()
                            },
                            shape = PillShape
                        ) {
                            Text("Скопировать")
                        }
                    }
                }
                ExpressiveSegmentedCard(
                    index = 2,
                    count = 4,
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteSweep,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Text(
                                    text = "Сброс данных и сессии",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = "Очищает токен, профиль и кэш",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        OutlinedButton(
                            onClick = { showResetConfirmDialog = true },
                            shape = PillShape,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Text("Очистить")
                        }
                    }
                }
                ExpressiveSegmentedCard(
                    index = 3,
                    count = 4,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
                ) {
                    Text(
                        text = "Дневник МЭШ Expressive • v${ru.mesh.expressive.BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Material Design 3 Expressive • Open Source • Без трекеров и рекламы",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "semi vibecoded by gemini",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    )
                }
            }
        }
        } // end GENERAL bottom
    }
    } // end Column

    if (showClassInfoDialog) {
        ru.mesh.expressive.ui.components.StudentInfoSheet(
            profile = profile,
            sessionManager = viewModel.sessionManager,
            onDismiss = { showClassInfoDialog = false }
        )
    }

    pendingWallpaperUri?.let { uri ->
        WallpaperCropDialog(
            imageUri = uri,
            onDismiss = { pendingWallpaperUri = null },
            onCropped = { path ->
                pendingWallpaperUri = null
                if (themeReveal != null) {
                    themeReveal.reveal(null) { viewModel.setWallpaper(path) }
                } else {
                    viewModel.setWallpaper(path)
                }
            }
        )
    }

    if (showAppFontDialog) {
        ru.mesh.expressive.ui.components.FontPickerDialog(
            title = "Шрифт приложения",
            selectedFontId = appFontId,
            fontScale = appFontScale,
            fontWeightDelta = appFontWeightDelta,
            onSelect = { viewModel.setAppFontId(it) },
            onDismiss = { showAppFontDialog = false }
        )
    }

    if (showDockTabsDialog) {
        val currentRegion = ru.mesh.expressive.data.remote.RegionRegistry.currentRegion
        val campusCardOverride = ru.mesh.expressive.data.remote.RegionRegistry.campusCardOverride
        val allAvailableTabs = remember(currentRegion.rgn, isCollegeRegion, campusCardOverride) {
            MainTab.entries.filter {
                it != MainTab.AUTH && currentRegion.isDrawerTabSupported(it.name)
            }
        }
        DockTabsEditorDialog(
            currentTabs = dockTabs,
            allAvailableTabs = allAvailableTabs,
            tabLabel = { mainTabMeta(it).third },
            tabIcon = { mainTabMeta(it).first },
            onSave = { tabs ->
                viewModel.setDockTabs(tabs)
                showDockTabsDialog = false
            },
            onReset = {
                viewModel.resetDockTabs()
                showDockTabsDialog = false
            },
            onDismiss = { showDockTabsDialog = false }
        )
    }

    if (showDrawerVisibilityDialog) {
        val currentRegion = ru.mesh.expressive.data.remote.RegionRegistry.currentRegion
        val isGosuslugiProvider = currentRegion.isGosuslugiProvider
        val campusCardOverride = ru.mesh.expressive.data.remote.RegionRegistry.campusCardOverride
        val allDrawerTabs = remember(currentRegion.rgn, isGosuslugiProvider, isCollegeRegion, campusCardOverride) {
            buildAllDrawerTabs(
                isCollegeRegion = isCollegeRegion,
                isGosuslugiProvider = isGosuslugiProvider,
                includeMoskvenok = true,
                region = currentRegion
            )
        }
        DrawerVisibilityDialog(
            visibleTabs = drawerVisibleTabs,
            allDrawerTabs = allDrawerTabs,
            tabLabel = { mainTabMeta(it).third },
            tabIcon = { mainTabMeta(it).first },
            onToggleTab = { tab, visible ->
                viewModel.toggleDrawerTabVisibility(tab, visible)
            },
            onDismiss = { showDrawerVisibilityDialog = false },
            menuStyle = menuStyle,
            onSelectMenuStyle = { viewModel.setMenuStyle(it) }
        )
    }

    if (showTokenDialog) {
        val token = viewModel.currentAuthToken.orEmpty()
        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            icon = { Icon(Icons.Rounded.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) },
            title = { Text("Активный токен МЭШ", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("Используется для прямого доступа к API:", style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (token.length > 80) "${token.take(40)}...${token.takeLast(30)}" else token,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(token))
                        Toast.makeText(context, "Токен скопирован в буфер обмена", Toast.LENGTH_SHORT).show()
                        showTokenDialog = false
                    },
                    shape = PillShape
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Скопировать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTokenDialog = false }) {
                    Text("Закрыть")
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
        )
    }

    if (showResetConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showResetConfirmDialog = false },
            icon = { Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(32.dp)) },
            title = { Text("Сбросить данные?", fontWeight = FontWeight.Bold) },
            text = { Text("Вы выйдете из аккаунта, а локальные настройки и кэш будут полностью удалены.") },
            confirmButton = {
                Button(
                    onClick = {
                        showResetConfirmDialog = false
                        viewModel.clearCache()
                    },
                    shape = PillShape,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Да, сбросить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirmDialog = false }) {
                    Text("Отмена")
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
        )
    }

    if (showGpaTargetDialog) {
        GpaTargetScoreDialog(
            initialScore = gpaTargetScore,
            onConfirm = { newScore ->
                viewModel.setGpaTargetScore(newScore)
                showGpaTargetDialog = false
            },
            onDismiss = { showGpaTargetDialog = false }
        )
    }

    if (showCustomClubDialog) {
        CustomClubEditorDialog(
            existingClub = editingClub,
            onDismiss = {
                showCustomClubDialog = false
                editingClub = null
            },
            onSave = { club ->
                viewModel.saveCustomClub(club)
                showCustomClubDialog = false
                editingClub = null
            }
        )
    }

    if (showAvatarDialog) {
        AlertDialog(
            onDismissRequest = { if (!isAvatarLoading) showAvatarDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Face,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = "Аватар профиля",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val display = ProfileNameFormatter.resolve(profile)
                    Box(
                        modifier = Modifier
                            .size(110.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!profile.avatarUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = profile.avatarUrl,
                                contentDescription = "Аватар",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            when {
                                display.initials.isNotBlank() -> Text(
                                    text = display.initials,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                display.isError -> Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = display.name,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(48.dp)
                                )
                                else -> CircularProgressIndicator(
                                    modifier = Modifier.size(40.dp),
                                    strokeWidth = 3.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        if (isAvatarLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.5f)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    modifier = Modifier.size(36.dp),
                                    strokeWidth = 3.dp
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = display.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (display.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.privacyCategoryBlur(
                            category = PrivacyMaskCategory.NAME,
                            shape = RoundedCornerShape(8.dp),
                            blurRadius = 10.dp
                        )
                    )
                    Text(
                        text = if (profile.className.isNotBlank()) {
                            "${profile.className} класс"
                        } else if (ru.mesh.expressive.data.remote.RegionRegistry.currentRegion.isMoscowRegion) {
                            "Московская электронная школа"
                        } else {
                            ru.mesh.expressive.data.remote.RegionRegistry.currentRegion.shortName
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = if (profile.className.isNotBlank()) {
                            Modifier.privacyCategoryBlur(
                                category = PrivacyMaskCategory.SCHOOL,
                                shape = RoundedCornerShape(6.dp),
                                blurRadius = 8.dp
                            )
                        } else {
                            Modifier
                        }
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    Button(
                        onClick = { photoPicker.launch("image/*") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = PillShape,
                        enabled = !isAvatarLoading
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoCamera,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (profile.avatarUrl.isNullOrBlank()) "Загрузить фото" else "Сменить аватарку")
                    }

                    if (!profile.avatarUrl.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                isAvatarLoading = true
                                viewModel.deleteAvatar { ok, err ->
                                    isAvatarLoading = false
                                    android.widget.Toast.makeText(
                                        context,
                                        if (ok) "Аватар удалён" else (err ?: "Не удалось удалить аватар"),
                                        if (ok) android.widget.Toast.LENGTH_SHORT else android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = PillShape,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            enabled = !isAvatarLoading
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Удалить аватарку")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showAvatarDialog = false },
                    enabled = !isAvatarLoading
                ) {
                    Text("Закрыть")
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
        )
    }

    if (aiEditorVisible) {
        AiEndpointEditorDialog(
            existing = aiEditingEndpoint,
            onDismiss = { aiEditorVisible = false },
            onSave = { endpoint ->
                aiConfig = aiStore.upsert(endpoint)
                aiEditorVisible = false
            },
        )
    }

    aiDeletingEndpoint?.let { endpoint ->
        AiEndpointDeleteDialog(
            endpoint = endpoint,
            onDismiss = { aiDeletingEndpoint = null },
            onConfirm = {
                aiConfig = aiStore.delete(endpoint.id)
                aiDeletingEndpoint = null
            },
        )
    }
}

private fun openSferumInMax(context: android.content.Context) {
    val maxIntent = Intent(Intent.ACTION_VIEW, Uri.parse("max://max.ru/sferum_bot?startapp"))
    try {
        context.startActivity(maxIntent)
    } catch (_: Exception) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://web.max.ru/sferum_bot?startapp")))
        } catch (_: Exception) {
            Toast.makeText(context, "Не удалось открыть Сферум", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp)
    )
}

@Composable
internal fun ExpressiveSegmentedCard(
    index: Int,
    count: Int,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val cardShape = segmentedItemShape(index, count)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .cardBackdropBlur(cardShape)
            .searchHighlight(highlighted, cornerRadius = 18.dp),
        shape = cardShape,
        color = containerColor
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            ru.mesh.expressive.ui.components.LocalInsideBlurredContainer provides true
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content
            )
        }
    }
}

@Composable
private fun SettingsIconBadge(
    icon: ImageVector,
    accent: Boolean = false
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (accent) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHighest
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (accent) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun SnowSettingsCard(
    viewModel: MeshMainViewModel,
    index: Int,
    count: Int
) {
    val isSnowEnabled by viewModel.isSnowEnabled.collectAsState()
    val snowMode by viewModel.snowMode.collectAsState()
    val snowOverCards by viewModel.snowOverCards.collectAsState()
    val snowShape by viewModel.snowShape.collectAsState()
    val snowCustomCount by viewModel.snowCustomCount.collectAsState()
    val snowCustomSpeed by viewModel.snowCustomSpeed.collectAsState()
    val snowCustomWind by viewModel.snowCustomWind.collectAsState()
    val snowCustomSize by viewModel.snowCustomSize.collectAsState()

    ExpressiveSegmentedCard(index = index, count = count) {
        SettingsToggleRow(
            icon = if (snowShape == "RAIN") Icons.Rounded.WaterDrop else Icons.Rounded.AcUnit,
            title = "Снегопад и дождь",
            subtitle = "Атмосферный снег или дождь в оформлении интерфейса",
            isChecked = isSnowEnabled,
            accentIcon = true,
            onCheckedChange = { viewModel.toggleSnowEnabled(it) }
        )
        AnimatedVisibility(
            visible = isSnowEnabled,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val snowOptions = remember {
                    listOf(
                        "HEADER" to "Лёгкий в шапке",
                        "BACKGROUND" to "Снегопад на фоне",
                        "BLIZZARD" to "Метель на фоне",
                        "CUSTOM" to "Свой режим"
                    )
                }
                val selectedSnowOption = snowOptions.find { it.first == snowMode } ?: snowOptions.first()
                ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                    items = snowOptions,
                    selectedItem = selectedSnowOption,
                    onItemSelected = { viewModel.setSnowMode(it.first) },
                    label = { it.second },
                    showCheckmark = true,
                    scrollable = false,
                    vertical = true
                )
                val shapeOptions = remember {
                    listOf(
                        "CIRCLE" to "Кругляшок",
                        "SNOWFLAKE" to "Снежинка",
                        "RAIN" to "Дождь"
                    )
                }
                val selectedShapeOption = shapeOptions.find { it.first == snowShape } ?: shapeOptions.first()
                ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                    items = shapeOptions,
                    selectedItem = selectedShapeOption,
                    onItemSelected = { viewModel.setSnowShape(it.first) },
                    label = { it.second },
                    icon = {
                        when (it.first) {
                            "SNOWFLAKE" -> Icons.Rounded.AcUnit
                            "RAIN" -> Icons.Rounded.WaterDrop
                            else -> Icons.Rounded.Circle
                        }
                    },
                    showCheckmark = true,
                    scrollable = true
                )
                AnimatedVisibility(
                    visible = snowMode == "CUSTOM",
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SnowSliderRow(
                            title = "Количество",
                            valueText = "$snowCustomCount",
                            value = snowCustomCount.toFloat(),
                            valueRange = 10f..150f,
                            valueLabel = { "${it.roundToInt()}" },
                            onValueChange = { viewModel.setSnowCustomCount(it.roundToInt(), persist = false) },
                            onValueChangeFinished = { viewModel.persistSnowCustomSettings() }
                        )
                        SnowSliderRow(
                            title = "Скорость падения",
                            valueText = "${snowCustomSpeed.roundToInt()}",
                            value = snowCustomSpeed,
                            valueRange = 15f..180f,
                            valueLabel = { "${it.roundToInt()}" },
                            onValueChange = { viewModel.setSnowCustomSpeed(it, persist = false) },
                            onValueChangeFinished = { viewModel.persistSnowCustomSettings() }
                        )
                        SnowSliderRow(
                            title = "Ветер",
                            valueText = "${snowCustomWind.roundToInt()}",
                            value = snowCustomWind,
                            valueRange = -100f..100f,
                            valueLabel = { "${it.roundToInt()}" },
                            onValueChange = { viewModel.setSnowCustomWind(it, persist = false) },
                            onValueChangeFinished = { viewModel.persistSnowCustomSettings() }
                        )
                        SnowSliderRow(
                            title = "Размер частиц",
                            valueText = String.format(java.util.Locale.US, "%.1fx", snowCustomSize),
                            value = snowCustomSize,
                            valueRange = 0.5f..2.0f,
                            valueLabel = { String.format(java.util.Locale.US, "%.1fx", it) },
                            onValueChange = { viewModel.setSnowCustomSize((it * 10f).roundToInt() / 10f, persist = false) },
                            onValueChangeFinished = { viewModel.persistSnowCustomSettings() }
                        )
                    }
                }
                AnimatedVisibility(
                    visible = snowMode != "HEADER",
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    SettingsToggleRow(
                        icon = Icons.Rounded.Layers,
                        title = "Перекрывать карточки",
                        subtitle = "Деликатный полупрозрачный слой поверх интерфейса",
                        isChecked = snowOverCards,
                        onCheckedChange = { viewModel.toggleSnowOverCards(it) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SnowSliderRow(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueLabel: (Float) -> String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        ru.mesh.expressive.ui.components.M3ExpressiveSlider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            valueLabel = valueLabel
        )
    }
}

@Composable
internal fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isChecked: Boolean,
    accentIcon: Boolean = false,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onCheckedChange(!isChecked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            SettingsIconBadge(icon = icon, accent = accentIcon)
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        ru.mesh.expressive.ui.components.ExpressiveSwitch(
            checked = isChecked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
internal fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentIcon: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            SettingsIconBadge(icon = icon, accent = accentIcon)
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}

private fun segmentedItemShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 20.dp
    val inner = 6.dp
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

@Composable
private fun ExpressiveSegmentedToggleRow(
    index: Int,
    count: Int,
    icon: ImageVector,
    title: String,
    subtitle: String,
    isChecked: Boolean,
    accentIcon: Boolean = false
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = segmentedItemShape(index, count),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (accentIcon) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHighest
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (accentIcon) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(modifier = Modifier.width(10.dp))
            ru.mesh.expressive.ui.components.ExpressiveSwitch(checked = isChecked, onCheckedChange = {})
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview(showBackground = true, widthDp = 412, heightDp = 900)
@Composable
fun SettingsRedesignGreenMonetPreview() {
    val greenMonet = darkColorScheme(
        primary = Color(0xFF8CD6A4),
        onPrimary = Color(0xFF00391D),
        primaryContainer = Color(0xFF0A522D),
        onPrimaryContainer = Color(0xFFA7F3BF),
        secondary = Color(0xFFB5CCB9),
        onSecondary = Color(0xFF213527),
        secondaryContainer = Color(0xFF284D37),
        onSecondaryContainer = Color(0xFFC6EBD0),
        background = Color(0xFF111411),
        onBackground = Color(0xFFE1E3DF),
        surface = Color(0xFF111411),
        onSurface = Color(0xFFE1E3DF),
        surfaceVariant = Color(0xFF414942),
        onSurfaceVariant = Color(0xFFC1C9C0),
        surfaceContainerLowest = Color(0xFF0C0F0C),
        surfaceContainerLow = Color(0xFF191D19),
        surfaceContainer = Color(0xFF1D211D),
        surfaceContainerHigh = Color(0xFF272B27),
        surfaceContainerHighest = Color(0xFF323632)
    )
    MaterialTheme(colorScheme = greenMonet) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "Настройки",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "ИА",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Иван Алексеев",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "ГБОУ Школа № 315 • 8В",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Внешний вид",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 12.dp, bottom = 6.dp)
                    )
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = segmentedItemShape(0, 4),
                        color = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.DarkMode, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text("Тема оформления", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text("Системная, тёмная или светлая", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            val opts = listOf("SYS" to "Системная", "DARK" to "Тёмная", "LIGHT" to "Светлая")
                            ru.mesh.expressive.ui.components.M3ConnectedButtonGroup(
                                items = opts,
                                selectedItem = opts[1],
                                onItemSelected = {},
                                label = { it.second },
                                showCheckmark = true,
                                scrollable = false
                            )
                        }
                    }
                    ExpressiveSegmentedToggleRow(
                        index = 1, count = 4,
                        icon = Icons.Rounded.Palette,
                        title = "Monet Dynamic Color",
                        subtitle = "Цвета под обои устройства",
                        isChecked = true,
                        accentIcon = true
                    )
                    ExpressiveSegmentedToggleRow(
                        index = 2, count = 4,
                        icon = Icons.Rounded.Contrast,
                        title = "AMOLED чёрный",
                        subtitle = "Чистый чёрный фон (#000000)",
                        isChecked = false
                    )
                    ExpressiveSegmentedToggleRow(
                        index = 3, count = 4,
                        icon = Icons.Rounded.TouchApp,
                        title = "Пружинная физика",
                        subtitle = "Упругие переходы Material Expressive",
                        isChecked = true
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Учёба и уведомления",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 12.dp, bottom = 6.dp)
                    )
                    ExpressiveSegmentedToggleRow(
                        index = 0, count = 2,
                        icon = Icons.Rounded.NotificationsActive,
                        title = "Уведомления об оценках",
                        subtitle = "Мгновенный пуш о новых баллах",
                        isChecked = true,
                        accentIcon = true
                    )
                    ExpressiveSegmentedToggleRow(
                        index = 1, count = 2,
                        icon = Icons.Rounded.Calculate,
                        title = "Учитывать просроченные точки",
                        subtitle = "Строгий расчёт GPA по формуле МЭШ",
                        isChecked = true
                    )
                }
            }
        }
    }
}

@Composable
private fun GpaTargetScoreContent(
    gpaTargetScore: Float,
    onValueChange: (Float) -> Unit,
    onScoreClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 1400f),
        label = "gpa_chip_scale"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            SettingsIconBadge(icon = Icons.Rounded.Grade)
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = "Целевой средний балл",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        val (scoreMorphShape, scorePress) = ru.mesh.expressive.ui.components.rememberM3PressMorphShape(interactionSource, PillShape)
        Surface(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onScoreClick()
            },
            interactionSource = interactionSource,
            shape = scoreMorphShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.graphicsLayer {
                val s = scale * (1f - 0.025f * scorePress.value.coerceIn(0f, 1.15f))
                scaleX = s
                scaleY = s
            }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = String.format(java.util.Locale.US, "%.2f", gpaTargetScore),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Ввести вручную",
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
    ru.mesh.expressive.ui.components.M3ExpressiveSlider(
        value = gpaTargetScore,
        onValueChange = { onValueChange((it * 100).roundToInt() / 100f) },
        valueRange = 4.00f..5.00f,
        steps = 9,
        valueLabel = { String.format(java.util.Locale.US, "%.2f", it) }
    )
}

@Composable
private fun GpaTargetScoreDialog(
    initialScore: Float,
    onConfirm: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    val initialText = remember(initialScore) {
        String.format(java.util.Locale.US, "%.2f", initialScore)
    }
    var fieldValue by remember(initialScore) {
        mutableStateOf(
            TextFieldValue(
                text = initialText,
                selection = TextRange(0, initialText.length)
            )
        )
    }
    val focusRequester = remember { FocusRequester() }
    val isInspection = LocalInspectionMode.current

    LaunchedEffect(isInspection) {
        if (!isInspection) {
            kotlinx.coroutines.delay(100)
            runCatching { focusRequester.requestFocus() }
        }
    }

    val normalized = fieldValue.text.replace(',', '.').trim()
    val parsedScore = normalized.toFloatOrNull()
    val isValid = parsedScore != null && parsedScore in 2.00f..5.00f
    val showError = fieldValue.text.isNotEmpty() && !isValid

    val submit: () -> Unit = {
        if (isValid && parsedScore != null) {
            val rounded = ((parsedScore * 100f).roundToInt() / 100f).coerceIn(2.00f, 5.00f)
            onConfirm(rounded)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Grade,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = "Целевой средний балл",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Укажите точное значение от 2.00 до 5.00.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = fieldValue,
                    onValueChange = { incoming ->
                        val raw = incoming.text.replace(',', '.')
                        val dotCount = raw.count { it == '.' }
                        val afterDot = raw.substringAfter('.', "")
                        val isAllowed = raw.length <= 5 &&
                            dotCount <= 1 &&
                            raw.all { it.isDigit() || it == '.' } &&
                            (!raw.contains('.') || afterDot.length <= 2)
                        if (isAllowed) {
                            fieldValue = incoming.copy(text = raw)
                        }
                    },
                    label = { Text("Целевой балл") },
                    placeholder = { Text("4.65") },
                    singleLine = true,
                    isError = showError,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { submit() }
                    ),
                    trailingIcon = {
                        if (fieldValue.text.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    fieldValue = TextFieldValue("")
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Очистить"
                                )
                            }
                        }
                    },
                    supportingText = {
                        Text(
                            text = if (showError) {
                                "Допустимый диапазон: от 2.00 до 5.00"
                            } else {
                                "Слайдер идёт с шагом 0.10, здесь — любая точность"
                            }
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = submit,
                enabled = isValid,
                shape = PillShape
            ) {
                Text("Применить")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = PillShape
            ) {
                Text("Отмена")
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
    )
}

@Composable
fun CustomClubsSettingsSection(
    clubs: List<ru.mesh.expressive.data.model.CustomClubItem>,
    onAddClub: () -> Unit,
    onEditClub: (ru.mesh.expressive.data.model.CustomClubItem) -> Unit,
    onToggleClub: (String, Boolean) -> Unit,
    onDeleteClub: (String) -> Unit
) {
    val dayShortMap = remember {
        mapOf(1 to "ПН", 2 to "ВТ", 3 to "СР", 4 to "ЧТ", 5 to "ПТ", 6 to "СБ", 7 to "ВС")
    }
    val totalCards = clubs.size + 1
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SettingsSectionHeader("Мои кружки и секции")
        clubs.forEachIndexed { index, club ->
            val daysLabel = club.daysOfWeek.sorted().mapNotNull { dayShortMap[it] }.joinToString(", ")
            val timeLabel = if (club.endTime.isNotBlank()) "${club.startTime}–${club.endTime}" else club.startTime
            val roomPart = club.room.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
            ExpressiveSegmentedCard(index = index, count = totalCards) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onEditClub(club) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = club.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "$daysLabel • $timeLabel$roomPart",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ExpressiveSwitch(
                            checked = club.isEnabled,
                            onCheckedChange = { onToggleClub(club.id, it) }
                        )
                        IconButton(onClick = { onDeleteClub(club.id) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Удалить кружок",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
        ExpressiveSegmentedCard(index = clubs.size, count = totalCards) {
            FilledTonalButton(
                onClick = onAddClub,
                shape = PillShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Добавить кружок (после 16:50)")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomClubEditorDialog(
    existingClub: ru.mesh.expressive.data.model.CustomClubItem?,
    onDismiss: () -> Unit,
    onSave: (ru.mesh.expressive.data.model.CustomClubItem) -> Unit
) {
    var title by remember(existingClub) { mutableStateOf(existingClub?.title ?: "") }
    var selectedDays by remember(existingClub) { mutableStateOf(existingClub?.daysOfWeek ?: setOf(1, 3)) }
    var startTime by remember(existingClub) { mutableStateOf(existingClub?.startTime?.ifBlank { "16:50" } ?: "16:50") }
    var endTime by remember(existingClub) { mutableStateOf(existingClub?.endTime ?: "18:20") }
    var room by remember(existingClub) { mutableStateOf(existingClub?.room ?: "") }

    val dayOptions = remember {
        listOf(1 to "ПН", 2 to "ВТ", 3 to "СР", 4 to "ЧТ", 5 to "ПТ", 6 to "СБ", 7 to "ВС")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (existingClub == null) "Новый кружок" else "Редактировать кружок",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Название кружка") },
                    placeholder = { Text("Например: Робототехника") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Дни недели",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    dayOptions.forEach { (dow, label) ->
                        val checked = dow in selectedDays
                        FilterChip(
                            selected = checked,
                            onClick = {
                                selectedDays = if (checked) selectedDays - dow else selectedDays + dow
                            },
                            label = { Text(label, fontWeight = FontWeight.Bold) },
                            shape = PillShape
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = startTime,
                        onValueChange = { if (it.length <= 5) startTime = it },
                        label = { Text("Начало") },
                        placeholder = { Text("16:50") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = endTime,
                        onValueChange = { if (it.length <= 5) endTime = it },
                        label = { Text("Конец") },
                        placeholder = { Text("18:20") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedTextField(
                    value = room,
                    onValueChange = { room = it },
                    label = { Text("Кабинет / место (необяз.)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        ru.mesh.expressive.data.model.CustomClubItem(
                            id = existingClub?.id ?: java.util.UUID.randomUUID().toString(),
                            title = title.trim(),
                            daysOfWeek = selectedDays,
                            startTime = startTime.trim().ifBlank { "16:50" },
                            endTime = endTime.trim(),
                            room = room.trim(),
                            isEnabled = existingClub?.isEnabled ?: true
                        )
                    )
                },
                enabled = title.isNotBlank() && selectedDays.isNotEmpty(),
                shape = PillShape
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = PillShape) {
                Text("Отмена")
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
    )
}

@Preview(showBackground = true, widthDp = 412)
@Composable
private fun GpaTargetScoreCardPreview() {
    MeshExpressiveTheme(darkTheme = false, dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.padding(16.dp)) {
                ExpressiveSegmentedCard(index = 2, count = 3) {
                    GpaTargetScoreContent(
                        gpaTargetScore = 4.65f,
                        onValueChange = {},
                        onScoreClick = {}
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 412, heightDp = 420)
@Composable
private fun GpaTargetScoreDialogPreview() {
    MeshExpressiveTheme(darkTheme = false, dynamicColor = false) {
        GpaTargetScoreDialog(
            initialScore = 4.65f,
            onConfirm = {},
            onDismiss = {}
        )
    }
}
