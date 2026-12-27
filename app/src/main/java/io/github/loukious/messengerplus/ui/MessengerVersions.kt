package io.github.loukious.messengerplus.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat

/** Compatibility classification of the installed Messenger app. */
enum class MessengerVersionStatus { TESTED, NEWER, OLDER, NOT_INSTALLED, UNKNOWN }

data class InstalledMessengerVersion(
    val versionName: String?,
    val versionCode: Long?,
    val major: Int?,
    val status: MessengerVersionStatus,
    val packageName: String = MessengerVersions.MESSENGER_PACKAGE,
)

/** Tested Messenger versions and local version detection for the settings UI. */
object MessengerVersions {
    const val MESSENGER_PACKAGE = "com.facebook.orca"

    /** Builds checked on a device, newest first. */
    val TESTED: List<String> = listOf("591.1.0.72.94")

    /** The Messenger to show and open: the first of [candidates] that is installed. */
    fun detect(context: Context, scope: List<String> = emptyList()): InstalledMessengerVersion {
        val linked = runCatching {
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("fb-messenger://threads")), 0)
                .mapNotNull { it.activityInfo?.packageName }
        }.getOrDefault(emptyList())
        return candidates(scope, linked, context.packageName).firstNotNullOfOrNull { name ->
            runCatching {
                val info = context.packageManager.getPackageInfo(name, 0)
                classify(info.versionName, PackageInfoCompat.getLongVersionCode(info)).copy(packageName = name)
            }.getOrNull()
        } ?: InstalledMessengerVersion(null, null, null, MessengerVersionStatus.NOT_INSTALLED)
    }

    /**
     * Messenger itself if the module is enabled for it, then clones it is enabled
     * for, then whatever is installed. [linked] apps open Messenger's links.
     */
    internal fun candidates(scope: List<String>, linked: List<String>, own: String): List<String> =
        (scope.filter { it == MESSENGER_PACKAGE } + scope + MESSENGER_PACKAGE + linked)
            .filter { it.isNotBlank() && it != own && it !in OTHER_APPS }.distinct()

    /** Facebook's apps that can be in the scope or handle the same links. */
    private val OTHER_APPS = setOf("com.facebook.katana", "com.facebook.lite", "com.facebook.mlite", "com.instagram.android")

    internal fun classify(versionName: String?, versionCode: Long? = null): InstalledMessengerVersion {
        val name = versionName?.trim()?.takeIf { it.isNotEmpty() }
        val major = parseMajor(name)
        val status = when {
            major == null -> MessengerVersionStatus.UNKNOWN
            // Hooks are found structurally, so builds of one major behave alike.
            TESTED.any { parseMajor(it) == major } -> MessengerVersionStatus.TESTED
            major > parseMajor(TESTED.first())!! -> MessengerVersionStatus.NEWER
            else -> MessengerVersionStatus.OLDER
        }
        return InstalledMessengerVersion(name, versionCode, major, status)
    }

    internal fun parseMajor(versionName: String?): Int? =
        versionName?.trim()?.substringBefore('.')?.toIntOrNull()?.takeIf { it > 0 }
}
