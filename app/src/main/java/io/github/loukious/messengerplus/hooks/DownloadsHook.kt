package io.github.loukious.messengerplus.hooks

import android.content.DialogInterface
import android.net.Uri
import android.os.SystemClock
import android.view.MenuItem
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * Adds "Save" to the long-press menu of voice messages and to the menu of
 * stories. Fields are found by type: their names change with every release.
 */
object DownloadsHook : StartupHook {
    private const val TAG = "MPlus.Save"
    private const val KEY_MENU = "save.messageMenu"
    private const val KEY_AUDIO = "save.audioMessage"
    private const val KEY_FETCH = "save.fetchAudio"
    private const val KEY_STORY_CLICK = "save.storyMenuClick"
    private const val KEY_STORY_PAUSE = "save.storyPause"
    private const val KEY_STORY_RESUME = "save.storyResume"
    private const val KEY_STORY_MEDIA = "save.storyMedia"

    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"
    private const val CARD = "com.facebook.messaging.montage.model.MontageCard"
    private const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"
    private const val IMMUTABLE_LIST = "com.google.common.collect.ImmutableList"

    /** Outside the 0x7f range of Messenger's own ids. */
    private const val SAVE_ID = 0x4d500001
    private const val SAVE_AUDIO_TITLE = 0x4d500002
    private const val AUDIO_INFO_TITLE = 0x4d500004
    private const val DIALOG_ITEM = "com.facebook.messaging.dialog.MenuDialogItem"

    override val targets: List<HookTarget> = listOf(
        HookTarget(KEY_MENU) { bridge, loader ->
            // The result's constructor has the same text, so filter before loading.
            bridge.usersOf("menuItems")
                .filter { it.paramTypeNames.size == 2 && it.paramTypeNames[1] == "java.util.EnumMap" }
                .map { it.getMethodInstance(loader) }
        },
        HookTarget(KEY_AUDIO) { bridge, loader ->
            bridge.usersOf("[AudioMessage uri=").map { it.getMethodInstance(loader) }.filter { it.name == "toString" }
        },
        // Returns a local file for any voice message, downloading and decrypting as needed.
        HookTarget(KEY_FETCH) { bridge, loader ->
            bridge.usersOf("Audio file rejected by media validation").map { it.getMethodInstance(loader) }
                .filter { Modifier.isStatic(it.modifiers) && it.returnType == Uri::class.java && it.parameterCount == 3 }
        },
        HookTarget(KEY_STORY_CLICK) { bridge, loader ->
            bridge.usersOf("menu_item_download").map { it.getMethodInstance(loader) }
                .filter { it.parameterTypes.singleOrNull() == MenuItem::class.java }
        },
        // Messenger's own story dialogs pause the story through these listeners.
        HookTarget(KEY_STORY_PAUSE) { bridge, loader -> storyListener(bridge, loader, DialogInterface.OnShowListener::class.java) },
        HookTarget(KEY_STORY_RESUME) { bridge, loader -> storyListener(bridge, loader, DialogInterface.OnDismissListener::class.java) },
        HookTarget(KEY_STORY_MEDIA) { bridge, loader ->
            val media = bridge.usersOf("Either imageUri or videoUri must be non-empty")
                .map { it.declaredClassName }.distinct().single()
            bridge.findMethod { matcher { returnType = media; paramCount = 0 } }
                .map { it.getMethodInstance(loader) }
                .filter { !Modifier.isAbstract(it.modifiers) && storyConstructor(it.declaringClass) != null }
        },
    )

    private fun DexKitBridge.usersOf(text: String) =
        findMethod { matcher { addUsingString(text, StringMatchType.Equals) } }

