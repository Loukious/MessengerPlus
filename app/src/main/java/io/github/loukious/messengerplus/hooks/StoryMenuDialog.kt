package io.github.loukious.messengerplus.hooks

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import io.github.loukious.messengerplus.core.L

/** What to do with a story: shown after "Save story" is tapped. */
internal object StoryMenuDialog {
    private const val TAG = "MPlus.Save"

    internal enum class Choice(val title: String) {
        VIDEO("Save video"), PHOTO("Save photo"), PICTURE("Save as image"), SOUND("Save audio"),
        LINK("Copy link"), BROWSER("Open in browser"), OPEN("Open in another app"),
    }

    internal fun choices(video: Boolean, hasLink: Boolean): List<Choice> =
        (if (video) listOf(Choice.VIDEO, Choice.PICTURE, Choice.SOUND) else listOf(Choice.PHOTO)) +
            if (hasLink) listOf(Choice.LINK, Choice.BROWSER, Choice.OPEN) else emptyList()

    /** [files] is best first. [pause] and [resume] keep the story in place meanwhile. */
    fun show(
        activity: Activity,
        files: List<Uri>,
        video: Boolean,
        pause: (DialogInterface) -> Unit,
        resume: (DialogInterface) -> Unit,
    ) {
        val link = files.firstOrNull()?.takeIf { it.scheme == "https" || it.scheme == "http" }
        val choices = choices(video, link != null)
        val dialog = Dialogs.builder(activity)
            .setTitle("Download options")
            .setItems(choices.map { it.title }.toTypedArray()) { _, index ->
                runCatching { run(activity, choices[index], files, link, video) }.onFailure {
                    L.w(TAG, "${choices[index]} failed: ${it.javaClass.simpleName}")
                    MediaSaver.toast(activity.application, "That didn't work for this story")
                }
            }
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnShowListener(pause)
        dialog.setOnDismissListener(resume)
        Dialogs.show(activity, dialog)
    }

    private fun run(activity: Activity, choice: Choice, files: List<Uri>, link: Uri?, video: Boolean) {
        when (choice) {
            Choice.VIDEO -> MediaSaver.save("story", MediaSaver.Want.VIDEO) { files }
            Choice.PHOTO -> MediaSaver.save("story", MediaSaver.Want.ANY) { files }
            Choice.PICTURE -> MediaSaver.save("story", MediaSaver.Want.PICTURE_OF_VIDEO) { files }
            Choice.SOUND -> MediaSaver.save("story", MediaSaver.Want.SOUND_OF_VIDEO) { files }
            Choice.LINK -> {
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Story link", link.toString()))
                MediaSaver.toast(activity.application, "Link copied")
            }
            // Browsers only accept a link without a media type, players only one with it.
            Choice.BROWSER -> activity.startActivity(Intent(Intent.ACTION_VIEW, link).addCategory(Intent.CATEGORY_BROWSABLE))
            Choice.OPEN -> {
                val type = if (video) "video/*" else "image/*"
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(link, type)
                activity.startActivity(Intent.createChooser(view, null))
            }
        }
    }
}
