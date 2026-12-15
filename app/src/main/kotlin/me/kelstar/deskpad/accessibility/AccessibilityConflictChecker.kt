package me.kelstar.deskpad.accessibility

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import me.kelstar.deskpad.BuildConfig

/**
 * Detects third-party enabled Accessibility Services declaring CAPABILITY_CAN_PERFORM_GESTURES.
 *
 * On modern Android, enabling any such service activates AccessibilityInputFilter (MotionEventInjector),
 * which cancels ongoing touchscreen gestures on Display 0 whenever a UHID mouse moves on an external display.
 */
object AccessibilityConflictChecker {

    fun findConflictingServices(context: Context): List<String> {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return emptyList()
        val pm = context.packageManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?: return emptyList()

        return enabled
            .filter { info ->
                val svcPkg = info.resolveInfo?.serviceInfo?.packageName
                val hasGestures =
                    (info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
                hasGestures && svcPkg != BuildConfig.APPLICATION_ID
            }
            .map { info ->
                info.resolveInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                    ?: info.resolveInfo?.serviceInfo?.packageName
                    ?: info.id
            }
            .distinct()
    }
}
