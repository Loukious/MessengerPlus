# Messenger Plus

A modern Xposed (libxposed API 101) module for Messenger, `com.facebook.orca`. Package: `io.github.loukious.messengerplus`.
Built from the same template as Facebook App Ads Remover: same API level, settings app and remote-preferences channel.

## Features

Change them in the settings app; Messenger offers to restart when needed. **Hold the "messenger" title** above your chats to open
it. On from the start: what only removes ads and tracking, or only adds a menu entry. Everything others could notice, that has a
downside or is experimental is off.

**Ads** (on by default)

- **Block game ads**: refuses interstitial and banner requests from Instant Games. Reward videos count as watched, so you get the
  reward without an ad.
- **Hide friend suggestions**: removes "People You May Know" from the chat list. Friend requests stay.
- **Hide Marketplace promotions**: removes promo cards and banners from the Marketplace chat list.

**Tracking** (on by default)

- **Block usage logs**: usage events are neither collected nor sent, in Java and in native code.
- **Block crash reports**: not sent. Bug reports you send yourself still work.
- **Block performance traces**, **Hide advertising ID**, **Block ad attribution**, **Block on-device statistics** and
  **Block Google logs** (Firebase).

**Links**

- **Remove tracking from links** (on by default): links you open, copy or share skip Facebook's redirect (`l.php`) and lose ids such
  as `fbclid`, `mibextid`, `__cft__` and `igsh`. Links you paste into a message are cleaned before you send it. A
  `facebook.com/share/...` address contains a code made for whoever shared it, so it is replaced with the real one. The module asks
  Facebook for that, without your login. If you send within that moment, or Facebook doesn't tell, the link stays as it is.
- **Open links in your browser** (off by default): your default browser instead of Messenger's. Facebook's own pages and account
  linking stay inside, because they need your login.
- **Open posts, not the feed** (on by default): links to Facebook posts open the post in the Facebook app, which otherwise may show
  your feed instead.

**Privacy** (off by default)

- **Hide online status**: you are reported as idle or offline (your choice), but still see who is active. Messenger's own Active Status
  has to be on. If a sender can't be found, Active Status is treated as off instead, hiding both directions.
- **Hide typing**, **Hide seen**, **Hide story views**, **Hide Instants views**: the matching report is not sent.
  With "Hide seen" chats can stay unread on all your devices, and "Mark as read" has no effect.
- **Reopen view-once photos**: view-once photos and videos open as often as you like, while Facebook still has them. The sender isn't told
  that you opened them.

**Downloads** (on by default)

- **Save voice messages** and **Save stories**: a Save entry in the message and story menus. Files go to
  `Download/MessengerPlus` (Android 10+).

- **Media info**: an Info entry in the menu of full-screen photos and videos, and Audio info on voice messages. Shows resolution,
  size, format, bitrate, codecs, HDR, and everything the camera stored in the file. Messenger removes camera data unless the
  original is sent. Also: JPEG quality, sent time, file name and smaller copies.

**Internal menu**

- **Open internal menu**: opens Messenger's staff settings, downloading them first if needed. No root. In the
  gatekeeper editor, an empty search lists everything and one character is enough. Its settings lists follow the phone's dark mode.
  In MobileConfig, settings have a name or at least a hint.

**Messages** (off by default)

- **Keep unsent messages** (experimental): messages others unsend stay, with a red mark, the time and a short notice. Messages you
  unsend still disappear. Messages unsent before your phone received them can't be kept.

**Send quality** (off by default)

- **Raw voice messages**: records from the phone's unprocessed microphone source, with noise suppression, gain control, denoiser
  and voice leveler off. The sound is encoded once, as Opus at 256 kbps, because that is what receivers play.
- **Original photos**: JPEG, PNG and WebP files up to 25 MB are sent as they are, and so is HEIC, which some receivers
  can't show. Photos edited in Messenger are saved by its editor first. In regular chats the
  original is uploaded too, but Facebook hands out a compressed copy: a 3.8 MB photo came back in full resolution at 336 KB in the
  app, and as 1536x2048 at 112 KB on the website.
- **Original videos**: unedited MP4 and MOV files up to 100 MB, which is about the most Facebook's server accepts (110 MB was refused), are sent as they are. Trimmed or edited videos, larger files and
  other formats go through Messenger's compression. In regular chats Facebook's server shrinks videos after the upload (49 MB
  became 5 MB in a test), so there the switch makes little difference.
