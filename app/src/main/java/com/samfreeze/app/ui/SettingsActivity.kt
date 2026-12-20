package com.samfreeze.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.samfreeze.app.R
import com.samfreeze.app.SamFreezeApp
import com.samfreeze.app.data.CustomApkImportResult
import com.samfreeze.app.data.CustomApkOpResult
import com.samfreeze.app.data.CustomApkState
import com.samfreeze.app.data.OtaBlockResult
import com.samfreeze.app.data.OtaBlockStatus
import com.samfreeze.app.model.AppState
import com.samfreeze.app.root.ActiveBackend
import com.samfreeze.app.root.ExecutionMode
import com.samfreeze.app.root.ShizukuStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val REPO_URL = "https://github.com/PARKasd/SamFreeze"
private const val GITHUB_PROFILE_URL = "https://github.com/PARKasd"
private const val UAD_REPO_URL = "https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation"

// Shared layout constants so every card/row in Settings has identical
// margins, corner radius, and height — pure visual rhythm, no behavior here.
private val SettingsHorizontalMargin = 12.dp
private val SettingsCardCorner = 24.dp
private val SettingsRowMinHeight = 56.dp

/**
 * Settings now lives as a tab in MainScreen (same as Freeze / Quick Stop)
 * instead of its own Activity, so the bottom nav stays visible and the
 * user never has to "back out" of it — see MainActivity's MainTab.SETTINGS.
 */
