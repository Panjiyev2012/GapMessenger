package org.telegram.messenger.gap

import android.net.Uri
import android.text.TextUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.BuildConfig
import org.telegram.messenger.FileLog
import org.telegram.messenger.MediaDataController
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.tgnet.ConnectionsManager
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.GapSettingsActivity
import org.telegram.ui.LaunchActivity

/**
 * Programmatic control of Gap, invoked via the tg://gapsettings
 * deep link from LaunchActivity (the agent-testing sibling of [GoTo]):
 *   tg://gapsettings                      - open Gap
 *   tg://gapsettings?item=hideInAppHints  - open and highlight one option
 *   tg://gapsettings?set=hideInAppHints   - flip a boolean option headlessly
 *   tg://gapsettings?set=syncPins&value=false - set an option to a value
 *   tg://gapsettings?get=syncPins         - dump one option to the dump file
 *   tg://gapsettings?list=1               - dump every option to the dump file
 * Machine-readable answers go to the dump file rewritten by every get/list:
 *   adb shell cat /sdcard/Android/data/<applicationId>/files/gap_settings.txt
 * (the test build's external files dir, readable by adb shell without root).
 * Open/highlight works on any build; set/get/list only on the test builds
 * (applicationId containing ".test" - the forkTest ones the automation uses),
 * so a tapped web link can never silently rewrite settings in the daily build.
 * The side effects of the toggles live in [applyEffect], which the
 * Gap UI calls too - one source of truth for both paths.
 */
object GapSettings {

    private const val DUMP_FILE_NAME = "gap_settings.txt"

    private val TEST_BUILD: Boolean
        get() = ApplicationLoader.applicationContext?.packageName?.contains(".test") == true

    const val HIDE_NEWS_TAB = "hideNewsTab"

    private fun prefs() = MessagesController.getGlobalMainSettings()

    @JvmStatic
    fun isNewsTabHidden() = prefs().getBoolean(HIDE_NEWS_TAB, false)

    private fun parseBool(raw: String): Boolean? = when (raw.lowercase()) {
        "true", "1", "on" -> true
        "false", "0", "off" -> false
        else -> null
    }

    private abstract class Option(val key: String, val itemId: Int) {
        abstract fun read(): Any
        abstract fun write(account: Int, raw: String): Any
        open fun apply(account: Int, value: Boolean): Any =
            throw IllegalArgumentException("boolean value required")
    }

    private class BoolOption(
        key: String,
        itemId: Int,
        val default: Boolean,
        val readFn: (() -> Boolean)? = null,
        val writeFn: ((Boolean) -> Unit)? = null,
        val guard: ((Boolean) -> String?)? = null,
    ) : Option(key, itemId) {
        override fun read(): Boolean = readFn?.invoke() ?: prefs().getBoolean(key, default)
        override fun write(account: Int, raw: String): Any {
            val value = parseBool(raw) ?: throw IllegalArgumentException("expected true/false, got \"$raw\"")
            return apply(account, value)
        }

        override fun apply(account: Int, value: Boolean): Any {
            guard?.invoke(value)?.let { reason -> throw IllegalStateException(reason) }
            if (writeFn != null) {
                writeFn(value)
            } else {
                prefs().edit().putBoolean(key, value).commit()
            }
            return value
        }
    }

    private class IntOption(
        key: String,
        itemId: Int,
        val default: Int,
        val readFn: (() -> Int)? = null,
        val writeFn: ((Int) -> Unit)? = null,
        val range: IntRange? = null,
    ) : Option(key, itemId) {
        override fun read(): Int = readFn?.invoke() ?: prefs().getInt(key, default)
        override fun write(account: Int, raw: String): Any {
            val value = raw.toIntOrNull() ?: throw IllegalArgumentException("expected an integer, got \"$raw\"")
            if (range != null && value !in range) {
                throw IllegalArgumentException("expected $range, got $value")
            }
            if (writeFn != null) {
                writeFn(value)
            } else {
                prefs().edit().putInt(key, value).commit()
            }
            return value
        }
    }