- The location is removed from photos and videos. Other details, such as date and phone model, stay in the file.

**Interface** (off by default, except the Meta AI button)

- **Hide status row**: the row above the chats with notes, stories and active friends.
- **Hide Instants**: the photo pile in the corner and its toolbar button. Account settings are not changed.
- **Hide Meta AI button**: the floating "Ask Meta AI" button, which takes the corner when Instants are hidden, and the
  AI toolbar button.
- **Hide tabs**: Friends, Stories, Notifications and Meta AI, one switch each. Chats can't be hidden. While "Hide Stories tab" is
  off, that tab is shown even on accounts that don't have it.
- **Classic chat heads**: Messenger's own chat heads instead of Android 11+ bubbles, like NeonOrbit's ChatHeadEnabler.
  Use one of the two, not both. The Stories and Instants buttons beside opened chat heads can be hidden separately.
- **Cooldown after closing**: a chat head you drag to the X doesn't come back with the next message for a time you choose
  (1 minute to 24 hours). New messages show a normal notification meanwhile. Counts per chat; doesn't affect Android bubbles.

### Why there is no inbox or Story ad switch

No such ad unit was found in Messenger 591.1.0.72.94. `InboxItemType` has no ad entry, none of the inbox item suppliers
is an ad, and the story viewer's inserted cards are unread chats, friend requests, active now, new friend and friend
suggestions. Leftover names such as `messenger_inbox_ads` and `mn_story_ads_*` are only logging constants. The
`InboxAdsItemSupplierImplementation` class that older patches hook is gone. If ads show up in those places again, start
from the plugin gates described below.

## How it works

- **Discovery** (`core/Discovery.kt`): DexKit finds hook points by plugin names, log literals and enum names. It runs once
  per Messenger or module version at startup (about 400 ms); results are cached inside Messenger (`core/MethodCache.kt`).
- **Plugins** (`hooks/PluginGateHook.kt`): each chat-list unit and toolbar button has a `boolean` gate that contains its
  full plugin name. Returning `false` is Messenger's own "plugin off" state. Answers must not change while the process
  runs, so gates are only hooked at process start.
- **Instants** (`hooks/InstantsHook.kt`): one static check decides every place Instants can appear.
- **Meta AI button** (`hooks/MetaAiButtonHook.kt`): the inbox method that updates the button is always told to hide
  it, and the component all other screens share (`AiFabComponent`) renders nothing.
- **Tabs** (`hooks/TabsHook.kt`): hidden tabs are taken out of the list Messenger builds its tab bar from, and
  Stories is added if missing.
- **Chat heads** (`hooks/ChatHeadsHook.kt`): the one "use bubbles" decision answers no.
- **Links** (`hooks/LinksHook.kt`, `core/LinkCleaner.kt`): every screen Messenger opens, its browser included, goes through Android's
  `Instrumentation.execStartActivity`. The link is changed there, so no Messenger code has to be found. Share links
  (`core/ShareLinks.kt`) are looked up with one `HEAD` request, whose redirect holds the real address. Facebook's
  `StoryDeepLinkLoadingActivity` sends posts to the feed unless the address has `msgr_meta_ai_digest`.
- **Chat head cooldown** (`hooks/ChatHeadCooldownHook.kt`): Messenger can mute the chat heads of one chat and then uses the normal
  notification. For a while after a chat head was removed with the reason `drop_to_close` or `fling_to_close`, that check says
  yes. Times are kept in Messenger's storage, because its process often ends together with the last chat head.
- **Chat head buttons** (`hooks/ChatHeadButtonsHook.kt`): the methods that add the Stories and Instants buttons are skipped.
- **Privacy** (`hooks/PrivacyHook.kt`): hooks the methods that send. Typing is still sent, but always as "not typing",
  because callers need the returned future.
- **Tracking** (`hooks/TelemetryHook.kt`, `hooks/NativeTelemetry.kt`, `cpp/telemetry_patch.h`), in every Messenger process:
  - Java events are told they aren't sampled, and the one method that hands finished events to storage is skipped.
  - `FbHttpUploader` and Falco's `doUpload` never send. Direct connections to `logging_client_events`, the crash report
    addresses and `firebaselogging.googleapis.com` fail.
  - In `libstartup.so`, every function of XAnalytics that records is told that logging isn't set up; its two uploaders
    and Falco's return at once.
  - Profilo traces never start. The advertising id reads as deleted. `LatStatusJob`, install referrer storage and the
    Papaya federated analytics workers are off.
  - Left alone: crash details that Messenger keeps on the phone, device ids that belong to the login, and what the server sees
    from normal use.
