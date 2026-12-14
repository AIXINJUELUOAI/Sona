@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.sona.music

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsSwitch(checked: Boolean, enabled: Boolean = true, change: ((Boolean) -> Unit)? = null) {
    Switch(checked, change, enabled = enabled, thumbContent = {
        Icon(if (checked) Icons.Rounded.Check else Icons.Rounded.Close, null, Modifier.size(SwitchDefaults.IconSize))
    })
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer),
            verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@Composable
internal fun SettingsRow(icon: ImageVector, title: String, description: String? = null, enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null, click: () -> Unit) {
    Surface(enabled = enabled, color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(4.dp), onClick = click) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            trailing?.invoke() ?: Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun SettingsToggle(icon: ImageVector, title: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        SettingsSwitch(checked, enabled = enabled)
    }
}

@RequiresApi(36)
@Composable
internal fun LivePlaybackNotificationToggle(settings: MusicSettings) {
    val context = LocalContext.current
    val manager = context.getSystemService(NotificationManager::class.java)
    val promotionSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        settings.updateLivePlaybackNotification(manager.canPostPromotedNotifications() && manager.areNotificationsEnabled())
    }
    val enable = {
        if (manager.canPostPromotedNotifications()) {
            settings.updateLivePlaybackNotification(true)
        } else {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            runCatching { promotionSettings.launch(intent) }.onFailure {
                Toast.makeText(context, "请在系统的 Sona 通知设置中开启实时通知", Toast.LENGTH_LONG).show()
            }
        }
        Unit
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enable()
        else Toast.makeText(context, "请允许 Sona 发送通知", Toast.LENGTH_SHORT).show()
    }
    SettingsToggle(Icons.Rounded.Notifications, "实时通知显示", settings.livePlaybackNotification) { checked ->
        if (!checked) settings.updateLivePlaybackNotification(false)
        else if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) enable()
        else notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
internal fun SettingsChoices(labels: List<String>, selected: Int, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        labels.forEachIndexed { index, label ->
            ToggleButton(checked = selected == index, onCheckedChange = { select(index) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    labels.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }) { Text(label, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** Shared settings sheets keep the heading fixed and let long options clear system insets. */
@Composable
internal fun SettingsSheet(title: String, dismiss: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.(() -> Unit) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                try { state.hide(); dismiss() }
                finally { closing = false }
            }
        }
    }
    val scheme = MaterialTheme.colorScheme
    val container = scheme.surfaceContainerLow
    // Capture the owning window's navigation inset before entering the sheet's Dialog.
    val navigationBottom = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
        .asPaddingValues().calculateBottomPadding()
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = state, containerColor = container,
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = scheme.surface.luminance() > .5f,
            isAppearanceLightNavigationBars = container.luminance() > .5f)) {
        SheetSystemBars(container)
        // Reserve the unconsumed bottom inset once, outside the scrolling viewport.
        Column(modifier.fillMaxWidth().padding(bottom = navigationBottom)
            .consumeWindowInsets(PaddingValues(bottom = navigationBottom)).padding(horizontal = 16.dp)) {
            Text(title, Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).scrollViewport()
                // Stretching a clipped viewport also deforms its mask beneath the draggable sheet.
                .verticalScroll(rememberScrollState(), overscrollEffect = null).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) { content(close) }
        }
    }
}

@Composable
internal fun SettingsChoiceSheet(title: String, choices: List<String>, selected: Int, dismiss: () -> Unit, change: (Int) -> Unit) {
    SettingsSheet(title, dismiss) { close ->
        SettingsOptions(choices, selected) { index -> change(index); close() }
    }
}

@Composable
internal fun SettingsOptions(choices: List<String>, selected: Int, change: (Int) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        choices.forEachIndexed { index, label ->
            val checked = selected == index
            SegmentedListItem(onClick = { change(index) },
                modifier = Modifier.heightIn(min = 64.dp).semantics { role = Role.RadioButton; this.selected = checked },
                shapes = ListItemDefaults.segmentedShapes(index, choices.size).copy(shape = segmentedOuterShape(index, choices.size)),
                colors = ListItemDefaults.segmentedColors(
                    containerColor = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface),
                trailingContent = { RadioButton(checked, onClick = null) }) {
                Text(label, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
