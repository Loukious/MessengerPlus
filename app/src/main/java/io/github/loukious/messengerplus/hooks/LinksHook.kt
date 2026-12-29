package io.github.loukious.messengerplus.hooks

import android.annotation.SuppressLint
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.loukious.messengerplus.core.HookTarget
import io.github.loukious.messengerplus.core.L
import io.github.loukious.messengerplus.core.LinkCleaner
import io.github.loukious.messengerplus.core.Settings
import io.github.loukious.messengerplus.core.ShareLinks
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

/**
 * Links without tracking, in your browser instead of Messenger's, and to the
 * post instead of your feed.
 *
 * Messenger opens links from dozens of places, but every screen, its own
 * browser included, starts through Android's Instrumentation. That is where
 * the link is changed, so nothing in Messenger has to be searched for.
 */
object LinksHook : StartupHook {
    private const val TAG = "MPlus.Links"
    private const val OWN_BROWSER = "com.facebook.browser.lite.BrowserLiteActivity"

    private const val MESSAGE_BOX = "com.facebook.messaging.composer.edittext.ComposerEditText"
    private const val PASTED_LENGTH = 10
    private const val OPEN_WITHIN_MS = 2_000L

    /** Set when a page has to hand its result back, such as when linking an account. */
    private const val RETURNS_TO_APP = "OAUTH_BASE_URI"

    override val targets: List<HookTarget> = emptyList()

    override fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        val clean = Settings.isOn(Settings.LINKS_CLEAN)
        val external = Settings.isOn(Settings.LINKS_EXTERNAL)
        val openPost = Settings.isOn(Settings.LINKS_OPEN_POST)
        if (!clean && !external && !openPost) return
        val rules = Rules(clean, external, openPost)
        val app = RestartPrompt.app ?: return L.w(TAG, "no application")