- **Native patches** (`cpp/pattern.h`): code is matched with wildcards for stack offsets, registers, jump distances and the order
  of neighbouring instructions. Values a patch needs, such as where a message's sender is stored, are read from the matched code
  and confirmed in a second place. Without exactly one match nothing is changed; the log says so.
- **Online status**: the chosen status (idle or offline) replaces "active" in presence requests, and the MQTT connection is
  announced as unavailable. `hooks/StatusResend.kt` repeats the last publish call when the choice changes.
- **Why there is no "Hide delivered"**: encrypted chats use the delivery receipt to tell the server that a message arrived.
  Without it the server resends the same messages and, after about ten, sends no new ones. The type `inactive` still shows
  "delivered". A future version would need a way to confirm to the server only.
- **View-once** (`hooks/ViewOnceHook.kt`): a photo counts as used once it is reported as opened, so those reports are skipped.
  Messenger's older viewer has two reports of its own, and the state it saves on the phone is kept at `UNSEEN`.
- **Silent reads** (`hooks/NativeReceipts.kt`): one instruction in `libstartup.so` picks receipt type 3 (`read`) or 4
  (`read-self`); it is fixed to 4, so encrypted chats are marked read on your own devices only. Regular chats have no such
  type, so there the read report stays blocked.
- **Downloads** (`hooks/DownloadsHook.kt`, `hooks/MediaSaver.kt`): voice messages go through Messenger's own audio loader,
  which also decrypts; stories use the media addresses of the open story.
  "Save story" opens a menu (`hooks/StoryMenuDialog.kt`): video, image, audio, link, browser or another app. A photo with music
  arrives as a plain video without any marker; "Save as image" takes its middle frame (`hooks/VideoParts.kt`).
- **Send quality** (`hooks/MediaQualityHook.kt`, `hooks/OriginalMedia.kt`): voice settings are changed on the recorder's own
  configuration objects (`com.meta.vm.*`, names that native code needs), and one instruction in `liborca.so` switches the Opus encoder from call to audio mode
  (`cpp/encoder_patch.h`). Photos and videos are answered at
  `DefaultMediaTranscoder` with a copy of the original, in which only the location bytes are zeroed; thumbnails and everything that can't be prepared go to Messenger's
  own method. Copies live in Messenger's cache (`mplus_send`) for three days. Regular chats shrink photos to 2048 pixels in
  separate code; its output file is replaced with the original, and HEIC is converted in full size. Encrypted chats reuse the
  upload of a file sent there in the last days; `cpp/reuse_patch.h` changes that database question so that it never finds one. In regular
  chats the server is asked for an earlier copy instead; `shouldDedupe` in the send options turns that off. Their native sender
  shrinks photos itself unless `getTranscodeConfig` says `ENABLE_UIT_V2`; then it takes what `transcodeImage` returns, the original. Its
  network code ends any request that isn't answered within 120 seconds; `transactionReceiveTimeoutMaxExtensions` lets one continue
  for up to 22 minutes while data is moving, for slow connections.
- **Media info** (`hooks/MediaInfoHook.kt`, `hooks/MediaInfo.kt`): the entry is added while the viewer builds its menu. Every
  address Messenger has for the item is read (encrypted media through its own `msys` copier), and the largest copy is shown. This is the copy Messenger received.
- **Unsent messages, encrypted chats** (`hooks/NativeUnsend.kt`, `cpp/unsend_patch.h`): every event goes through one native
  function; type 4 is an unsend. Just before the original is deleted, a branch compares its sender with the account's id and
  finishes as if the unsend had been applied.
- **Unsent messages, regular chats** (`cpp/unsend_rules.h`): the server sends programs that write to Messenger's database, so there
  is no code to patch. `sqlite3_step`, which Messenger exports, is hooked to add temporary triggers to each connection. They skip
  the write that turns someone else's message into an unsent one, and never reach the database file. Messenger may also delete a
  message and add an unsent one instead; the last 300 deleted ones are remembered in temporary tables and put back then.
- **Marks** (`hooks/UnsentMarks.kt`, `hooks/KeepUnsentHook.kt`): rows are wrapped where Messenger builds them
  (`RenderMessageOrchestrator`).