    private class FloatOption(
        key: String,
        itemId: Int,
        val default: Float,
        val readFn: (() -> Float)? = null,
    ) : Option(key, itemId) {
        override fun read(): Float = readFn?.invoke() ?: prefs().getFloat(key, default)
        override fun write(account: Int, raw: String): Any {
            val value = raw.toFloatOrNull() ?: throw IllegalArgumentException("expected a number, got \"$raw\"")
            prefs().edit().putFloat(key, value).commit()
            return value
        }
    }

    private class StringOption(
        key: String,
        itemId: Int,
        val default: String,
        val readFn: (() -> String)? = null,
        val writeFn: ((String) -> String)? = null,
    ) : Option(key, itemId) {
        override fun read(): String = readFn?.invoke() ?: prefs().getString(key, default) ?: default
        override fun write(account: Int, raw: String): Any {
            val value = writeFn?.invoke(raw) ?: raw
            prefs().edit().putString(key, value).commit()
            return value
        }
    }

    private val OPTIONS: Map<String, Option> = listOf(
        BoolOption("hideSensitiveData", GapSettingsActivity.ID_HIDE_SENSITIVE_DATA, false),
        BoolOption("hideSensitivePhone", GapSettingsActivity.ID_HIDE_SENSITIVE_PHONE, true),
        BoolOption("hideSensitiveUsername", GapSettingsActivity.ID_HIDE_SENSITIVE_USERNAME, true),
        BoolOption("hideSensitiveBio", GapSettingsActivity.ID_HIDE_SENSITIVE_BIO, true),
        BoolOption("hideSensitiveId", GapSettingsActivity.ID_HIDE_SENSITIVE_ID, true),
        BoolOption("forceBlockScreenshots", GapSettingsActivity.ID_FORCE_BLOCK_SCREENSHOTS, false),
        BoolOption("showNotificationContent", GapSettingsActivity.ID_SHOW_NOTIFICATION_CONTENT, false),
        BoolOption("dropScreenshotCaption", GapSettingsActivity.ID_DROP_SCREENSHOT_CAPTION, true),

        BoolOption("hideInAppHints", GapSettingsActivity.ID_HIDE_IN_APP_HINTS, false),
        BoolOption("showNewMessageButton", GapSettingsActivity.ID_SHOW_NEW_MESSAGE_BUTTON, false),
        BoolOption("hideGreetingStickers", GapSettingsActivity.ID_HIDE_GREETING_STICKERS, false),
        BoolOption("hideContactsTab", GapSettingsActivity.ID_HIDE_CONTACTS_TAB, false),
        BoolOption(HIDE_NEWS_TAB, GapSettingsActivity.ID_HIDE_NEWS_TAB, false),
        BoolOption("gifPlaybackControls", GapSettingsActivity.ID_GIF_PLAYBACK_CONTROLS, false),
        BoolOption("bluetoothCallControls", GapSettingsActivity.ID_BLUETOOTH_CALL_CONTROLS, false),
        BoolOption(PodcastShelf.KEY, GapSettingsActivity.ID_RSS_PODCASTS, false),
        BoolOption("hideBottomButton", GapSettingsActivity.ID_HIDE_BOTTOM_BUTTON, false),
        StringOption(
            "gapCustomTitle", GapSettingsActivity.ID_CUSTOM_TITLE, "Gap",
            writeFn = { raw -> raw.trim().ifEmpty { "Gap" } }),
        IntOption("avatarCorners", GapSettingsActivity.ID_AVATAR_CORNERS, 0, readFn = AndroidUtilities::avatarCornersType),

        BoolOption("syncPins", GapSettingsActivity.ID_SYNC_PINS, true),
        BoolOption("unmutedOnTop", GapSettingsActivity.ID_UNMUTED_ON_TOP, false),
        BoolOption("openArchiveOnPull", GapSettingsActivity.ID_OPEN_ARCHIVE_ON_PULL, true),
        BoolOption("hideStoriesInArchive", GapSettingsActivity.ID_HIDE_STORIES_IN_ARCHIVE, false),
        BoolOption("disableThumbsInDialogList", GapSettingsActivity.ID_DISABLE_THUMBS_IN_DIALOG_LIST, false),
        BoolOption("disableGlobalSearch", GapSettingsActivity.ID_DISABLE_GLOBAL_SEARCH, false),
        BoolOption("hideContactsInDialogs", GapSettingsActivity.ID_HIDE_CONTACTS_IN_DIALOGS, false),
        BoolOption("enableLastSeenDots", GapSettingsActivity.ID_ENABLE_LAST_SEEN_DOTS, true),
        BoolOption("hideAllChatsTab", GapSettingsActivity.ID_HIDE_ALL_CHATS_TAB, false),
        IntOption("folderTabsStyle", GapSettingsActivity.ID_FOLDER_TABS_STYLE, FolderIcons.FOLDER_TABS_STYLE_TEXT, readFn = FolderIcons::folderTabsStyle),

        BoolOption("replaceForward", GapSettingsActivity.ID_REPLACE_FORWARD, true),
        BoolOption("mentionByName", GapSettingsActivity.ID_MENTION_BY_NAME, false),
        BoolOption("hideSendAs", GapSettingsActivity.ID_HIDE_SEND_AS, false),
        BoolOption("disableLinkPreviewByDefault", GapSettingsActivity.ID_DISABLE_LINK_PREVIEW_BY_DEFAULT, false),
        BoolOption("externalShareSilentByDefault", GapSettingsActivity.ID_EXTERNAL_SHARE_SILENT_BY_DEFAULT, false),
        BoolOption("addItemToDeleteAllUnpinnedMessages", GapSettingsActivity.ID_DELETE_ALL_UNPINNED, false),
        BoolOption("disableSlideToNextChannel", GapSettingsActivity.ID_DISABLE_SLIDE_TO_NEXT_CHANNEL, false),
        BoolOption("hideChannelMuteButton", GapSettingsActivity.ID_HIDE_CHANNEL_MUTE_BUTTON, false),
        BoolOption("formatWithSeconds", GapSettingsActivity.ID_FORMAT_WITH_SECONDS, false),
        BoolOption("hideAiEditor", GapSettingsActivity.ID_HIDE_AI_EDITOR, false),
        BoolOption("showQuickEditButton", GapSettingsActivity.ID_SHOW_QUICK_EDIT_BUTTON, false),

        BoolOption("disableQuickReaction", GapSettingsActivity.ID_DISABLE_QUICK_REACTION, false),
        BoolOption("hideMessageReactions", GapSettingsActivity.ID_HIDE_MESSAGE_REACTIONS, false),
        BoolOption("hideSavedMessagesTags", GapSettingsActivity.ID_HIDE_SAVED_MESSAGES_TAGS, false),
        BoolOption("disableLockedAnimatedEmoji", GapSettingsActivity.ID_DISABLE_LOCKED_ANIMATED_EMOJI, false),

        BoolOption("fullRecentStickers", GapSettingsActivity.ID_FULL_RECENT_STICKERS, true),
        BoolOption("disableMessageWidgets", GapSettingsActivity.ID_DISABLE_MESSAGE_WIDGETS, false),
        BoolOption("confirmGifStickerSend", GapSettingsActivity.ID_CONFIRM_GIF_STICKER_SEND, false),
        BoolOption("showArchivedStickers", GapSettingsActivity.ID_SHOW_ARCHIVED_STICKERS, false),
        FloatOption("stickerSize", GapSettingsActivity.ID_STICKER_SIZE, ChatMessageCell.MAX_STICKER_SIZE),

        BoolOption(
            "inappCamera", GapSettingsActivity.ID_INAPP_CAMERA, true,
            readFn = { SharedConfig.inappCamera },
            writeFn = { value ->
                SharedConfig.inappCamera = value
                prefs().edit().putBoolean("inappCamera", value).commit()
            }),
        BoolOption(
            "systemCamera", GapSettingsActivity.ID_SYSTEM_CAMERA, false,
            guard = { value ->
                if (value && !SharedConfig.inappCamera) "requires inappCamera" else null
            }),
        BoolOption("photoHasSticker", GapSettingsActivity.ID_PHOTO_HAS_STICKER, true),
        BoolOption("disableMotionPhoto", GapSettingsActivity.ID_DISABLE_MOTION_PHOTO, false),
        BoolOption("disableFlipPhotos", GapSettingsActivity.ID_DISABLE_FLIP_PHOTOS, false),
        BoolOption("rearVideoMessages", GapSettingsActivity.ID_REAR_VIDEO_MESSAGES, false),
        BoolOption("disablePlayVisibleVideoOnVolume", GapSettingsActivity.ID_DISABLE_PLAY_VISIBLE_VIDEO_ON_VOLUME, false),
        BoolOption("disableRecentFilesAttachment", GapSettingsActivity.ID_DISABLE_RECENT_FILES_ATTACHMENT, false),

        BoolOption("disableAutoplayNextVoice", GapSettingsActivity.ID_DISABLE_AUTOPLAY_NEXT_VOICE, false),
        BoolOption(SkipOwnVoiceAutoplay.PREF_ENABLED, GapSettingsActivity.ID_SKIP_OWN_VOICE_AUTOPLAY, false),
        BoolOption(ImportedVoiceWaveform.KEY, GapSettingsActivity.ID_IMPORTED_VOICE_WAVEFORM, false),
        BoolOption(VoiceFileSize.PREF_ENABLED, GapSettingsActivity.ID_VOICE_FILE_SIZE, false),
        IntOption("voiceQualityBitrate", GapSettingsActivity.ID_VOICE_QUALITY, -1),
        IntOption(
            "translationProvider", GapSettingsActivity.ID_TRANSLATION_PROVIDER, GapOfflineTranslate.PROVIDER_DEFAULT,
            readFn = GapOfflineTranslate::provider,
            range = GapOfflineTranslate.PROVIDER_DEFAULT..GapOfflineTranslate.PROVIDER_OFFLINE),
        BoolOption(
            "cfEnableStt", GapSettingsActivity.ID_CLOUDFLARE_ENABLE_STT, false,
            readFn = { SharedConfig.cfEnableStt },
            writeFn = { value ->
                SharedConfig.cfEnableStt = value
                SharedConfig.saveConfig()
            },
            guard = { value ->
                if (value && (TextUtils.isEmpty(SharedConfig.cfAccountID) || TextUtils.isEmpty(SharedConfig.cfApiToken))) {
                    "credentials required"
                } else {
                    null
                }
            }),

        BoolOption("botSkipShare", GapSettingsActivity.ID_BOT_SKIP_SHARE, false),
        BoolOption("botSkipFullscreen", GapSettingsActivity.ID_BOT_SKIP_FULLSCREEN, false),
        BoolOption("disableParametersFromBotLinks", GapSettingsActivity.ID_DISABLE_PARAMETERS_FROM_BOT_LINKS, false),
        BoolOption("disableDefaultInAppBrowser", GapSettingsActivity.ID_DISABLE_DEFAULT_IN_APP_BROWSER, BuildConfig.SKIP_INTERNAL_BROWSER_BY_DEFAULT),
        BoolOption("quickRepeatButton", GapSettingsActivity.ID_QUICK_REPEAT, false),

        BoolOption("webSocketTransport", GapSettingsActivity.ID_WEBSOCKET_TRANSPORT, false),
        StringOption(
            "webSocketDomain", GapSettingsActivity.ID_WEBSOCKET_DOMAIN, "",
            writeFn = { raw ->
                val domain = ConnectionsManager.normalizeWebSocketDomain(raw)
                if (domain.isEmpty() && raw.trim().isNotEmpty()) {
                    throw IllegalArgumentException("invalid domain \"$raw\"")
                }
                domain
            }),
        BoolOption("satelliteDataSaving", GapSettingsActivity.ID_SATELLITE_DATA_SAVING, true),
        BoolOption("lockPremium", GapSettingsActivity.ID_LOCK_PREMIUM, false),
    ).associateBy { it.key }

