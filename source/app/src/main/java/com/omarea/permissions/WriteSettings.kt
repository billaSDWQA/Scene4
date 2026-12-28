package com.omarea.permissions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.PermissionChecker
import com.omarea.common.shell.KeepShellPublic

/**
 * System WRITE_SETTINGS permission helpers.
 *
 * Scene4 public method names are kept for compatibility. Scene5's Root-based
 * app-op grant is added as a separate method and is only called after Root
 * has already been confirmed.
 */
class WriteSettings {
    private fun checkPermission(context: Context, permission: String): Boolean =
        PermissionChecker.checkSelfPermission(context, permission) == PermissionChecker.PERMISSION_GRANTED

    fun checkPermission(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.System.canWrite(context)
            } else {
                true
            }
        } catch (ex: Exception) {
            false
        }
    }

    // Scene4 compatibility alias.
    fun getPermission(context: Context): Boolean = checkPermission(context)

    /**
     * Request WRITE_SETTINGS through the already-authorized Root shell.
     * The caller must invoke this off the main/UI thread.
     * Returns the post-grant permission state rather than assuming success.
     */
    fun setPermissionByRoot(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            KeepShellPublic.doCmdSync("appops set ${context.packageName} WRITE_SETTINGS allow")
        } else {
            KeepShellPublic.doCmdSync("pm grant ${context.packageName} android.permission.WRITE_SETTINGS")
        }
        return checkPermission(context)
    }

    fun requestPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Toast.makeText(
                    context,
                    "请为Scene授予“修改系统设置”权限，以确保“场景模式”功能能正常运行！",
                    Toast.LENGTH_LONG
                ).show()
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                val uri = Uri.fromParts("package", context.packageName, null)
                intent.data = uri
                context.startActivity(intent)
            } catch (ex: Exception) {
            }
        } else {
            KeepShellPublic.doCmdSync("pm grant ${context.packageName} android.permission.WRITE_SETTINGS")
        }
    }

    // Scene4 compatibility alias.
    fun setPermission(context: Context) = requestPermission(context)
}