@Composable
fun SettingsTabContent(viewModel: MainViewModel) {
    val context = LocalContext.current
    val app = context.applicationContext as SamFreezeApp
    val prefs = app.preferencesRepository
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsStateWithLifecycle()

    val theme by prefs.theme.collectAsStateWithLifecycle(initialValue = "system")
    val showPackageNames by prefs.showPackageNames.collectAsStateWithLifecycle(initialValue = true)
    val showRiskDots by prefs.showRiskDots.collectAsStateWithLifecycle(initialValue = true)
    val confirmBeforeFreeze by prefs.confirmBeforeFreeze.collectAsStateWithLifecycle(initialValue = false)
    val refreshOnResume by prefs.refreshOnResume.collectAsStateWithLifecycle(initialValue = true)
    val advancedUninstallEnabled by prefs.advancedUninstallEnabled.collectAsStateWithLifecycle(initialValue = false)
    val executionModePref by prefs.executionMode.collectAsStateWithLifecycle(initialValue = "auto")
    val executionMode = ExecutionMode.fromPref(executionModePref)
    val systemDark = isSystemInDarkTheme()

    var importStatus by remember { mutableStateOf<String?>(null) }
    var confirmUnfreezeAll by remember { mutableStateOf(false) }
    var showCreditsDialog by remember { mutableStateOf(false) }

    val customApkRepo = app.customApkRepository
    var customApkState by remember { mutableStateOf(CustomApkState()) }
    var customApkBusy by remember { mutableStateOf(false) }
    var customApkBusyInstalling by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(Unit) {
        customApkState = customApkRepo.loadCurrentState()
    }

    val apkPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                customApkBusy = true
                customApkBusyInstalling = null
                when (val res = customApkRepo.importApk(uri)) {
                    is CustomApkImportResult.Success -> {
                        customApkState = res.state
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.custom_apk_selected_toast, res.state.metadata?.label ?: ""),
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                    is CustomApkImportResult.InvalidFile -> {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.custom_apk_invalid_file, res.details),
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
                customApkBusy = false
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val frozen = viewModel.state.value.apps
                    .filter { it.state == AppState.FROZEN }
                    .map { it.packageName }
                    .toSet()
                val quickStop = prefs.quickStopList.first()
                val json = buildBackupJson(frozen, quickStop)
                val ok = try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) } != null
                    }
                } catch (t: Throwable) { false }
                android.widget.Toast.makeText(
                    context,
                    if (ok) context.getString(R.string.backup_saved, frozen.size, quickStop.size)
                    else context.getString(R.string.backup_write_failed),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val text = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }
                    if (text != null) {
                        val applied = applyBackupJson(text, viewModel, prefs)
                        importStatus = if (applied < 0) context.getString(R.string.import_failed)
                                       else context.getString(R.string.import_success, applied)
                    }
                } catch (t: Throwable) {
                    importStatus = context.getString(R.string.import_failed)
                }
            }
        }
    }

    CollapsingHeaderLayout(
        modifier = Modifier.fillMaxSize(),
        header = {
            // Slim Samsung-style title; hides while scrolling, returns on scroll-up.
            Text(
                stringResource(R.string.settings),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = SettingsHorizontalMargin + 16.dp, end = 28.dp, top = 6.dp, bottom = 0.dp)
            )
        }
    ) { headerState, headerHeight ->
        val listState = rememberLazyListState()
        SyncHeaderWithList(headerState, listState)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = headerHeight, bottom = FloatingBarClearance + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
        ) {

            item { SectionHeader(stringResource(R.string.appearance)) }
            item {
                SettingsGroup {
                    val effectiveDark = when (theme) { "dark" -> true; "light" -> false; else -> systemDark }
                    SamsungThemeSelector(
                        isDark = effectiveDark,
                        onSelect = { dark -> scope.launch { prefs.setTheme(if (dark) "dark" else "light") } },
                        lightLabel = stringResource(R.string.theme_light),
                        darkLabel = stringResource(R.string.theme_dark)
                    )
                    GroupDivider()
                    SwitchRow(
                        title = stringResource(R.string.match_device_theme),
                        checked = theme == "system",
                        onCheckedChange = { on ->
                            scope.launch { prefs.setTheme(if (on) "system" else if (systemDark) "dark" else "light") }
                        }
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.ota_block_section)) }
            item {
                val otaInfo = state.otaBlockInfo
                val otaChecked = otaInfo.status == OtaBlockStatus.BLOCKED
                val otaInstalled = otaInfo.status != OtaBlockStatus.NOT_INSTALLED
                val otaStatusText = when (otaInfo.status) {
                    OtaBlockStatus.BLOCKED -> stringResource(R.string.ota_block_status_blocked)
                    OtaBlockStatus.ACTIVE -> stringResource(R.string.ota_block_status_active)
                    OtaBlockStatus.PARTIAL -> stringResource(
                        R.string.ota_block_status_partial,
                        otaInfo.disabledPackages.joinToString(", ")
                    )
                    OtaBlockStatus.NOT_INSTALLED -> stringResource(R.string.ota_block_status_not_installed)
                }

                SettingsGroup {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.ota_block_switch_title)) },
                        supportingContent = { Text(otaStatusText) },
                        trailingContent = {
                            if (state.otaBlockBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            } else {
                                Switch(
                                    checked = otaChecked,
                                    enabled = otaInstalled && !state.otaBlockBusy,
                                    onCheckedChange = { shouldBlock ->
                                        viewModel.setOtaUpdateBlocked(shouldBlock) { result ->
                                            val msg = when (result) {
                                                is OtaBlockResult.Success -> {
                                                    if (shouldBlock) context.getString(R.string.ota_block_toast_blocked)
                                                    else context.getString(R.string.ota_block_toast_unblocked)
                                                }
                                                is OtaBlockResult.NoPrivilege -> context.getString(R.string.widget_no_access)
                                                is OtaBlockResult.NotInstalled -> context.getString(R.string.ota_block_status_not_installed)
                                                is OtaBlockResult.Failure -> {
                                                    if (result.details.isNotBlank()) {
                                                        context.getString(R.string.ota_block_toast_failed_detail, result.details)
                                                    } else {
                                                        context.getString(R.string.ota_block_toast_failed)
                                                    }
                                                }
                                            }
                                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                                        }
                                    }
                                )
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.defaultMinSize(minHeight = SettingsRowMinHeight)
                    )
                    GroupDivider()
                    Text(
                        text = stringResource(R.string.ota_block_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }


            item { SectionHeader(stringResource(R.string.custom_apk_section)) }
            item {
                val meta = customApkState.metadata
                val statusText = when {
                    customApkBusy && customApkBusyInstalling == true -> stringResource(R.string.custom_apk_status_installing)
                    customApkBusy && customApkBusyInstalling == false -> stringResource(R.string.custom_apk_status_uninstalling)
                    meta == null -> stringResource(R.string.custom_apk_status_none)
                    !customApkState.isFileAvailable -> stringResource(R.string.custom_apk_status_missing)
                    customApkState.isInstalled -> stringResource(R.string.custom_apk_status_installed)
                    else -> stringResource(R.string.custom_apk_status_not_installed)
                }

                SettingsGroup {
                    ListItem(
                        headlineContent = {
                            Text(meta?.label ?: stringResource(R.string.custom_apk_title))
                        },
                        supportingContent = {
                            Column {
                                Text(statusText)
                                if (meta != null) {
                                    val sizeLabel = formatApkSize(meta.sizeBytes)
                                    val versionSuffix = if (meta.versionName.isNotBlank()) " · v${meta.versionName}" else ""
                                    Text(
                                        text = "${meta.packageName}$versionSuffix ($sizeLabel)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        },
                        trailingContent = {
                            if (customApkBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            } else if (meta != null) {
                                Switch(
                                    checked = customApkState.isInstalled,
                                    enabled = !customApkBusy && (customApkState.isInstalled || customApkState.isFileAvailable),
                                    onCheckedChange = { shouldInstall ->
                                        scope.launch {
                                            customApkBusy = true
                                            customApkBusyInstalling = shouldInstall
                                            val msg = when (val res = customApkRepo.setInstalled(shouldInstall)) {
                                                is CustomApkOpResult.Success -> {
                                                    customApkState = res.state
                                                    viewModel.refresh()
                                                    if (res.installed) {
                                                        context.getString(R.string.custom_apk_toast_installed, meta.label)
                                                    } else {
                                                        context.getString(R.string.custom_apk_toast_uninstalled, meta.label)
                                                    }
                                                }
                                                is CustomApkOpResult.NoPrivilege -> {
                                                    customApkState = res.state
                                                    context.getString(R.string.widget_no_access)
                                                }
                                                is CustomApkOpResult.ProtectedPackage -> {
                                                    customApkState = res.state
                                                    context.getString(R.string.error_protected_uninstall)
                                                }
                                                is CustomApkOpResult.NoApkSelected -> {
                                                    context.getString(R.string.custom_apk_status_none)
                                                }
                                                is CustomApkOpResult.Failure -> {
                                                    customApkState = res.state
                                                    context.getString(R.string.custom_apk_toast_failed, res.details)
                                                }
                                            }
                                            customApkBusy = false
                                            customApkBusyInstalling = null
                                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                                        }
                                    }
                                )
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.defaultMinSize(minHeight = SettingsRowMinHeight)
                    )
                    GroupDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                apkPickerLauncher.launch(
                                    arrayOf(
                                        "application/vnd.android.package-archive",
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            },
                            enabled = !customApkBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                stringResource(
                                    if (meta == null) R.string.custom_apk_pick_button
                                    else R.string.custom_apk_change_button
                                )
                            )
                        }
                        if (meta != null) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        customApkState = customApkRepo.clearApk()
                                        android.widget.Toast.makeText(
                                            context,
                                            context.getString(R.string.custom_apk_cleared_toast),
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                enabled = !customApkBusy
                            ) {
                                Text(stringResource(R.string.custom_apk_clear_button))
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.custom_apk_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.app_display_and_behavior)) }
            item {
                SettingsGroup {
                    SwitchRow(
                        title = stringResource(R.string.show_package_names),
                        checked = showPackageNames,
                        onCheckedChange = { scope.launch { prefs.setShowPackageNames(it) } }
                    )
                    GroupDivider()
                    SwitchRow(
                        title = stringResource(R.string.show_risk_dots),
                        checked = showRiskDots,
                        onCheckedChange = { scope.launch { prefs.setShowRiskDots(it) } }
                    )
                    GroupDivider()
                    SwitchRow(
                        title = stringResource(R.string.confirm_before_freeze),
                        checked = confirmBeforeFreeze,
                        onCheckedChange = { scope.launch { prefs.setConfirmBeforeFreeze(it) } }
                    )
                    GroupDivider()
                    SwitchRow(
                        title = stringResource(R.string.refresh_on_resume),
                        checked = refreshOnResume,
                        onCheckedChange = { scope.launch { prefs.setRefreshOnResume(it) } }
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.backup_settings)) }
            item {
                SettingsGroup {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.backup_export)) },
                        supportingContent = { Text(stringResource(R.string.backup_export_desc)) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier
                            .defaultMinSize(minHeight = SettingsRowMinHeight)
                            .clickable {
                                if (state.isLoading || state.rootState != RootState.AVAILABLE) {
                                    android.widget.Toast.makeText(context, context.getString(R.string.backup_not_ready), android.widget.Toast.LENGTH_SHORT).show()
                                } else exportLauncher.launch("samfreeze-backup.json")
                            }
                    )
                    GroupDivider()
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.backup_import)) },
                        supportingContent = { Text(importStatus ?: stringResource(R.string.backup_import_desc)) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier
                            .defaultMinSize(minHeight = SettingsRowMinHeight)
                            .clickable {
                                if (state.isLoading || state.rootState != RootState.AVAILABLE) {
                                    android.widget.Toast.makeText(context, context.getString(R.string.backup_not_ready), android.widget.Toast.LENGTH_SHORT).show()
                                } else importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                            }
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.advanced_and_bulk)) }
            item {
                SettingsGroup {
                    SwitchRow(
                        title = stringResource(R.string.enable_uninstall_option),
                        checked = advancedUninstallEnabled,
                        onCheckedChange = { scope.launch { prefs.setAdvancedUninstallEnabled(it) } }
                    )
                    GroupDivider()
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Button(
                            onClick = { confirmUnfreezeAll = true },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Text(stringResource(R.string.unfreeze_all))
                        }
                    }
                }
            }

            item { SectionHeader(stringResource(R.string.credits)) }
            item {
                SettingsGroup {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.github_repo)) },
                        leadingContent = {
                            Icon(
                                painter = painterResource(R.drawable.ic_github),
                                contentDescription = null
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier
                            .defaultMinSize(minHeight = SettingsRowMinHeight)
                            .clickable {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)))
                            }
                    )
                    GroupDivider()
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.credits)) },
                        supportingContent = { Text(stringResource(R.string.credits_subtitle)) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier
                            .defaultMinSize(minHeight = SettingsRowMinHeight)
                            .clickable { showCreditsDialog = true }
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.execution_mode_section)) }
            item {
                SettingsGroup {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.execution_mode_title),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.execution_mode_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                ExecutionMode.AUTO to R.string.mode_auto,
                                ExecutionMode.ROOT to R.string.mode_root,
                                ExecutionMode.SHIZUKU to R.string.mode_shizuku
                            ).forEach { (mode, labelRes) ->
                                FilterChip(
                                    selected = executionMode == mode,
                                    onClick = { viewModel.setExecutionMode(mode) },
                                    label = { Text(stringResource(labelRes)) }
                                )
                            }
                        }
                    }
                    GroupDivider()
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.active_backend_status)) },
                        supportingContent = {
                            Text(
                                when (state.rootState) {
                                    RootState.CHECKING -> stringResource(R.string.checking_root)
                                    RootState.AVAILABLE -> when (state.activeBackend) {
                                        ActiveBackend.ROOT -> stringResource(R.string.backend_active_root)
                                        ActiveBackend.SHIZUKU -> stringResource(R.string.backend_active_shizuku)
                                        ActiveBackend.NONE -> stringResource(R.string.root_unavailable)
                                    }
                                    RootState.UNAVAILABLE -> stringResource(R.string.root_unavailable)
                                }
                            )
                        },
                        trailingContent = {
                            if (state.rootState == RootState.CHECKING) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.defaultMinSize(minHeight = SettingsRowMinHeight)
                    )
                    GroupDivider()
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.shizuku_status_title)) },
                        supportingContent = {
                            Text(
                                when (state.shizukuStatus) {
                                    ShizukuStatus.GRANTED -> stringResource(R.string.shizuku_status_granted)
                                    ShizukuStatus.PERMISSION_REQUIRED -> stringResource(R.string.shizuku_status_permission_required)
                                    ShizukuStatus.NOT_RUNNING -> stringResource(R.string.shizuku_status_not_running)
                                }
                            )
                        },
                        trailingContent = {
                            when (state.shizukuStatus) {
                                ShizukuStatus.PERMISSION_REQUIRED -> {
                                    FilledTonalButton(onClick = { viewModel.requestShizukuPermission() }) {
                                        Text(stringResource(R.string.shizuku_grant_short))
                                    }
                                }
                                ShizukuStatus.NOT_RUNNING -> {
                                    TextButton(onClick = { viewModel.checkRoot() }) {
                                        Text(stringResource(R.string.refresh))
                                    }
                                }
                                ShizukuStatus.GRANTED -> {
                                    TextButton(onClick = { viewModel.checkRoot() }) {
                                        Text(stringResource(R.string.refresh))
                                    }
                                }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.defaultMinSize(minHeight = SettingsRowMinHeight)
                    )
                }
            }

            item { Spacer(Modifier.height(20.dp)) }
            item {
                Text(
                    "Made with 🤍 by PARKasd",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 20.dp)
                )
            }
        }
    }

    if (confirmUnfreezeAll) {
        AlertDialog(
            onDismissRequest = { confirmUnfreezeAll = false },
            title = { Text(stringResource(R.string.unfreeze_all)) },
            text = { Text(stringResource(R.string.unfreeze_all_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmUnfreezeAll = false; viewModel.unfreezeAll() }) {
                    Text(stringResource(R.string.unfreeze_all))
                }
            },
            dismissButton = { TextButton(onClick = { confirmUnfreezeAll = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    if (showCreditsDialog) {
        Dialog(onDismissRequest = { showCreditsDialog = false }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    Text(
                        stringResource(R.string.credits_header),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(16.dp))

                    CreditEntry(
                        name = stringResource(R.string.credit_author_name),
                        role = stringResource(R.string.credit_author_role),
                        onClick = {
                            showCreditsDialog = false
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_PROFILE_URL)))
                        }
                    )
                    Spacer(Modifier.height(14.dp))
                    CreditEntry(
                        name = stringResource(R.string.credit_uad_name),
                        role = stringResource(R.string.credit_uad_role),
                        onClick = {
                            showCreditsDialog = false
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UAD_REPO_URL)))
                        }
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { showCreditsDialog = false }) { Text(stringResource(R.string.ok)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreditEntry(name: String, role: String, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        Text(role, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One UI-style rounded group container: a single rounded pill holding one or more related rows. */
@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsHorizontalMargin),
        shape = RoundedCornerShape(SettingsCardCorner),
        color = MaterialTheme.colorScheme.surface,
        content = { Column(content = content) }
    )
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.6.dp,
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
    )
}

@Composable
private fun SectionHeader(text: String) {
    // More space above than below: binds the caption to the card that
    // follows it, while clearly separating it from the section before.
    SectionCaption(
        text,
        modifier = Modifier.padding(start = SettingsHorizontalMargin + 16.dp, end = SettingsHorizontalMargin, top = 18.dp, bottom = 6.dp)
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String? = null, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { SamsungSwitch(checked = checked, onCheckedChange = onCheckedChange) },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.defaultMinSize(minHeight = SettingsRowMinHeight)
    )
}

private fun buildBackupJson(frozen: Set<String>, quickStop: Set<String>): String {
    val root = JSONObject()
    root.put("version", 2)
    root.put("frozenApps", JSONArray(frozen.sorted()))
    root.put("quickStopList", JSONArray(quickStop.sorted()))
    return root.toString(2)
}

/**
 * Restores a backup: merges the Quick Stop list (installed apps only) and
 * re-freezes backed-up apps that are installed but currently active.
 * Returns the number of restored items, or -1 if the file isn't a valid backup.
 */
private suspend fun applyBackupJson(
    text: String,
    viewModel: MainViewModel,
    prefs: com.samfreeze.app.data.PreferencesRepository
): Int {
    val root = JSONObject(text)
    val frozenArr = root.optJSONArray("frozenApps")
    val quickArr = root.optJSONArray("quickStopList")
    if (frozenArr == null && quickArr == null) return -1

    val installed = viewModel.state.value.apps.associateBy { it.packageName }

    fun toSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val out = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val pkg = arr.optString(i, "")
            if (pkg.isNotBlank() && pkg in installed) out.add(pkg)
        }
        return out
    }

    val quick = toSet(quickArr)
    if (quick.isNotEmpty()) prefs.setQuickStopList(prefs.quickStopList.first() + quick)

    val toFreeze = toSet(frozenArr).filter { installed[it]?.state != AppState.FROZEN }.toSet()
    if (toFreeze.isNotEmpty()) viewModel.freezeSet(toFreeze)

    return quick.size + toFreeze.size
}

private fun formatApkSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format("%.2f MB", mb)
}
