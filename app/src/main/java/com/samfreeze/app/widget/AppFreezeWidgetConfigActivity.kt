package com.samfreeze.app.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.samfreeze.app.R
import com.samfreeze.app.SamFreezeApp
import com.samfreeze.app.model.AppFilter
import com.samfreeze.app.model.AppInfo
import com.samfreeze.app.model.AppState
import com.samfreeze.app.ui.theme.ActiveGreen
import com.samfreeze.app.ui.theme.ActiveGreenDark
import com.samfreeze.app.ui.theme.AppTheme
import com.samfreeze.app.ui.theme.FrozenBlue
import com.samfreeze.app.ui.theme.FrozenBlueDark
import com.samfreeze.app.ui.theme.SamFreezeTheme
import com.samfreeze.app.ui.theme.rememberAppTheme

/**
 * Configuration activity shown when adding or reconfiguring an
 * [AppFreezeWidgetProvider] home-screen widget. Lets the user search and
 * filter installed (non-protected) apps and pick one to bind to this widget.
 */
class AppFreezeWidgetConfigActivity : ComponentActivity() {

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Default to CANCELED so backing out doesn't leave an unconfigured widget behind.
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val app = application as SamFreezeApp
        val currentPackage = WidgetPreferences.getPackageName(this, appWidgetId)

        setContent {
            val appTheme = rememberAppTheme(app.preferencesRepository)
            SamFreezeTheme(appTheme = appTheme) {
                WidgetAppPickerScreen(
                    app = app,
                    appTheme = appTheme,
                    currentPackage = currentPackage,
                    onCancel = { finish() },
                    onSelectApp = { selected ->
                        WidgetPreferences.saveWidget(
                            context = this,
                            appWidgetId = appWidgetId,
                            packageName = selected.packageName,
                            appLabel = selected.label
                        )
                        val manager = AppWidgetManager.getInstance(this)
                        AppFreezeWidgetProvider.updateWidget(this, manager, appWidgetId)

                        val resultValue = Intent().putExtra(
                            AppWidgetManager.EXTRA_APPWIDGET_ID,
                            appWidgetId
                        )
                        setResult(RESULT_OK, resultValue)
                        finish()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetAppPickerScreen(
    app: SamFreezeApp,
    appTheme: AppTheme,
    currentPackage: String?,
    onCancel: () -> Unit,
    onSelectApp: (AppInfo) -> Unit
) {
    var apps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(AppFilter.USER) }

    LaunchedEffect(Unit) {
        apps = app.packageRepository.loadInstalledApps()
        isLoading = false
    }

    val filteredApps = remember(apps, query, filter) {
        val trimmed = query.trim().lowercase()
        apps.filter { info ->
            val matchesFilter = when (filter) {
                AppFilter.USER -> !info.isSystemApp
                AppFilter.SYSTEM -> info.isSystemApp
                AppFilter.FROZEN -> info.isFrozen
                AppFilter.ALL -> true
            }
            val matchesQuery = trimmed.isEmpty() ||
                info.label.lowercase().contains(trimmed) ||
                info.packageName.lowercase().contains(trimmed)
            matchesFilter && matchesQuery
        }
    }

    val useDark = when (appTheme) {
        AppTheme.SYSTEM -> isSystemInDarkTheme()
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.widget_select_app_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.cancel)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Clear,
                                contentDescription = stringResource(R.string.cancel)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp)
            )

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val filters = listOf(
                    AppFilter.USER to R.string.filter_user,
                    AppFilter.FROZEN to R.string.filter_frozen,
                    AppFilter.SYSTEM to R.string.filter_system,
                    AppFilter.ALL to R.string.filter_all
                )
                items(filters) { (itemFilter, labelRes) ->
                    FilterChip(
                        selected = filter == itemFilter,
                        onClick = { filter = itemFilter },
                        label = { Text(stringResource(labelRes)) }
                    )
                }
            }

            if (isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.loading_apps),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (filteredApps.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (query.isNotBlank()) {
                            stringResource(R.string.no_results_for, query)
                        } else {
                            stringResource(R.string.no_apps_found)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredApps, key = { it.packageName }) { appInfo ->
                        WidgetAppPickerRow(
                            app = app,
                            appInfo = appInfo,
                            isCurrentSelection = appInfo.packageName == currentPackage,
                            useDark = useDark,
                            onClick = { onSelectApp(appInfo) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetAppPickerRow(
    app: SamFreezeApp,
    appInfo: AppInfo,
    isCurrentSelection: Boolean,
    useDark: Boolean,
    onClick: () -> Unit
) {
    var iconDrawable by remember(appInfo.packageName) { mutableStateOf<Drawable?>(null) }

    LaunchedEffect(appInfo.packageName) {
        iconDrawable = app.packageRepository.loadIcon(appInfo.packageName)
    }

    val statusColor = when (appInfo.state) {
        AppState.FROZEN -> if (useDark) FrozenBlueDark else FrozenBlue
        AppState.ACTIVE -> if (useDark) ActiveGreenDark else ActiveGreen
        AppState.UNKNOWN -> MaterialTheme.colorScheme.outline
    }

    val statusLabel = when (appInfo.state) {
        AppState.FROZEN -> stringResource(R.string.frozen)
        AppState.ACTIVE -> stringResource(R.string.active)
        AppState.UNKNOWN -> stringResource(R.string.unknown_state)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = if (isCurrentSelection) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surface
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(42.dp),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = remember(iconDrawable) {
                    iconDrawable?.toBitmap(width = 96, height = 96)?.asImageBitmap()
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = appInfo.label,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = appInfo.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = appInfo.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = statusColor.copy(alpha = 0.16f)
            ) {
                Text(
                    text = statusLabel,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
        }
    }
}
