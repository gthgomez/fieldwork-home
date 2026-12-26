package app.lawnchair.layout

import android.os.Build
import android.os.Process
import android.os.UserManager

/**
 * This editor supports only the unlocked system user's own activities. Managed, private and
 * secondary users cannot be user zero. The public managed-profile API starts at Android 11.
 * Never substitute another profile if the system cannot currently resolve our serial.
 */
internal fun UserManager.unlockedPersonalSerial(): Long? {
    if (!isSystemUser || !isUserUnlocked) return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isManagedProfile) return null
    return getSerialNumberForUser(Process.myUserHandle()).takeIf { it >= 0 }
}
