package com.becoming.dashboard.platform

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.UserManager

class ShieldDeviceAdmin : DeviceAdminReceiver()

internal enum class DnsGuardState(val description: String) {
    UNSUPPORTED("Protecting Private DNS settings requires Android 10 or later."),
    PERSONAL("Only a fully managed phone with Becoming as device owner can lock this setting."),
    NEEDS_PROVIDER("Select a Private DNS provider hostname in Android settings first."),
    READY("Your configured Private DNS provider can be protected."),
    PROTECTED("Becoming prevents changes to Private DNS in Android settings."),
    UNAVAILABLE("Android could not verify the Private DNS policy.")
}

internal class PrivateDnsPolicy(private val context: Context) {
    private val admin = ComponentName(context, ShieldDeviceAdmin::class.java)
    private val manager = context.getSystemService(DevicePolicyManager::class.java)

    fun status(): DnsGuardState {
        if (Build.VERSION.SDK_INT < 29) return DnsGuardState.UNSUPPORTED
        val dpm = manager ?: return DnsGuardState.UNAVAILABLE
        return try {
            if (!dpm.isDeviceOwnerApp(context.packageName)) return DnsGuardState.PERSONAL
            val restrictions = if (Build.VERSION.SDK_INT >= 34 && context.applicationInfo.targetSdkVersion >= 34) {
                dpm.userRestrictionsGlobally
            } else {
                dpm.getUserRestrictions(admin)
            }
            when {
                restrictions.getBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS) -> DnsGuardState.PROTECTED
                dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME -> DnsGuardState.READY
                else -> DnsGuardState.NEEDS_PROVIDER
            }
        } catch (_: RuntimeException) {
            DnsGuardState.UNAVAILABLE
        }
    }

    fun setProtected(enabled: Boolean): DnsGuardState {
        val before = status()
        if (Build.VERSION.SDK_INT < 29) return before
        val dpm = manager ?: return DnsGuardState.UNAVAILABLE
        return try {
            if (enabled && before == DnsGuardState.READY) {
                if (Build.VERSION.SDK_INT >= 34 && context.applicationInfo.targetSdkVersion >= 34) {
                    dpm.addUserRestrictionGlobally(UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                } else {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                }
            } else if (!enabled && before == DnsGuardState.PROTECTED) {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
            }
            status()
        } catch (_: RuntimeException) {
            DnsGuardState.UNAVAILABLE
        }
    }
}