        val starts = Instrumentation::class.java.declaredMethods.filter { method ->
            method.name.startsWith("execStartActivit") && method.parameterTypes.any { it == Intent::class.java || it == Array<Intent>::class.java }
        }
        for (start in starts) module.hookLogged(TAG, "links", start) { chain ->
            val args = chain.args.toTypedArray()
            val context = args.firstOrNull { it is Context } as? Context ?: app
            if (clean && runCatching { startLater(context, args) }.onFailure { L.w(TAG, "share link opens as it is", it) }.getOrDefault(false)) {
                return@hookLogged null
            }
            runCatching {
                for (i in args.indices) {
                    val argument = args[i]
                    if (argument is Intent) args[i] = changed(context, argument, rules)
                    else if (argument is Array<*> && argument.isArrayOf<Intent>()) {
                        args[i] = argument.map { it?.let { intent -> changed(context, intent as Intent, rules) } }.toTypedArray()
                    }
                }
            }.onFailure { L.w(TAG, "link left as it is", it) }
            chain.proceed(args)
        }
        if (clean) {
            val copy = ClipboardManager::class.java.getDeclaredMethod("setPrimaryClip", ClipData::class.java)
            module.hookLogged(TAG, "copied links", copy) { chain ->
                val cleaned = runCatching { (chain.args[0] as? ClipData)?.let(::cleaned) }
                    .onFailure { L.w(TAG, "copied link left as it is", it) }.getOrNull()
                val result = if (cleaned == null) chain.proceed() else chain.proceed(arrayOf(cleaned))
                runCatching { replaceCopiedShare(chain.thisObject as ClipboardManager, cleaned ?: chain.args[0] as? ClipData) }
                    .onFailure { L.w(TAG, "copied share link left as it is", it) }
                result
            }
            cleanDrafts(module, app)
        }
    }

    private class Rules(val clean: Boolean, val external: Boolean, val openPost: Boolean)

    /** Set while a delayed screen starts, so it isn't delayed again. */
    private val resuming = ThreadLocal<Boolean>()

    /** The screens waiting for an address, so that a second tap doesn't open two. */
    private val waiting = HashSet<String>()

    /** Opens or shares a share link once its real address is known. False when there is nothing to wait for. */
    private fun startLater(context: Context, args: Array<Any?>): Boolean {
        if (resuming.get() == true || Looper.myLooper() != Looper.getMainLooper()) return false
        val intent = args.firstOrNull { it is Intent } as? Intent ?: return false
        // A screen that expects a result can't be started by someone else.
        if ((args.firstOrNull { it is Int } as? Int ?: -1) >= 0) return false
        val texts = listOfNotNull(
            intent.dataString?.takeIf { intent.action == Intent.ACTION_VIEW || isOwnBrowser(context, intent) },
            sharedText(intent),
        )
        val shares = texts.flatMap(::unknownShares)
        if (shares.isEmpty()) return false
        val key = shares.joinToString()
        if (!waiting.add(key)) return true
        val options = args.lastOrNull { it is Bundle } as? Bundle
        ShareLinks.find(shares, OPEN_WITHIN_MS) {
            waiting.remove(key)
            resuming.set(true)
            runCatching { context.startActivity(intent, options) }.onFailure { L.w(TAG, "couldn't open a share link", it) }
            resuming.remove()
        }
        return true
    }

    private fun unknownShares(text: String): List<String> = LinkCleaner.findIn(text)
        .map { LinkCleaner.clean(it.url) }.filter { LinkCleaner.isShare(it) && ShareLinks.known(it) == null }.distinct()

    private fun cleanLink(url: String): String = LinkCleaner.clean(url).let { ShareLinks.known(it) ?: it }

    private fun isOwnBrowser(context: Context, intent: Intent): Boolean =
        intent.component?.let { it.packageName == context.packageName && it.className == OWN_BROWSER } ?: false

    private fun changed(context: Context, intent: Intent, rules: Rules): Intent {
        val component = intent.component
        val ownBrowser = isOwnBrowser(context, intent)
        val url = intent.dataString?.takeIf(LinkCleaner::isWeb)
        if (url != null && (ownBrowser || intent.action == Intent.ACTION_VIEW && component?.packageName != context.packageName)) {
            val cleaned = if (rules.clean) cleanLink(url) else url
            val otherApp = (intent.`package` ?: component?.packageName).let { it != null && it != context.packageName }
            val address = if (rules.openPost && otherApp) LinkCleaner.openingPost(cleaned) else cleaned
            if (ownBrowser && rules.external && !intent.hasExtra(RETURNS_TO_APP) && !LinkCleaner.isMetas(LinkCleaner.unwrap(url))) {
                inBrowser(context, address)?.let {
                    L.i(TAG, "opened in your browser")
                    return it
                }
                L.w(TAG, "no browser found")
            }
            if (address == url) return intent
            if (cleaned != url) L.i(TAG, "tracking removed from an opened link")
            if (address != cleaned) L.i(TAG, "asked Facebook for the post itself")
            // Setting only the address would drop the type.
            return Intent(intent).setDataAndType(Uri.parse(address), intent.type)
        }
        if (rules.clean) cleanShared(intent)
        return intent
    }

    @Suppress("DEPRECATION")
    private fun shared(intent: Intent): Intent? =
        (if (intent.action == Intent.ACTION_CHOOSER) intent.getParcelableExtra(Intent.EXTRA_INTENT) else intent)
            ?.takeIf { it.action == Intent.ACTION_SEND }

    private fun sharedText(intent: Intent): String? = shared(intent)?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()

    private fun cleanShared(intent: Intent) {
        val shared = shared(intent) ?: return
        val text = sharedText(intent) ?: return
        val cleaned = LinkCleaner.cleanText(text, ::cleanLink)
        if (cleaned == text) return
        shared.putExtra(Intent.EXTRA_TEXT, cleaned)
        if (shared !== intent) intent.putExtra(Intent.EXTRA_INTENT, shared)
        L.i(TAG, "tracking removed from a shared link")
    }

    private fun copiedText(clip: ClipData?): String? {
        val item = (if (clip?.itemCount == 1) clip.getItemAt(0) else null) ?: return null
        return if (item.uri == null && item.intent == null) item.text?.toString() else null
    }

    /** Swaps a copied share link for the real address, unless something else was copied since. */
    private fun replaceCopiedShare(clipboard: ClipboardManager, clip: ClipData?) {
        val text = copiedText(clip) ?: return
        val shares = unknownShares(text)
        if (shares.isEmpty()) return
        ShareLinks.find(shares) {
            runCatching {
                // Setting it again goes through this hook, which now knows the address.
                if (shares.any { ShareLinks.known(it) != null } && copiedText(clipboard.primaryClip) == text) clipboard.setPrimaryClip(clip!!)
            }.onFailure { L.w(TAG, "copied share link left as it is", it) }
        }
    }

    /** Cleans links pasted into the message box, where you can see it before you send them. */
    private fun cleanDrafts(module: XposedInterface, app: Context) {
        val box = runCatching { app.classLoader.loadClass(MESSAGE_BOX) }.getOrNull() ?: return L.w(TAG, "no message box; sent links stay as they are")
        val watched = Collections.newSetFromMap(WeakHashMap<TextView, Boolean>())
        for (constructor in box.declaredConstructors) module.hookLogged(TAG, "message box", constructor) { chain ->
            val result = chain.proceed()
            // One constructor may call another.
            (chain.thisObject as? TextView)?.let { if (watched.add(it)) it.addTextChangedListener(DraftWatcher(it)) }
            result
        }
    }

    private class DraftWatcher(private val box: TextView) : TextWatcher {
        private var inserted = false

        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit

        /** Typing is left alone, because an unfinished address can't be judged. */
        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
            if (count - before >= PASTED_LENGTH) inserted = true
        }

        override fun afterTextChanged(text: Editable?) {
            if (!inserted) return
            inserted = false
            box.post { runCatching { clean() }.onFailure { L.w(TAG, "pasted link left as it is", it) } }
        }

        private fun clean() {
            val shares = unknownShares(box.text.toString())
            replaceLinks()
            if (shares.isNotEmpty()) ShareLinks.find(shares) {
                runCatching { replaceLinks() }.onFailure { L.w(TAG, "pasted share link left as it is", it) }
            }
        }

        private fun replaceLinks() {
            val text = box.editableText ?: return
            var changed = false
            for (found in LinkCleaner.findIn(text.toString()).asReversed()) {
                val cleaned = cleanLink(found.url)
                if (cleaned == found.url) continue
                text.replace(found.start, found.start + found.url.length, cleaned)
                changed = true
            }
            if (changed) L.i(TAG, "tracking removed from a pasted link")
        }
    }

    /** Null when there is nothing to remove. */
    private fun cleaned(clip: ClipData): ClipData? {
        val text = copiedText(clip) ?: return null
        val cleaned = LinkCleaner.cleanText(text, ::cleanLink)
        if (cleaned == text) return null
        L.i(TAG, "tracking removed from a copied link")
        return ClipData.newPlainText(clip.description.label, cleaned).apply { description.extras = clip.description.extras }
    }

    /**
     * The default browser, or a choice when there is none. It's named in the
     * intent, because Messenger only uses its own browser when no app is meant
     * for the link.
     */
    @SuppressLint("QueryPermissionsNeeded")  // runs in Messenger, which may see browsers
    private fun inBrowser(context: Context, url: String): Intent? {
        val anyPage = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val packages = context.packageManager
        val browsers = packages.queryIntentActivities(anyPage, PackageManager.MATCH_ALL or PackageManager.GET_RESOLVED_FILTER)
            // A browser accepts every address, unlike an app for one website.
            .filter { it.activityInfo.packageName != context.packageName && it.filter?.countDataAuthorities() == 0 }
            .distinctBy { it.activityInfo.packageName }
        if (browsers.isEmpty()) return null
        fun open(browser: ResolveInfo) = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            .setComponent(ComponentName(browser.activityInfo.packageName, browser.activityInfo.name))
        val default = packages.resolveActivity(anyPage, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val browser = browsers.firstOrNull { it.activityInfo.packageName == default } ?: browsers.singleOrNull()
        val intent = if (browser != null) open(browser) else {
            Intent.createChooser(open(browsers.first()), null)
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, browsers.drop(1).map(::open).toTypedArray())
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