    /** The [type] method of the listener that the story menu's click handler creates. */
    private fun storyListener(bridge: DexKitBridge, loader: ClassLoader, type: Class<*>): List<Method> {
        val contract = type.declaredMethods.single()
        return bridge.usersOf("menu_item_download")
            .flatMap { it.invokes }
            .filter { it.name == "<init>" && it.paramTypeNames.size == 2 && it.paramTypeNames[1] == "int" }
            .map { it.declaredClassName }.distinct()
            .mapNotNull { runCatching { Class.forName(it, false, loader) }.getOrNull() }
            .filter { type.isAssignableFrom(it) }
            .map { it.getDeclaredMethod(contract.name, *contract.parameterTypes) }
    }

    private fun storyConstructor(type: Class<*>) = type.declaredConstructors
        .firstOrNull { ctor -> ctor.parameterTypes.map { it.name } == listOf(SESSION, CARD) }

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        installMessageMenu(module, found)
        if (Settings.isOn(Settings.SAVE_STORIES)) {
            val media = found[KEY_STORY_MEDIA].orEmpty().firstOrNull()
            for (click in found[KEY_STORY_CLICK].orEmpty()) {
                runCatching {
                    installStories(
                        module, click, checkNotNull(media) { "no story media" },
                        found[KEY_STORY_PAUSE].orEmpty().singleOrNull(), found[KEY_STORY_RESUME].orEmpty().singleOrNull(),
                    )
                }
                    .onFailure { L.w(TAG, "stories can't be saved in this version", it) }
            }
        }
    }

    // ---- Message menu ----

    /** An entry of ours, with the made-up resource id that stands for its title. */
    private class Entry(val title: String, val titleId: Int, val action: (session: Any, source: Uri) -> Unit)

    private fun installMessageMenu(module: XposedInterface, found: Map<String, List<Method>>) {
        val audio = found[KEY_AUDIO].orEmpty().firstOrNull()?.declaringClass
        val fetch = found[KEY_FETCH].orEmpty().firstOrNull()
        val voice = mutableListOf<Entry>()
        if (Settings.isOn(Settings.SAVE_VOICE) || Settings.isOn(Settings.MEDIA_INFO)) {
            if (audio == null || fetch == null) L.w(TAG, "voice messages can't be read in this version")
            else {
                if (Settings.isOn(Settings.SAVE_VOICE)) voice += Entry("Save audio", SAVE_AUDIO_TITLE) { session, source ->
                    MediaSaver.save("voice message", MediaSaver.Want.VOICE) { listOf(fetchAudio(fetch, session, source)) }
                }
                if (Settings.isOn(Settings.MEDIA_INFO)) voice += Entry("Audio info", AUDIO_INFO_TITLE) { session, source ->
                    RestartPrompt.activity?.let { MediaInfo.show(it, "Audio info") { listOf(fetchAudio(fetch, session, source)) } }
                }
            }
        }
        if (voice.isEmpty()) return
        for (menu in found[KEY_MENU].orEmpty()) {
            val titled = runCatching { installTitle(module, checkNotNull(menu.declaringClass.classLoader), voice.associate { it.titleId to it.title }) }
                .onFailure { L.w(TAG, "entries under More keep Messenger's own title", it) }.isSuccess
            module.hookLogged(TAG, KEY_MENU, menu, VoiceMenu(checkNotNull(audio), voice, titled))
        }
    }

    private fun fetchAudio(fetch: Method, session: Any, source: Uri): Uri {
        fetch.isAccessible = true
        val (_, fetcherType, requestType) = fetch.parameterTypes
        val fetcher = fetcherType.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val request = requestType.getDeclaredConstructor(java.lang.Boolean.TYPE, Uri::class.java)
            .apply { isAccessible = true }.newInstance(false, source)
        return fetch.invoke(null, session, fetcher, request) as Uri
    }

    /**
     * The list behind "More" titles its entries by string resource only. Our
     * entries carry made-up resource ids, replaced with text here.
     */
    private fun installTitle(module: XposedInterface, loader: ClassLoader, titles: Map<Int, String>) {
        val constructor = Class.forName(DIALOG_ITEM, false, loader).declaredConstructors
            .single { it.parameterCount == 1 && it.parameterTypes[0].name != "android.os.Parcel" }
        val fields = constructor.parameterTypes[0].instanceFields()
        val text = fields.single { it.type == CharSequence::class.java }
        module.hook(constructor).intercept(DialogTitle(fields.filter { it.type == java.lang.Integer.TYPE }, text, titles))
    }

    private class DialogTitle(
        private val numbers: List<Field>,
        private val text: Field,
        private val titles: Map<Int, String>,
    ) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val builder = chain.args[0]
            numbers.firstOrNull { it.getInt(builder) in titles }?.let { title ->
                text.set(builder, titles[title.getInt(builder)])
                title.setInt(builder, 0)
            }
            return chain.proceed()
        }
    }

    private class VoiceMenu(
        private val audio: Class<*>,
        private val entries: List<Entry>,
        private val canSetTitle: Boolean,
    ) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val menu = chain.proceed() ?: return null
            val holder = chain.args[0] ?: return menu
            val message = audioMessage(holder) ?: return menu
            // Each one goes on top, so the last added comes first.
            for (entry in entries.reversed()) runCatching { add(menu, chain.thisObject, holder, message, entry) }
                .onFailure { L.w(TAG, "${entry.title} not added", it) }
            return menu
        }

        private fun add(menu: Any, factory: Any, holder: Any, message: Any, entry: Entry) {
            val target = MessageMenu(menu)
            // Messenger's own "Save video" entry, for its icon and style.
            val template = runCatching { MessageMenu.build(factory, holder, "SAVE_VIDEO") }.onFailure { L.w(TAG, "no save icon", it) }.getOrNull()
                ?: target.first() ?: return
            val item = copyOf(template)
            val session = checkNotNull(factory.fieldOfType(SESSION)) { "no session" }
            val source = audio.instanceFields().first { it.type == Uri::class.java }.get(message) as Uri

            item.javaClass.instanceFields().single { it.type == String::class.java }.set(item, entry.title)
            val listeners = item.javaClass.instanceFields().filter { it.type.isInterface }
            val listener = MessageMenu.clickListener(item)
            for (other in listeners) if (other != listener) other.set(item, null)
            var last = 0L
            listener.set(item, Proxy.newProxyInstance(listener.type.classLoader, arrayOf(listener.type)) { proxy, method, args ->
                when {
                    method.name == "equals" && method.parameterCount == 1 -> proxy === args[0]
                    method.name == "hashCode" && method.parameterCount == 0 -> System.identityHashCode(proxy)
                    method.name == "toString" && method.parameterCount == 0 -> "MessengerPlusSaveListener"
                    else -> {
                        // One tap can arrive through both click methods.
                        val now = SystemClock.elapsedRealtime()
                        if (method.parameterCount >= 5 && now - last > 1000) {
                            last = now
                            entry.action(session, source)
                        }
                        null
                    }
                }
            })
            target.add(TAG, item, entry.title, entry.titleId.takeIf { canSetTitle })
        }

        private fun audioMessage(holder: Any): Any? = holder.javaClass.methods
            .filter { it.parameterCount == 0 && it.returnType.isInterface && it.returnType.isAssignableFrom(audio) }
            .firstNotNullOfOrNull { getter ->
                getter.isAccessible = true
                runCatching { getter.invoke(holder) }.getOrNull()?.takeIf(audio::isInstance)
            }

    }

    // ---- Stories ----

    private fun installStories(module: XposedInterface, click: Method, media: Method, pause: Method?, resume: Method?) {
        val viewer = click.declaringClass.instanceFields().map { it.type }
            .first { type -> type.instanceFields().any { it.type.name == CARD } }
        val addItem = viewer.declaredMethods.single {
            val types = it.parameterTypes
            Modifier.isStatic(it.modifiers) && types.size == 5 && types[0].isEnum && types[1] == viewer &&
                types[3] == String::class.java && types[4] == java.lang.Integer.TYPE
        }
        val session = viewer.declaredMethods.first {
            Modifier.isStatic(it.modifiers) && it.returnType.name == SESSION && it.parameterTypes.singleOrNull() == viewer
        }
        listOf(addItem, session, media).forEach { it.isAccessible = true }
        module.hookLogged(TAG, "story menu", addItem, StoryMenu(addItem))
        module.hookLogged(TAG, KEY_STORY_CLICK, click, StoryClick(viewer, session, media, pause, resume))
    }

    /** Adds one more entry when Messenger puts the first one into a story's menu. */
    private class StoryMenu(private val addItem: Method) : Hooker {
        private var done = WeakReference<Any>(null)

        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val menu = chain.args[2]
            if (chain.args[4] == SAVE_ID || menu == null || done.get() === menu) return result
            done = WeakReference(menu)
            runCatching {
                val icon = addItem.parameterTypes[0].enumConstants?.first { (it as Enum<*>).name == "DOWNLOAD" }
                addItem.invoke(null, icon, chain.args[1], menu, "Save story", SAVE_ID)
            }.onFailure { L.w(TAG, "story menu left as it was", it) }
            return result
        }
    }

    private class StoryClick(
        private val viewer: Class<*>,
        private val session: Method,
        private val media: Method,
        private val pause: Method?,
        private val resume: Method?,
    ) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            if ((chain.args[0] as? MenuItem)?.itemId != SAVE_ID) return chain.proceed()
            runCatching {
                val listener = chain.thisObject
                val fragment = listener.javaClass.instanceFields().first { viewer.isAssignableFrom(it.type) }.get(listener)
                val card = checkNotNull(fragment.fieldOfType(CARD)) { "no story" }
                val story = storyConstructor(media.declaringClass)!!.apply { isAccessible = true }
                    .newInstance(session.invoke(null, fragment), card)
                val addresses = media.invoke(story)?.let { files ->
                    files.javaClass.instanceFields().filter { it.type == String::class.java }
                        .mapNotNull { it.get(files) as? String }
                }
                val files = bestFirst(addresses.orEmpty())
                val video = isVideo(card, files)
                val screen = RestartPrompt.activity
                when {
                    files.isEmpty() -> RestartPrompt.app?.let { MediaSaver.toast(it, "This story has no photo or video") }
                    screen == null -> {
                        val want = if (video) MediaSaver.Want.VIDEO else MediaSaver.Want.ANY
                        MediaSaver.save("story", want) { files.map(Uri::parse) }
                    }
                    else -> StoryMenuDialog.show(
                        screen, files.map(Uri::parse), video,
                        pause = { tell(pause, fragment, it) }, resume = { tell(resume, fragment, it) },
                    )
                }
            }.onFailure { L.w(TAG, "story not saved", it) }
            return null
        }

        /** Builds one of Messenger's listeners for this story and calls it. */
        private fun tell(listener: Method?, fragment: Any, dialog: DialogInterface) {
            if (listener == null) return
            runCatching {
                val constructor = listener.declaringClass.declaredConstructors.single { it.parameterCount == 2 }
                constructor.isAccessible = true
                listener.isAccessible = true
                listener.invoke(constructor.newInstance(fragment, 0), dialog)
            }.onFailure { L.w(TAG, "story not paused or resumed", it) }
        }
    }

    /** By the story's content type, an enum whose constant names are kept. */
    internal fun isVideo(card: Any, files: List<String>): Boolean =
        card.javaClass.instanceFields().filter { it.type.isEnum }.any { (it.get(card) as? Enum<*>)?.name == "VIDEO" } ||
            files.any(::looksLikeVideo)

    private fun looksLikeVideo(address: String) = ".mp4" in address.substringBefore('?').lowercase()

    /** Media addresses only, videos before pictures: a video also lists its preview image. */
    internal fun bestFirst(addresses: List<String>): List<String> = addresses
        .filter { it.startsWith("https://") || it.startsWith("http://") || it.startsWith("file://") || it.startsWith("content://") }
        .distinct()
        .sortedByDescending(::looksLikeVideo)

    // ---- Reflection ----
}
