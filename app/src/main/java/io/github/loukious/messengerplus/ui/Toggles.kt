package io.github.loukious.messengerplus.ui

import io.github.loukious.messengerplus.R
import io.github.loukious.messengerplus.core.Settings

/** One switch. Keys and defaults are declared in core.Settings. */
data class ToggleSpec(
    val key: String,
    val title: String,
    val subtitle: String,
    val icon: Int,
)

/** Non-toggle controls rendered inside a section, below its switches. */
enum class SectionExtra {
    NONE,

    /** Launcher-icon switch; its value lives in PackageManager's component state. */
    LAUNCHER,

    /** Which status to show, and sending it right away. */
    STATUS,

    /** Opens Messenger's internal settings. */
    INTERNAL,

    /** How long a chat head stays away. */
    COOLDOWN,
}

/** Offered lengths in minutes; any other can be typed in. */
val COOLDOWN_CHOICES = listOf(5, 15, 30, 60, 180, 480)

/** Such as "45 minutes" or "1 hour 30 minutes". */
fun minutesText(minutes: Int): String {
    fun part(count: Int, unit: String) = if (count == 0) null else "$count $unit${if (count == 1) "" else "s"}"
    return listOfNotNull(part(minutes / 60, "hour"), part(minutes % 60, "minute")).joinToString(" ")
}

data class ToggleSection(
    val title: String,
    val icon: Int,
    val intro: String,
    val toggles: List<ToggleSpec>,
    val extra: SectionExtra = SectionExtra.NONE,
)