    private val NAV_ITEMS: Map<String, Int> = mapOf(
        "hiddenAccounts" to GapSettingsActivity.ID_HIDDEN_ACCOUNTS,
        "gapSettingsLock" to GapSettingsActivity.ID_GAP_SETTINGS_LOCK,
        "defaultFolder" to GapSettingsActivity.ID_DEFAULT_FOLDER,
        "formattingMenu" to GapSettingsActivity.ID_FORMATTING_MENU,
        "linkReplacements" to GapSettingsActivity.ID_LINK_REPLACEMENTS,
        "quickAttach" to GapSettingsActivity.ID_QUICK_ATTACH,
        "offlineStt" to GapSettingsActivity.ID_OFFLINE_STT,
        "cloudflareCredentials" to GapSettingsActivity.ID_CLOUDFLARE_CREDENTIALS,
        "unifiedPush" to GapSettingsActivity.ID_UNIFIED_PUSH,
        "updateCheckInterval" to GapSettingsActivity.ID_UPDATE_CHECK_INTERVAL,
        "disableTabletMode" to GapSettingsActivity.ID_DISABLE_TABLET_MODE,
        "webPublish" to GapSettingsActivity.ID_WEB_PUBLISH,
        "voiceTimecodes" to GapSettingsActivity.ID_VOICE_TIMECODES,
        "lastfm" to GapSettingsActivity.ID_LASTFM_LOGIN,
        "exportSettings" to GapSettingsActivity.ID_EXPORT_SETTINGS,
        "importSettings" to GapSettingsActivity.ID_IMPORT_SETTINGS,
        "resetLauncherShortcuts" to GapSettingsActivity.ID_RESET_LAUNCHER_SHORTCUTS,
    )

