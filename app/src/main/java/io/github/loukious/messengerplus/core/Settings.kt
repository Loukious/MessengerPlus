package io.github.loukious.messengerplus.core

import android.content.SharedPreferences
import io.github.libxposed.api.XposedInterface

/**
 * Single source of truth for feature toggles.
 *
 * Storage is the framework's remote-preferences group [NAME] (Vector/LSPosed
 * daemon). The settings app writes it through the libxposed service library
 * (ui.MainActivity); hooks read the same group read-only inside Messenger via
 * [XposedInterface.getRemotePreferences].
 *
 * Patched into Messenger without a manager app (LSPatch's embedded mode), the
 * settings app can't reach that storage. Then hooks.InAppSettings writes it from
 * inside Messenger, or a file of Messenger's own ([useLocal]) if there is none.
 */
object Settings {
    private const val TAG = "MPlus.Settings"

    /** Preference group shared by the settings app and the hooks. */
    const val NAME = "mplus_settings"

    /** Ads in Instant Games. */
    const val ADS_GAMES = "ads.games"

    /** "People you may know" in the chat list. */
    const val PROMO_FRIEND_SUGGESTIONS = "promo.friendSuggestions"

    /** Promotions among Marketplace chats. */
    const val PROMO_MARKETPLACE = "promo.marketplace"

    /** The row above the chats: notes, stories and who is active. */
    const val HIDE_STATUS_ROW = "ui.hideStatusRow"

    /** The Instants pop-up and its toolbar button. */
    const val HIDE_INSTANTS = "ui.hideInstants"

    /** The floating "Ask Meta AI" button and the AI toolbar button. */
    const val HIDE_META_AI_BUTTON = "ui.hideMetaAiButton"

    const val HIDE_TAB_FRIENDS = "tabs.hideFriends"
    const val HIDE_TAB_STORIES = "tabs.hideStories"
    const val HIDE_TAB_NOTIFICATIONS = "tabs.hideNotifications"
    const val HIDE_TAB_META_AI = "tabs.hideMetaAi"

    /** Messenger's own chat heads instead of Android bubbles. */
    const val CHAT_HEADS = "chatHeads.enabled"

    /** The Stories and Instants buttons in the row of opened chat heads. */
    const val CHAT_HEADS_HIDE_STORIES = "chatHeads.hideStories"
    const val CHAT_HEADS_HIDE_INSTANTS = "chatHeads.hideInstants"

    /** A chat head you threw away stays away for a while; the time is read live. */
    const val CHAT_HEAD_COOLDOWN = "chatHeads.cooldown"
    const val CHAT_HEAD_COOLDOWN_MINUTES = "chatHeads.cooldownMinutes"
    const val DEFAULT_COOLDOWN_MINUTES = 15
    const val MOST_COOLDOWN_MINUTES = 24 * 60

    /** Links you open, copy or share lose Meta's redirect and click ids. */
    const val LINKS_CLEAN = "links.clean"

    /** Web pages open in the default browser instead of Messenger's own. */
    const val LINKS_EXTERNAL = "links.externalBrowser"

    /** Facebook shows the post a link leads to, not your feed. */
    const val LINKS_OPEN_POST = "links.openPost"

    /** What Messenger collects about you. Events include the ones from native code. */
    const val TRACK_EVENTS = "tracking.blockEvents"
    const val TRACK_CRASHES = "tracking.blockCrashReports"
    const val TRACK_TRACES = "tracking.blockTraces"
    const val TRACK_AD_ID = "tracking.hideAdId"
    const val TRACK_ATTRIBUTION = "tracking.blockAttribution"
    const val TRACK_STATISTICS = "tracking.blockStatistics"
    const val TRACK_GOOGLE = "tracking.blockGoogleLogs"

    /** What others learn about you. Each one stops a single kind of report. */
    const val HIDE_ONLINE = "privacy.hideOnline"

    /** One of [STATUS_IDLE] and [STATUS_OFFLINE]; read live, no restart needed. */
    const val STATUS_MODE = "privacy.statusMode"
    const val STATUS_IDLE = "IDLE"
    const val STATUS_OFFLINE = "OFFLINE"

    /** A time; changing it asks a running Messenger to send the status again. */
    const val STATUS_SEND_REQUEST = "privacy.statusSendRequest"

    const val HIDE_TYPING = "privacy.hideTyping"
    const val HIDE_SEEN = "privacy.hideSeen"

    /** Experimental: with [HIDE_SEEN], still marks encrypted chats as read for yourself. */
    const val READ_SILENTLY = "privacy.readSilently"

    const val HIDE_STORY_SEEN = "privacy.hideStorySeen"
    const val HIDE_INSTANT_SEEN = "privacy.hideInstantSeen"

