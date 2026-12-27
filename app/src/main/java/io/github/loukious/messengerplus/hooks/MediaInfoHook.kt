package io.github.loukious.messengerplus.hooks

import android.content.Context
import android.net.Uri
import android.view.Menu
import android.widget.PopupMenu
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.Settings
import org.luckypray.dexkit.query.enums.StringMatchType
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Adds "Info" to the menu of the full-screen photo and video viewer. Messenger's
 * own version of it is gone from the app, so the details come from [MediaInfo].
 * Voice messages get theirs in [DownloadsHook].
 */
object MediaInfoHook : StartupHook {
    private const val TAG = "MPlus.Info"
    private const val KEY_ADD = "info.viewerMenuItem"
    private const val KEY_CLICK = "info.viewerMenuClick"
    private const val KEY_COPY = "info.copyToFile"

    private const val VIEWER = "com.facebook.messaging.media.viewer.fragment.mediaview.MediaViewFragment"
    private const val ITEM = "com.facebook.messaging.photos.service.MediaMessageItem"
    private const val RESOURCE = "com.facebook.ui.media.attachments.model.MediaResource"
    private const val MESSAGE = "com.facebook.messaging.model.messages.Message"
    private const val ATTACHMENTS = "com.facebook.messaging.attachments."
    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"

    /** Outside the 0x7f range of Messenger's own ids. */
    private const val INFO_ID = 0x4d500003

    override val targets: List<HookTarget> = listOf(
        // add(icon, title, list, id, image), in the class that owns the viewer's menu.
        HookTarget(KEY_ADD) { bridge, loader ->
            bridge.findMethod {
                matcher {
                    returnType = "void"
                    paramTypes(null, "java.lang.String", "java.util.AbstractCollection", "int", "int")
                }
            }.map { it.getMethodInstance(loader) }.filter { add ->
                Modifier.isStatic(add.modifiers) && add.parameterTypes[0].isEnum && popupField(add.declaringClass) != null
            }
        },
        // The bottom sheet's listener: created by one of the methods that show the menu.
        HookTarget(KEY_CLICK) { bridge, loader ->
            val owner = bridge.findMethod {
                matcher {
                    returnType = "void"
                    paramTypes(null, "java.lang.String", "java.util.AbstractCollection", "int", "int")
                }
            }.map { it.getMethodInstance(loader).declaringClass }.distinct().single { popupField(it) != null }
            bridge.findMethod { matcher { declaredClass(owner.name); paramTypes(SESSION, owner.name) } }
                .flatMap { it.invokes }
                .filter { it.name == "<init>" && it.paramTypeNames == listOf(owner.name) }
                .map { it.declaredClassName }.distinct()
                .flatMap { Class.forName(it, false, loader).declaredMethods.toList() }
                .filter { click -> click.parameterTypes.singleOrNull()?.let(::hasId) == true }
        },
        // Copies any media address to a file. Encrypted chats use Messenger's own
        // `msys` addresses, which are downloaded and decrypted on the way.
        HookTarget(KEY_COPY) { bridge, loader ->
            bridge.findMethod { matcher { addUsingString("copyMsysUriIntoFile get inputStream failure", StringMatchType.Equals) } }
                .map { it.getMethodInstance(loader) }.filter {
                    Modifier.isStatic(it.modifiers) &&
                        it.parameterTypes.toList() == listOf(Context::class.java, Uri::class.java, File::class.java)
                }
        },
    )

    private fun popupField(type: Class<*>) = type.declaredFields.firstOrNull { it.type == PopupMenu::class.java }