    @JvmStatic
    fun handleDeepLink(account: Int, uri: Uri): Boolean {
        val setKey = uri.getQueryParameter("set")?.trim()
        val itemKey = uri.getQueryParameter("item")?.trim()
        val getKey = uri.getQueryParameter("get")?.trim()
        val wantsList = uri.getQueryParameter("list") != null
        val openAfterSet = uri.getBooleanQueryParameter("open", false)

        if (setKey != null) {
            setOption(account, setKey, uri.getQueryParameter("value"))
            if (openAfterSet) {
                open(account, setKey)
            }
        }
        if (getKey != null) {
            dump(account, getKey)
        }
        if (wantsList) {
            dump(account, null)
        }
        if (itemKey != null) {
            open(account, itemKey)
        }
        if (setKey == null && getKey == null && !wantsList && itemKey == null) {
            open(account, null)
        }
        return true
    }

    @JvmStatic
    fun open(account: Int, itemKey: String?): Boolean {
        var itemId = 0
        if (itemKey != null) {
            itemId = resolveItemId(itemKey)
            if (itemId == 0) {
                FileLog.w("GapSettings: open $itemKey failed: unknown option")
                showErrorBulletin("Unknown gap setting: $itemKey")
            }
        }
        FileLog.d("GapSettings: open${if (itemKey != null && itemId != 0) " item=$itemKey" else ""}")

        val last = LaunchActivity.getSafeLastFragment()
        if (last is GapSettingsActivity && itemId != 0) {
            last.rehighlight(itemId)
            return true
        }
        val settings = if (itemId != 0) GapSettingsActivity().highlight(itemId) else GapSettingsActivity()
        if (last != null) {
            return last.presentFragment(settings)
        }
        val activity = LaunchActivity.instance ?: run {
            FileLog.w("GapSettings: no activity to open the screen")
            return false
        }
        activity.presentFragment(settings)
        return true
    }