    /** View-once photos and videos can be opened again; that you opened them isn't reported. */
    const val VIEW_ONCE_UNLIMITED = "chat.viewOnceUnlimited"

    /** "Save" in the menus of voice messages and stories. */
    const val SAVE_VOICE = "save.voice"
    const val SAVE_STORIES = "save.stories"

    /** Experimental: patches native code. */
    const val KEEP_UNSENT = "chat.keepUnsent"

    /** "Info" for photos, videos and voice messages. */
    const val MEDIA_INFO = "chat.mediaInfo"

    /** A time; asks Messenger to open its internal menu as soon as it is in front. */
    const val INTERNAL_MENU_REQUEST = "internal.openRequest"

    /** What you send keeps its quality. */
    const val SEND_VOICE_HQ = "send.voiceHq"
    const val SEND_PHOTOS_ORIGINAL = "send.photosOriginal"
    const val SEND_VIDEOS_ORIGINAL = "send.videosOriginal"

    /**
     * On from the start: what only removes ads and tracking, and what only adds
     * a menu entry. Off: what others notice, what has a downside (bigger files,
     * chats that stay unread), experiments, and hiding parts people may use.
     */
    private val ON_BY_DEFAULT = setOf(
        ADS_GAMES, PROMO_FRIEND_SUGGESTIONS, PROMO_MARKETPLACE,
        TRACK_EVENTS, TRACK_CRASHES, TRACK_TRACES, TRACK_AD_ID, TRACK_ATTRIBUTION, TRACK_STATISTICS, TRACK_GOOGLE,
        LINKS_CLEAN, LINKS_OPEN_POST, HIDE_META_AI_BUTTON, SAVE_VOICE, SAVE_STORIES, MEDIA_INFO,
    )

    fun defaultOf(key: String): Boolean = key in ON_BY_DEFAULT

    @Volatile private var prefs: SharedPreferences? = null

    /** Held here: preferences keep their listeners weakly. */
    private val savedListeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()

    /** Set when Messenger's own process may write the settings. */
    @Volatile private var writable: SharedPreferences? = null

    /** Call once in Messenger's process, before any hook reads a toggle. */
    fun init(module: XposedInterface) {
        prefs = runCatching { module.getRemotePreferences(NAME) }
            .onFailure { L.w(TAG, "getRemotePreferences($NAME) failed; using defaults", it) }
            .getOrNull()
        L.i(TAG, "toggle source: ${if (prefs != null) "remote preferences" else "defaults"}")
    }

    /** False when the framework has no shared storage at all. */
    val isShared: Boolean get() = prefs != null

    /** Without shared storage, settings live in a file of Messenger's own. Call after [init], if not [isShared]. */
    fun useLocal(local: SharedPreferences) {
        prefs = local
        writable = local
        L.i(TAG, "toggle source: Messenger's own storage")
    }

    /** The framework let this process write the shared storage. */
    fun allowWriting(shared: SharedPreferences) {
        writable = shared
    }

    /** For settings shown inside Messenger; null when only the settings app may write. */
    fun writable(): SharedPreferences? = writable

    /** Safe on hot paths and before [init]. */
    fun isOn(key: String): Boolean {
        val default = defaultOf(key)
        return prefs?.let { runCatching { it.getBoolean(key, default) }.getOrDefault(default) } ?: default
    }

    fun statusMode(): String = prefs
        ?.let { runCatching { it.getString(STATUS_MODE, STATUS_IDLE) }.getOrNull() } ?: STATUS_IDLE

    fun chatHeadCooldownMinutes(): Int = prefs?.let { cooldownMinutes(it) } ?: DEFAULT_COOLDOWN_MINUTES

    fun cooldownMinutes(from: SharedPreferences): Int =
        runCatching { from.getInt(CHAT_HEAD_COOLDOWN_MINUTES, DEFAULT_COOLDOWN_MINUTES) }.getOrDefault(DEFAULT_COOLDOWN_MINUTES)
            .coerceIn(1, MOST_COOLDOWN_MINUTES)

    fun statusSendRequest(): Long = prefs
        ?.let { runCatching { it.getLong(STATUS_SEND_REQUEST, 0) }.getOrNull() } ?: 0

    fun internalMenuRequest(): Long = prefs
        ?.let { runCatching { it.getLong(INTERNAL_MENU_REQUEST, 0) }.getOrNull() } ?: 0

    /** [onChange] may run on any thread. Call after [init]. */
    fun onSavedChanged(onChange: () -> Unit) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }
        synchronized(savedListeners) { savedListeners += listener }
        runCatching { prefs?.registerOnSharedPreferenceChangeListener(listener) }
            .onFailure { L.w(TAG, "can't observe remote preferences", it) }
    }
}
