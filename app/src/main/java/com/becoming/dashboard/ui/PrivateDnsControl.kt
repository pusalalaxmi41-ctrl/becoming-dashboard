package com.becoming.dashboard.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.becoming.dashboard.platform.DnsGuardState
import com.becoming.dashboard.platform.PrivateDnsPolicy

@Composable
internal fun PrivateDnsControl(guarded: Boolean) {
    val context = LocalContext.current
    val policy = remember(context) { PrivateDnsPolicy(context) }
    var status by remember(policy) { mutableStateOf(policy.status()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, policy) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) status = policy.status()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Column {
        Text("Protect Private DNS", style = MaterialTheme.typography.titleMedium)
        Text(status.description)
        Switch(
            checked = status == DnsGuardState.PROTECTED,
            enabled = !guarded && (status == DnsGuardState.READY || status == DnsGuardState.PROTECTED),
            onCheckedChange = { status = policy.setProtected(it) }
        )
    }
}