    @JvmStatic
    fun setOption(account: Int, key: String, rawValue: String?): Boolean {
        if (!TEST_BUILD) {
            FileLog.w("GapSettings: set $key rejected on a non-test build")
            open(account, null)
            return false
        }
        val option = OPTIONS[key] ?: run {
            FileLog.w("GapSettings: set $key failed: unknown option")
            showErrorBulletin("Unknown gap setting: $key")
            return false
        }
        val value = try {
            if (rawValue == null && option is BoolOption) {
                option.apply(account, !option.read())
            } else {
                option.write(account, rawValue ?: throw IllegalArgumentException("missing value"))
            }
        } catch (e: Exception) {
            FileLog.w("GapSettings: set $key=$rawValue failed: ${e.message}")
            showErrorBulletin("Invalid value for gap setting $key: ${e.message ?: "invalid"}")
            return false
        }
        FileLog.d("GapSettings: set $key=$value")
        applyEffect(account, key, value)
        showDoneBulletin("Gap setting applied: $key = $value")
        return true
    }

    @JvmStatic
    fun dump(account: Int, filter: String?): Boolean {
        if (!TEST_BUILD) {
            FileLog.w("GapSettings: dump rejected on a non-test build")
            return false
        }
        val single = filter?.let { OPTIONS[it] }
        if (filter != null && single == null) {
            FileLog.w("GapSettings: get $filter failed: unknown option")
            showErrorBulletin("Unknown gap setting: $filter")
            return false
        }
        val options: Collection<Option> = single?.let { listOf(it) } ?: OPTIONS.values
        val builder = StringBuilder()
        builder.append("# GapSettings dump, filter=").append(filter ?: "all").append('\n')
        for (option in options) {
            val value = try {
                option.read()
            } catch (e: Exception) {
                "error: ${e.message}"
            }
            builder.append(option.key).append('=').append(value).append('\n')
        }
        val context = ApplicationLoader.applicationContext ?: run {
            FileLog.w("GapSettings: no context to write the dump")
            return false
        }
        return try {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, DUMP_FILE_NAME).writeText(builder.toString())
            FileLog.d("GapSettings: dumped ${options.size} option(s) to $DUMP_FILE_NAME" +
                (if (filter != null) " (filter=$filter)" else ""))
            true
        } catch (e: Exception) {
            FileLog.e(e)
            false
        }
    }

    @JvmStatic
    fun applyEffect(account: Int, key: String, value: Any?) {
        when (key) {
            "forceBlockScreenshots" ->
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.didSetPasscode, false)
            HIDE_NEWS_TAB ->
                NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.callTabsVisibleToggled)
            "unmutedOnTop" ->
                MessagesController.getInstance(account).sortDialogs(null)
            "hideAllChatsTab", "folderTabsStyle" ->
                NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.dialogFiltersUpdated)
            "showArchivedStickers" ->
                if (value == true) {
                    MediaDataController.getInstance(account).loadArchivedStickerSets()
                }
            "webSocketTransport", "webSocketDomain" ->
                ConnectionsManager.setWebSocketEnabled(
                    prefs().getBoolean("webSocketTransport", false),
                    prefs().getString("webSocketDomain", ""))
            "satelliteDataSaving" ->
                ApplicationLoader.setSatelliteDataSavingEnabled(value == true)
            "quickRepeatButton" ->
                QuickRepeat.invalidate()
            "disableMessageWidgets" ->
                MessageWidgets.onChanged()
        }
    }

    private fun resolveItemId(key: String): Int {
        return OPTIONS[key]?.itemId ?: NAV_ITEMS[key] ?: 0
    }

    private fun showDoneBulletin(text: String) {
        val fragment = LaunchActivity.getSafeLastFragment() ?: return
        if (BulletinFactory.canShowBulletin(fragment)) {
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.chats_infotip, text).show()
        }
    }

    private fun showErrorBulletin(text: String) {
        val fragment = LaunchActivity.getSafeLastFragment() ?: return
        BulletinFactory.of(fragment).createErrorBulletin(text).show()
    }
}