    private fun hasId(type: Class<*>) = type.isInterface && type.methods.any { it.name == "getId" && it.parameterCount == 0 }

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.isOn(Settings.MEDIA_INFO)) return
        MediaInfo.copyToFile = found[KEY_COPY].orEmpty().singleOrNull()?.apply { isAccessible = true }
        if (MediaInfo.copyToFile == null) L.w(TAG, "photos of encrypted chats can't be read in this version")
        runCatching { install(module, found[KEY_ADD].orEmpty().single(), found[KEY_CLICK].orEmpty()) }
            .onSuccess { L.i(TAG, "viewer menu: ready") }
            .onFailure { L.w(TAG, "no Info in the photo viewer of this Messenger version", it) }
    }

    private fun install(module: XposedInterface, add: Method, clicks: List<Method>) {
        val owner = add.declaringClass
        val loader = checkNotNull(owner.classLoader)
        val viewer = Class.forName(VIEWER, false, loader)
        val item = Class.forName(ITEM, false, loader)
        val pager = viewer.declaredFields.single { field ->
            !field.type.isInterface && field.type != item && !field.type.isPrimitive && currentItem(field.type, item) != null
        }
        val showing = owner.declaredMethods.filter {
            Modifier.isStatic(it.modifiers) && it.parameterTypes.map { type -> type.name } == listOf(SESSION, owner.name)
        }
        check(showing.isNotEmpty() && clicks.isNotEmpty()) { "menu not found" }
        val popup = checkNotNull(popupField(owner))
        listOf(add, currentItem(pager.type, item)!!).forEach { it.isAccessible = true }
        listOf(popup, pager).forEach { it.isAccessible = true }

        val media = Current(pager, currentItem(pager.type, item)!!, item)
        module.hook(viewer.getDeclaredMethod("onResume")).intercept { chain ->
            shown = WeakReference(chain.thisObject)
            chain.proceed()
        }
        for (show in showing) {
            // Their helper may have been compiled into them, out of reach of the hook.
            module.deoptimize(show)
            module.hook(show).intercept(ShowMenu(popup, media))
        }
        module.hook(add).intercept(AddItem(add))
        for (click in clicks) {
            val id = click.parameterTypes[0].getMethod("getId")
            module.hook(click).intercept { chain ->
                if (chain.args[0]?.let(id::invoke) != INFO_ID) return@intercept chain.proceed()
                // The original closes the sheet; it ignores ids it doesn't know.
                val shown = media.shown()
                chain.proceed().also { open(shown) }
            }
        }
    }

    private fun currentItem(pager: Class<*>, item: Class<*>): Method? =
        pager.declaredMethods.singleOrNull { it.parameterCount == 0 && it.returnType == item }

    /** The viewer on screen. */
    @Volatile private var shown = WeakReference<Any>(null)

    /** Set while the viewer's menu is being put together. */
    private val building = ThreadLocal<Boolean>()

    /** The addresses of a photo or video, and what Messenger noted about it. */
    private class Shown(val copies: List<Uri>, val notes: List<Pair<String, String>>)

    private fun open(shown: Shown) {
        val activity = RestartPrompt.activity ?: return
        MediaInfo.show(activity, "Info", shown.notes) { shown.copies }
    }

    /** Told apart by what they look like, because the fields have no readable names. */
    internal fun notes(texts: List<String>, times: List<Long>, now: Long): List<Pair<String, String>> {
        val sent = times.filter { it in OLDEST..now + 86_400_000 }.minOrNull()
        return listOf(
            "Sent" to sent?.let { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(it)) },
            "File name" to texts.firstOrNull { FILE_NAME.matches(it) },
        ).mapNotNull { (name, value) -> value?.let { name to it } }
    }

    /** 2010 in milliseconds: other numbers are ids, flags or lengths. */
    private const val OLDEST = 1_262_304_000_000L
    private val FILE_NAME = Regex("[^/\\\\:]{1,120}\\.(jpe?g|png|gif|webp|heic|heif|mp4|mov|webm)", RegexOption.IGNORE_CASE)

    private class ShowMenu(private val popup: java.lang.reflect.Field, private val media: Current) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            building.set(true)
            try {
                val result = chain.proceed()
                // The small variant is a normal Android menu, kept for the next time.
                val menu = (popup.get(chain.args[1]) as? PopupMenu)?.menu
                if (menu != null && menu.findItem(INFO_ID) == null) {
                    menu.add(Menu.NONE, INFO_ID, menu.size(), "Info").setOnMenuItemClickListener {
                        open(media.shown())
                        true
                    }
                }
                return result
            } finally {
                building.remove()
            }
        }
    }

    /** Puts the new entry after Messenger's first one. */
    private class AddItem(private val add: Method) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val list = chain.args[2] as? Collection<*>
            if (building.get() == null || list?.size != 1 || chain.args[3] == INFO_ID) return result
            runCatching {
                val icons = add.parameterTypes[0].enumConstants.orEmpty()
                val icon = icons.firstOrNull { (it as Enum<*>).name == "INFO_CIRCLE" } ?: chain.args[0]
                add.invoke(null, icon, "Info", list, INFO_ID, 0)
            }.onFailure { L.w(TAG, "viewer menu left as it was", it) }
            return result
        }
    }

    /** Finds every address Messenger knows for the photo or video on screen. */
    private class Current(private val pager: java.lang.reflect.Field, private val current: Method, private val item: Class<*>) {
        fun shown(): Shown = runCatching {
            val viewer = checkNotNull(shown.get()) { "no viewer" }
            val media = checkNotNull(current.invoke(checkNotNull(pager.get(viewer)))) { "nothing shown" }
            Shown(copies(media), runCatching { notes(media) }.onFailure { L.w(TAG, "nothing known about the message", it) }.getOrDefault(emptyList()))
        }.onFailure { L.w(TAG, "can't tell which photo is shown", it) }.getOrDefault(Shown(emptyList(), emptyList()))

        private fun copies(media: Any): List<Uri> = item.methods.filter { it.parameterCount == 0 }.flatMap { getter ->
            when (getter.returnType.name) {
                "android.net.Uri" -> listOf(getter.read(media) as? Uri)
                RESOURCE -> getter.read(media)?.values { it == Uri::class.java }.orEmpty().map { it as? Uri }
                else -> emptyList()
            }
        }.filterNotNull().filter { it != Uri.EMPTY && it.scheme != null }.distinct()

        private fun notes(media: Any): List<Pair<String, String>> {
            // The attachment as received comes first; it has the sender's file name.
            val parts = media.values { it.name.startsWith(ATTACHMENTS) } +
                item.methods.filter { it.parameterCount == 0 && it.returnType.name == RESOURCE }.mapNotNull { it.read(media) }
            val texts = parts.flatMap { it.values { type -> type == String::class.java } }.map { it as String }
            val message = item.methods.firstOrNull { it.parameterCount == 0 && it.returnType.name == MESSAGE }?.read(media)
            val times = message?.values { it == java.lang.Long.TYPE }.orEmpty().map { it as Long }
            return notes(texts, times, System.currentTimeMillis())
        }

        private fun Method.read(target: Any): Any? = runCatching { invoke(target) }.getOrNull()

        private fun Any.values(wanted: (Class<*>) -> Boolean): List<Any> = javaClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && wanted(it.type) }
            .mapNotNull { field -> field.isAccessible = true; field.get(this) }
    }
}
