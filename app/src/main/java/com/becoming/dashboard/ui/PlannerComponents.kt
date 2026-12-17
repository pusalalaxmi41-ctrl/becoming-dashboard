package com.becoming.dashboard.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import com.becoming.dashboard.data.local.*
import com.becoming.dashboard.domain.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.selection.toggleable
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val colors @Composable get() = MaterialTheme.colorScheme
internal val type @Composable get() = MaterialTheme.typography
internal val wideText @Composable get() = LocalDensity.current.fontScale > 1.3f
internal val gutters = PaddingValues(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 32.dp)

internal fun dateLabel(key: String, pattern: String = "EEEE, d MMMM") =
    LocalDate.parse(key).format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))

internal fun timerText(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}

internal fun Double.amount() = toString().removeSuffix(".0")

@Composable
internal fun PageTitle(title: String) {
    Text(title, Modifier.semantics { heading() }, style = type.headlineLarge)
}

@Composable
internal fun Hint(text: String) {
    Text(text, style = type.bodyMedium, color = colors.onSurfaceVariant)
}

@Composable
internal fun Section(label: String, action: String? = null, click: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).semantics { heading() }, style = type.titleLarge)
        if (action != null) TextButton(click) { Text(action) }
    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = colors.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun Primary(label: String, enabled: Boolean = true, icon: ImageVector? = null, click: () -> Unit) {
    Button(click, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled,
        shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(14.dp, 12.dp)) {
        if (icon != null) {
            Icon(icon, null)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun Line(label: String, icon: ImageVector, detail: String? = null, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = click)
        .heightIn(min = 56.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
            Icon(icon, null, tint = colors.primary, modifier = Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = type.titleMedium)
            detail?.let { Hint(it) }
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = colors.onSurfaceVariant)
    }
}

@Composable
internal fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
        .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 10.dp))
        Switch(checked, null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(title: String, dismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface, dragHandle = null) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = type.headlineMedium)
                IconButton(dismiss) { Icon(Icons.Outlined.Close, "Close") }
            }
            body()
        }
    }
}