val TOGGLE_SECTIONS: List<ToggleSection> = listOf(
    ToggleSection(
        "Ads", R.drawable.ic_block,
        "Removes ads and promotions before Messenger shows them. Turn off a switch if a part of the app stops loading.",
        listOf(
            ToggleSpec(
                Settings.ADS_GAMES, "Block game ads",
                "Full-screen ads, banners and reward videos. You get the reward without watching",
                R.drawable.ic_gamepad,
            ),
            ToggleSpec(
                Settings.PROMO_FRIEND_SUGGESTIONS, "Hide friend suggestions",
                "People You May Know in your chat list. Friend requests still show",
                R.drawable.ic_group,
            ),
            ToggleSpec(
                Settings.PROMO_MARKETPLACE, "Hide Marketplace promotions",
                "Promo cards and banners among your Marketplace chats",
                R.drawable.ic_store,
            ),
        ),
    ),
    ToggleSection(
        "Tracking", R.drawable.ic_block,
        "Stop Messenger from collecting data about you and sending it to Meta or Google.",
        listOf(
            ToggleSpec(
                Settings.TRACK_EVENTS, "Block usage logs",
                "What you tap, open and how long it takes, including logs from native code",
                R.drawable.ic_feed,
            ),
            ToggleSpec(
                Settings.TRACK_CRASHES, "Block crash reports",
                "Crash and freeze details are not sent. Bug reports you send yourself still work",
                R.drawable.ic_bug,
            ),
            ToggleSpec(
                Settings.TRACK_TRACES, "Block performance traces",
                "Detailed recordings of what the app is doing never start",
                R.drawable.ic_hourglass,
            ),
            ToggleSpec(
                Settings.TRACK_AD_ID, "Hide advertising ID",
                "Messenger is told that you deleted it",
                R.drawable.ic_tag,
            ),
            ToggleSpec(
                Settings.TRACK_ATTRIBUTION, "Block ad attribution",
                "Matching your activity and installs with ads you saw",
                R.drawable.ic_store,
            ),
            ToggleSpec(
                Settings.TRACK_STATISTICS, "Block on-device statistics",
                "Background jobs that compute statistics from your data for Meta",
                R.drawable.ic_layers,
            ),
            ToggleSpec(
                Settings.TRACK_GOOGLE, "Block Google logs",
                "Firebase logs and measurements. Notifications aren't affected",
                R.drawable.ic_open_in_new,
            ),
        ),
    ),
    ToggleSection(
        "Privacy", R.drawable.ic_lock,
        "Stop Messenger from telling others what you're doing.",
        listOf(
            ToggleSpec(
                Settings.HIDE_ONLINE, "Hide online status",
                "Never appear active, but still see who is. Keep Active Status on in Messenger",
                R.drawable.ic_person,
            ),
            ToggleSpec(
                Settings.HIDE_TYPING, "Hide typing",
                "Others don't see when you're writing",
                R.drawable.ic_keyboard,
            ),
            ToggleSpec(
                Settings.HIDE_SEEN, "Hide seen",
                "Don't send read receipts. Chats you open can stay unread, and Mark as read stops working",
                R.drawable.ic_visibility_off,
            ),
            ToggleSpec(
                Settings.READ_SILENTLY, "Mark as read without seen (experimental)",
                "With Hide seen: encrypted chats still get marked as read for you, without telling the sender",
                R.drawable.ic_check,
            ),
            ToggleSpec(
                Settings.HIDE_STORY_SEEN, "Hide story views",
                "Watch stories without appearing in the viewer list. They stay marked as new",
                R.drawable.ic_stories,
            ),
            ToggleSpec(
                Settings.HIDE_INSTANT_SEEN, "Hide Instants views",
                "Open Instants without the sender seeing it. Reacting or replying still shows",
                R.drawable.ic_screenshot,
            ),
            ToggleSpec(
                Settings.VIEW_ONCE_UNLIMITED, "Reopen view-once photos",
                "Open view-once photos and videos as often as you like, while Facebook still has them. The sender isn't told that you opened them",
                R.drawable.ic_visibility_off,
            ),
        ),
        SectionExtra.STATUS,
    ),
    ToggleSection(
        "Links", R.drawable.ic_open_in_new,
        "What happens to links you open, send, copy or share.",
        listOf(
            ToggleSpec(
                Settings.LINKS_CLEAN, "Remove tracking from links",
                "Skips Facebook's redirect, removes ids such as fbclid, and replaces facebook.com/share links with the real address, also in your messages. Facebook's warning about unsafe links is skipped too",
                R.drawable.ic_visibility_off,
            ),
            ToggleSpec(
                Settings.LINKS_EXTERNAL, "Open links in your browser",
                "Uses your default browser instead of Messenger's. Facebook's own pages stay in Messenger, because they need your login",
                R.drawable.ic_open_in_new,
            ),
            ToggleSpec(
                Settings.LINKS_OPEN_POST, "Open posts, not the feed",
                "Links to Facebook posts show the post. Without this, Facebook may show your feed instead",
                R.drawable.ic_feed,
            ),
        ),
    ),
    ToggleSection(
        "Chat list", R.drawable.ic_feed,
        "Hide parts of the main screen you don't use.",
        listOf(
            ToggleSpec(
                Settings.HIDE_STATUS_ROW, "Hide status row",
                "The row above your chats with notes, stories and active friends",
                R.drawable.ic_visibility_off,
            ),
            ToggleSpec(
                Settings.HIDE_INSTANTS, "Hide Instants",
                "The photo pile that pops up in the corner, and its toolbar button. Your Instants settings don't change",
                R.drawable.ic_screenshot,
            ),
            ToggleSpec(
                Settings.HIDE_META_AI_BUTTON, "Hide Meta AI button",
                "The floating Ask Meta AI button on every screen, and the AI toolbar button",
                R.drawable.ic_sparkle,
            ),
        ),
    ),
    ToggleSection(
        "Tabs", R.drawable.ic_tabs,
        "Remove tabs from the bottom bar. Tabs your account doesn't have stay away, except Stories.",
        listOf(
            ToggleSpec(Settings.HIDE_TAB_FRIENDS, "Hide Friends tab", "Remove the friends list tab", R.drawable.ic_person),
            ToggleSpec(Settings.HIDE_TAB_STORIES, "Hide Stories tab", "When off, the tab is shown even if Facebook didn't give it to you", R.drawable.ic_stories),
            ToggleSpec(
                Settings.HIDE_TAB_NOTIFICATIONS, "Hide Notifications tab",
                "Remove the notifications tab. System notifications still arrive", R.drawable.ic_info,
            ),
            ToggleSpec(Settings.HIDE_TAB_META_AI, "Hide Meta AI tab", "Remove the AI tab", R.drawable.ic_sparkle),
        ),
    ),
    ToggleSection(
        "Chat heads", R.drawable.ic_layers,
        "Messenger needs the \"display over other apps\" permission, and chat heads turned on in its own settings.",
        listOf(
            ToggleSpec(
                Settings.CHAT_HEADS, "Classic chat heads",
                "Use Messenger's own floating chat heads instead of Android bubbles",
                R.drawable.ic_layers,
            ),
            ToggleSpec(
                Settings.CHAT_HEADS_HIDE_STORIES, "Hide Stories button",
                "The story button next to your opened chat heads",
                R.drawable.ic_stories,
            ),
            ToggleSpec(
                Settings.CHAT_HEADS_HIDE_INSTANTS, "Hide Instants button",
                "The Instants button next to your opened chat heads",
                R.drawable.ic_screenshot,
            ),
            ToggleSpec(
                Settings.CHAT_HEAD_COOLDOWN, "Cooldown after closing",
                "A chat head you drag away doesn't come back with the next message. You get a normal notification instead",
                R.drawable.ic_hourglass,
            ),
        ),
        SectionExtra.COOLDOWN,
    ),
    ToggleSection(
        "Messages", R.drawable.ic_history,
        "What happens to the messages in your chats.",
        listOf(
            ToggleSpec(
                Settings.KEEP_UNSENT, "Keep unsent messages (experimental)",
                "Messages others unsend stay in your chat, marked in red. May crash Messenger",
                R.drawable.ic_history,
            ),
        ),
    ),
    ToggleSection(
        "Send quality", R.drawable.ic_photo,
        "Send media without Messenger's compression. Files get bigger and use more data.",
        listOf(
            ToggleSpec(
                Settings.SEND_VOICE_HQ, "Raw voice messages",
                "Highest quality, with no noise removal or other processing. Can sound quieter",
                R.drawable.ic_mic,
            ),
            ToggleSpec(
                Settings.SEND_PHOTOS_ORIGINAL, "Original photos",
                "Sends the photo itself, up to 25 MB, without its location. Full quality only in encrypted chats: in others, Facebook keeps the resolution but compresses it. HEIC photos may not open for everyone",
                R.drawable.ic_photo,
            ),
            ToggleSpec(
                Settings.SEND_VIDEOS_ORIGINAL, "Original videos",
                "Sends unedited videos as they are, up to 100 MB, without their location. Full quality only in encrypted chats: in others, Facebook shrinks them after the upload",
                R.drawable.ic_videocam,
            ),
        ),
    ),
    ToggleSection(
        "Downloads and info", R.drawable.ic_download,
        "Saved files go to the MessengerPlus folder in Downloads. Needs Android 10 or newer.",
        listOf(
            ToggleSpec(
                Settings.SAVE_VOICE, "Save voice messages",
                "Adds Save audio when you long-press a voice message, usually under More",
                R.drawable.ic_download,
            ),
            ToggleSpec(
                Settings.SAVE_STORIES, "Save stories",
                "Adds Save story to the menu of a story: save it as a video, image or audio, or copy its link",
                R.drawable.ic_stories,
            ),
            ToggleSpec(
                Settings.MEDIA_INFO, "Media info",
                "Adds Info to the menu of full-screen photos and videos, and to voice messages: resolution, size, format, camera and more",
                R.drawable.ic_info,
            ),
        ),
    ),
    ToggleSection(
        "Internal menu", R.drawable.ic_terminal,
        "Messenger's hidden settings for Facebook staff. Wrong changes there can break Messenger; clearing its data resets them.",
        emptyList(),
        SectionExtra.INTERNAL,
    ),
    ToggleSection("Module", R.drawable.ic_apps, "Settings for this app itself.", emptyList(), SectionExtra.LAUNCHER),
)

val ALL_TOGGLES: List<ToggleSpec> = TOGGLE_SECTIONS.flatMap { it.toggles }