- **Editing old messages** was tried and removed. In regular chats the edit can be sent after lifting the limits on the phone
  (`ls_ios_edit_message__time_limit_ms` in `assets/dsp/p2505524165119330368.p`), but the server answers with the old text. In
  encrypted chats the receiver's app drops edits made after 15 minutes.
- **Internal menu** (`hooks/InternalMenu.kt`): the settings app writes a request and opens Messenger, which switches the
  disabled `internalprefs` screens on and starts its own module download screen with the menu as the next step. `hooks/GatekeeperEditor.kt`
  does the gatekeeper search and leaves out names this build doesn't know, which crashed the editor. `hooks/InternalTheme.kt` puts
  Android's dark theme on internal settings lists in dark mode, where they would be light or show black text on black.
  Messenger ships none of the names of its about 2900 **MobileConfig** settings, and its server only sends them to employees.
  `hooks/MobileConfigNames.kt` writes the names file that the screen looks for. About 270 settings get their real name, because
  Meta's apps use the same number for them: from Facebook's APK, and for Instagram from the lists published by
  [piko](https://github.com/crimera/piko/tree/dev/docs/mappings). The others are called by their number, about half of them with a
  hint in brackets, such as `_64568 (compose fragment)`. A hint is **not** Meta's name: it's the class that reads the setting, or a
  text next to it in the code. `scripts/mobileconfig_names.py` generates both for a new Messenger version.
- **Title** (`hooks/TitleHook.kt`): the component that draws `messenger_wordmark` gets a long press through the UI framework's own
  style function.
- **Games** (`hooks/GameAdsHook.kt`): ad requests are answered through the game bridge's own reject method with
  `ADS_NO_FILL`. Reward videos are answered as watched: `fbinstant.js` gives the reward when `showadasync` has no error.

## Clones and LSPatch

- **Clones**: Messenger is recognised by its application class, not by its package name. Enable the module for the clone in
  LSPosed/Vector, or patch the clone. The settings app shows the Messenger the module is enabled for.
- **LSPatch, manager mode**: the settings app asks the manager for access to the settings (`REQUEST_PUSH`), so Shizuku isn't needed.
- **LSPatch, embedded mode**: hold the "messenger" title; the settings open inside Messenger (`hooks/InAppSettings.kt`). Without
  any shared storage they are kept in Messenger's own.
- LSPatch can give every version the same version code, so the discovery cache also depends on the time of installation.
- **Install beside Facebook**: Meta's apps all declare the same two permissions, which Android refuses when the signatures differ.
  In the settings app, "Install beside Facebook" saves a copy of an original Messenger APK (`base.apk` of a bundle) with those
  names changed (`core/ApkPermissions.kt`); patch that copy. The module uses the new names in the running app
  (`hooks/SharedPermissionNames.kt`). The copy keeps Meta's signature block, from which the patchers read the original
  certificate. LSPatch 1.2 and NPatch 1.1.0 accept it. Such a Messenger can't share a login with the Facebook app.
- **Signature bypass**: leave it on in LSPatch or NPatch (it is by default). Without it Messenger notices that it was signed
  again and shows empty screens.
- The idea for installing beside Facebook comes from [HushMessenger](https://github.com/SysAdminDoc/HushMessenger) (GPL-3.0); the code here is our own.
- Not tried on a real clone or LSPatch build yet: only the APKs were checked, on a PC.

## Build

```sh
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ANDROID_HOME=~/Android/Sdk ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Release: raise `versionCode` and `versionName` in `app/build.gradle.kts`, commit, then push a tag with the same version:
`git tag v1.1 && git push origin v1.1`. GitHub builds, signs and publishes it (`.github/workflows/release.yml`). Signing on your
own PC needs `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

Logs: `adb logcat -s MessengerPlus MPlus.Discovery MPlus.Gates MPlus.Instants MPlus.MetaAi MPlus.Tabs MPlus.ChatHeads MPlus.Links MPlus.Privacy MPlus.ViewOnce MPlus.Save MPlus.Media MPlus.Info MPlus.Unsend MPlus.Internal MPlus.Telemetry MPlus.Title MPlus.InApp MPlus.Games MPlus.Restart MPlus.Settings MPlus.Cache`

## License

[GPL-3.0](LICENSE). The font Google Sans Flex in the settings app has its own license, the
[SIL Open Font License](OFL-GoogleSansFlex.txt).
