// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.util

import android.content.Context
import android.content.SharedPreferences
import com.privfm.explorer.fs.SortMode
import com.privfm.explorer.shell.ShellMode

/**
 * アプリの設定値をSharedPreferencesへ永続化する。
 *
 * 以前は [com.privfm.explorer.shell.ShellManager] の優先モードなどが単なる
 * メモリ上の変数で、アプリを再起動すると毎回「自動判定」に戻ってしまっていた。
 * 一般的なファイルマネージャー(Amaze File Manager等)と同様、ユーザーが選んだ
 * 設定は再起動後も維持されるべきなので、ここに集約して永続化する。
 */
object AppPreferences {

    private const val PREFS_NAME = "privfm_prefs"
    private const val KEY_SHELL_MODE = "shell_mode"
    private const val KEY_SHOW_HIDDEN = "show_hidden_files"
    private const val KEY_CONFIRM_DELETE = "confirm_before_delete"
    private const val KEY_SORT_MODE = "sort_mode"
    private const val KEY_SORT_ASCENDING = "sort_ascending"
    private const val KEY_BOTTOM_SHEET_MENUS = "bottom_sheet_menus"
    private const val KEY_SAF_BOOKMARKS = "saf_bookmarks"
    private const val KEY_ADB_HOST = "adb_host"
    private const val KEY_ADB_PORT = "adb_port"
    private const val KEY_GLASS_EFFECT = "glass_effect"
    private const val KEY_GLASS_MODE = "glass_mode"
    private const val KEY_GLASS_SHADER_TYPE = "glass_shader_type"
    // 高度なガラスのパラメータ(5.5.16)。整数保存でバックアップへ乗せる
    private const val KEY_GLASS_ALPHA = "glass_param_alpha_percent"
    private const val KEY_GLASS_BLUR = "glass_param_blur_decidp"
    private const val KEY_GLASS_SATURATION = "glass_param_saturation_percent"
    private const val KEY_GLASS_REFRACTION = "glass_param_refraction_percent"
    private const val KEY_GLASS_BEVEL = "glass_param_bevel_decidp"
    private const val KEY_GLASS_CHROMATIC = "glass_param_chromatic_percent"
    private const val KEY_GLASS_FRESNEL = "glass_param_fresnel_percent"
    private const val KEY_GLASS_ABSORPTION = "glass_param_absorption_percent"
    private const val KEY_GLASS_SHEEN = "glass_param_sheen_percent"
    private const val KEY_GLASS_HALO = "glass_param_halo_percent"
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    private const val KEY_SYSTEM_BAR = "system_bar_mode"
    // 外観カスタマイズ(5.6.0で入れて5.5.1で戻したものを、構造はそのままに復活)。
    // キー名は当時のままなので、保存済み設定があればそのまま引き継ぐ
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_ACCENT_PRESET = "accent_preset"
    private const val KEY_CUSTOM_ACCENT = "custom_accent_color"
    private const val KEY_DENSITY = "list_density"
    private const val KEY_FONT_SCALE = "list_font_scale"
    private const val KEY_VIEW_MODE = "view_mode"
    private const val KEY_SHOW_SIZE = "show_size"
    private const val KEY_SHOW_DATE = "show_date"
    private const val KEY_SHOW_PERMISSIONS = "show_permissions"
    private const val KEY_SHOW_OWNER = "show_owner"
    // 設定UI改善(5.5.5)で追加。既定はすべて従来の挙動と同一
    private const val KEY_CONFIRM_OVERWRITE = "confirm_before_overwrite"
    private const val KEY_CONFIRM_CANCEL = "confirm_before_cancel"
    private const val KEY_ARCHIVE_OPEN_ACTION = "archive_open_action"
    private const val KEY_COMPRESS_FORMAT = "compress_default_format"
    private const val KEY_COMPRESS_LEVEL = "compress_default_level"
    private const val KEY_COMPRESS_ENCRYPTION = "compress_default_encryption"
    private const val KEY_COMPRESS_SPLIT = "compress_default_split_bytes"
    private const val KEY_COMPRESS_CHARSET = "compress_charset"
    private const val KEY_SEVEN_Z_METHOD = "seven_z_method"
    private const val KEY_COMPRESS_DELETE_AFTER = "compress_delete_after_default"
    private const val KEY_SHOW_PARENT_ENTRY = "show_parent_entry"
    private const val KEY_SHOW_THUMBNAILS = "show_thumbnails"
    private const val KEY_FAST_SCROLL = "fast_scroll_thumb"
    private const val KEY_SHOW_TIME = "show_time"
    private const val KEY_FOLDER_COLOR = "folder_color_preset"
    private const val KEY_BACKGROUND_TINT = "background_tint_preset"
    private const val KEY_FAB_VISIBLE = "fab_visible"
    private const val KEY_FAB_TRANSLUCENT = "fab_translucent"
    private const val KEY_ANIMATIONS = "animations_enabled"

    private var prefsOrNull: SharedPreferences? = null
    private var initialized = false

    private val prefs: SharedPreferences
        get() = prefsOrNull
            ?: throw IllegalStateException("AppPreferences.init() が呼ばれていません")

    fun init(context: Context) {
        if (initialized) return
        prefsOrNull = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        initialized = true
    }

    private fun safeBoolean(key: String, default: Boolean): Boolean =
        try { prefs.getBoolean(key, default) } catch (e: ClassCastException) { default }

    private fun safeInt(key: String, default: Int): Int =
        try { prefs.getInt(key, default) } catch (e: ClassCastException) { default }

    private fun safeString(key: String, default: String?): String? =
        try { prefs.getString(key, default) } catch (e: ClassCastException) { default }

    var shellMode: ShellMode
        get() = ShellMode.entries.find { it.name == safeString(KEY_SHELL_MODE, null) } ?: ShellMode.AUTO
        set(value) = prefs.edit().putString(KEY_SHELL_MODE, value.name).apply()

    /** ドットファイル(隠しファイル)を一覧に表示するかどうか。デフォルトは非表示 */
    var showHiddenFiles: Boolean
        get() = safeBoolean(KEY_SHOW_HIDDEN, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_HIDDEN, value).apply()

    /** 削除前に確認ダイアログを出すかどうか。デフォルトはON(誤操作防止) */
    var confirmBeforeDelete: Boolean
        get() = safeBoolean(KEY_CONFIRM_DELETE, true)
        set(value) = prefs.edit().putBoolean(KEY_CONFIRM_DELETE, value).apply()

    var sortMode: SortMode
        get() = SortMode.entries.find { it.name == safeString(KEY_SORT_MODE, null) } ?: SortMode.NAME
        set(value) = prefs.edit().putString(KEY_SORT_MODE, value.name).apply()

    var sortAscending: Boolean
        get() = safeBoolean(KEY_SORT_ASCENDING, true)
        set(value) = prefs.edit().putBoolean(KEY_SORT_ASCENDING, value).apply()

    /**
     * ファイル操作メニューをボトムシート(下からせり出す形)で出すか、
     * 従来のダイアログ(画面中央)で出すか。どちらが好みかは人によるため、
     * 開発者の好みを一方的に押し付けず設定項目として選べるようにする。
     * デフォルトはFossify File Manager/Files by Google等、近年の主要な
     * ファイルマネージャーで一般的なボトムシートに合わせている。
     */
    var useBottomSheetMenus: Boolean
        get() = safeBoolean(KEY_BOTTOM_SHEET_MENUS, true)
        set(value) = prefs.edit().putBoolean(KEY_BOTTOM_SHEET_MENUS, value).apply()

    /**
     * SAF(`ACTION_OPEN_DOCUMENT_TREE`)経由で追加した「外部ストレージ」のブックマーク。
     * 名前・パスをURLエンコードしてタブ区切りで保存するため、タブや改行を
     * 含む名前でも壊れない。旧形式(生のタブ区切り)も読み取れる。
     */
    var safBookmarks: List<Pair<String, String>>
        get() = safeString(KEY_SAF_BOOKMARKS, "")
            .orEmpty()
            .lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val parts = line.split("\t", limit = 2)
                if (parts.size == 2) {
                    decodeBookmarkPart(parts[0]) to decodeBookmarkPart(parts[1])
                } else {
                    null
                }
            }
            .toList()
        set(value) {
            val serialized = value.joinToString("\n") {
                "${encodeBookmarkPart(it.first)}\t${encodeBookmarkPart(it.second)}"
            }
            prefs.edit().putString(KEY_SAF_BOOKMARKS, serialized).apply()
        }

    private fun encodeBookmarkPart(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    private fun decodeBookmarkPart(value: String): String =
        try {
            java.net.URLDecoder.decode(value, "UTF-8")
        } catch (e: Exception) {
            value
        }

    fun addSafBookmark(name: String, path: String) {
        val current = safBookmarks
        if (current.any { it.second == path }) return
        safBookmarks = current + (name to path)
    }

    fun removeSafBookmark(path: String) {
        safBookmarks = safBookmarks.filterNot { it.second == path }
    }

    fun clearSafBookmarks() {
        safBookmarks = emptyList()
    }

    /**
     * ガラス表現の3択(5.5.7)。既定は従来の見た目そのままの軽量ガラス。
     * 旧オン/オフキーだけがある場合は、オン=軽量、オフ=なしへ移行する。
     * 書き込み時は旧キーも同期し、旧版へ戻しても破綻しないようにする。
     */
    var glassMode: GlassMode
        get() {
            val stored = safeString(KEY_GLASS_MODE, null)
            GlassMode.entries.find { it.name == stored }?.let { return it }
            return if (safeBoolean(KEY_GLASS_EFFECT, true)) GlassMode.LIGHT else GlassMode.NONE
        }
        set(value) {
            val editor = prefs.edit()
            editor.putString(KEY_GLASS_MODE, value.name)
            editor.putBoolean(KEY_GLASS_EFFECT, value != GlassMode.NONE)
            editor.apply()
        }

    /**
     * 高度なガラスのシェーダーの種類(5.5.11)。既定は自動で、
     * API水準に応じた従来のフォールバック順そのまま。
     * 高度なガラス以外では使われない従属設定。
     */
    var glassShaderType: GlassShaderType
        get() = GlassShaderType.entries.find {
            it.name == safeString(KEY_GLASS_SHADER_TYPE, null)
        } ?: GlassShaderType.AUTO
        set(value) {
            val editor = prefs.edit()
            editor.putString(KEY_GLASS_SHADER_TYPE, value.name)
            editor.apply()
        }

    /**
     * 高度なガラスのパラメータ(5.5.16)。既定は5.5.15の固定値そのまま。
     * 軽量ガラス・ガラスなしには効かない。
     */
    var glassParams: GlassParams
        get() = GlassParams(
            alphaPercent = safeInt(KEY_GLASS_ALPHA, GlassParams.DEFAULT_ALPHA_PERCENT),
            blurDeciDp = safeInt(KEY_GLASS_BLUR, GlassParams.DEFAULT_BLUR_DECI_DP),
            saturationPercent = safeInt(
                KEY_GLASS_SATURATION, GlassParams.DEFAULT_SATURATION_PERCENT
            ),
            refractionPercent = safeInt(
                KEY_GLASS_REFRACTION, GlassParams.DEFAULT_REFRACTION_PERCENT
            ),
            bevelDeciDp = safeInt(KEY_GLASS_BEVEL, GlassParams.DEFAULT_BEVEL_DECI_DP),
            chromaticPercent = safeInt(
                KEY_GLASS_CHROMATIC, GlassParams.DEFAULT_CHROMATIC_PERCENT
            ),
            fresnelPercent = safeInt(KEY_GLASS_FRESNEL, GlassParams.DEFAULT_FRESNEL_PERCENT),
            absorptionPercent = safeInt(
                KEY_GLASS_ABSORPTION, GlassParams.DEFAULT_ABSORPTION_PERCENT
            ),
            sheenPercent = safeInt(KEY_GLASS_SHEEN, GlassParams.DEFAULT_SHEEN_PERCENT),
            haloPercent = safeInt(KEY_GLASS_HALO, GlassParams.DEFAULT_HALO_PERCENT)
        ).clamped()
        set(value) {
            val v = value.clamped()
            prefs.edit()
                .putInt(KEY_GLASS_ALPHA, v.alphaPercent)
                .putInt(KEY_GLASS_BLUR, v.blurDeciDp)
                .putInt(KEY_GLASS_SATURATION, v.saturationPercent)
                .putInt(KEY_GLASS_REFRACTION, v.refractionPercent)
                .putInt(KEY_GLASS_BEVEL, v.bevelDeciDp)
                .putInt(KEY_GLASS_CHROMATIC, v.chromaticPercent)
                .putInt(KEY_GLASS_FRESNEL, v.fresnelPercent)
                .putInt(KEY_GLASS_ABSORPTION, v.absorptionPercent)
                .putInt(KEY_GLASS_SHEEN, v.sheenPercent)
                .putInt(KEY_GLASS_HALO, v.haloPercent)
                .apply()
        }

    /** 高度なガラスのパラメータだけを既定へ戻す */
    fun resetGlassParams() {
        prefs.edit()
            .remove(KEY_GLASS_ALPHA).remove(KEY_GLASS_BLUR).remove(KEY_GLASS_SATURATION)
            .remove(KEY_GLASS_REFRACTION).remove(KEY_GLASS_BEVEL).remove(KEY_GLASS_CHROMATIC)
            .remove(KEY_GLASS_FRESNEL).remove(KEY_GLASS_ABSORPTION).remove(KEY_GLASS_SHEEN)
            .remove(KEY_GLASS_HALO)
            .apply()
    }

    /** 旧オン/オフ参照の互換。ガラスが何らか有効かどうか */
    val glassEffect: Boolean
        get() = glassMode != GlassMode.NONE

    /**
     * Material You(Dynamic Color)。既定はオフ。
     * ティントを単一トークンから派生させるガラスの方針と衝突するため、
     * 有効化した場合もMaterial部品の色ロールだけが壁紙色になる。
     */
    var dynamicColor: Boolean
        get() = safeBoolean(KEY_DYNAMIC_COLOR, false)
        set(value) = prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()

    /**
     * Shizukuを使わず、ADB(Wireless debugging)へ直接接続するためのホスト/ポート。
     * 端末の「開発者向けオプション > ワイヤレスデバッグ」画面に表示される値を
     * ユーザー自身が入力する想定(詳細は[com.privfm.explorer.shell.AdbShell]を参照)。
     */
    var adbHost: String
        get() = safeString(KEY_ADB_HOST, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_ADB_HOST, value).apply()

    var adbPort: Int
        get() = safeInt(KEY_ADB_PORT, 0)
        set(value) = prefs.edit().putInt(KEY_ADB_PORT, value).apply()

    /** システムバーアイコンの明暗(5.8.0)。自動は背景輝度(テーマの明暗)で決める */
    var themeMode: ThemeMode
        get() = ThemeMode.entries.find { it.name == safeString(KEY_THEME_MODE, null) } ?: ThemeMode.SYSTEM
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value.name).apply()

    var accentPreset: AccentPreset
        get() = AccentPreset.entries.find { it.name == safeString(KEY_ACCENT_PRESET, null) }
            ?: AccentPreset.BLUE
        set(value) = prefs.edit().putString(KEY_ACCENT_PRESET, value.name).apply()

    /** カスタムアクセント色(ARGB)。0なら未設定でプリセットを使う */
    var customAccentColor: Int
        get() = safeInt(KEY_CUSTOM_ACCENT, 0)
        set(value) = prefs.edit().putInt(KEY_CUSTOM_ACCENT, value).apply()

    /** 現在のアクセント色。カスタムがあればそれ、無ければプリセット */
    val accentColor: Int
        get() = if (customAccentColor != 0) customAccentColor else accentPreset.color

    /** 既定(青・カスタムなし)かどうか。既定ではテーマの色をそのまま使う */
    val isDefaultAccent: Boolean
        get() = customAccentColor == 0 && accentPreset == AccentPreset.BLUE

    var listDensity: ListDensity
        get() = ListDensity.entries.find { it.name == safeString(KEY_DENSITY, null) }
            ?: ListDensity.STANDARD
        set(value) = prefs.edit().putString(KEY_DENSITY, value.name).apply()

    var listFontScale: ListFontScale
        get() = ListFontScale.entries.find { it.name == safeString(KEY_FONT_SCALE, null) }
            ?: ListFontScale.NORMAL
        set(value) = prefs.edit().putString(KEY_FONT_SCALE, value.name).apply()

    var viewMode: ViewMode
        get() = ViewMode.entries.find { it.name == safeString(KEY_VIEW_MODE, null) } ?: ViewMode.LIST
        set(value) = prefs.edit().putString(KEY_VIEW_MODE, value.name).apply()

    var showSize: Boolean
        get() = safeBoolean(KEY_SHOW_SIZE, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_SIZE, value).apply()

    var showDate: Boolean
        get() = safeBoolean(KEY_SHOW_DATE, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_DATE, value).apply()

    var showPermissions: Boolean
        get() = safeBoolean(KEY_SHOW_PERMISSIONS, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_PERMISSIONS, value).apply()

    var showOwner: Boolean
        get() = safeBoolean(KEY_SHOW_OWNER, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_OWNER, value).apply()

    var systemBarMode: SystemBarMode
        get() = SystemBarMode.entries.find { it.name == safeString(KEY_SYSTEM_BAR, null) }
            ?: SystemBarMode.AUTO
        set(value) = prefs.edit().putString(KEY_SYSTEM_BAR, value.name).apply()
    /** 上書き前に確認するか。既定はON(従来どおり) */
    var confirmBeforeOverwrite: Boolean
        get() = safeBoolean(KEY_CONFIRM_OVERWRITE, true)
        set(value) = prefs.edit().putBoolean(KEY_CONFIRM_OVERWRITE, value).apply()

    /** 実行中処理の中止前に確認するか。既定はOFF(従来どおり即中止) */
    var confirmBeforeCancel: Boolean
        get() = safeBoolean(KEY_CONFIRM_CANCEL, false)
        set(value) = prefs.edit().putBoolean(KEY_CONFIRM_CANCEL, value).apply()

    /** アーカイブをタップしたときの既定動作。既定はメニュー(従来どおり) */
    var archiveOpenAction: ArchiveOpenAction
        get() = ArchiveOpenAction.entries.find { it.name == safeString(KEY_ARCHIVE_OPEN_ACTION, null) }
            ?: ArchiveOpenAction.MENU
        set(value) = prefs.edit().putString(KEY_ARCHIVE_OPEN_ACTION, value.name).apply()

    // ---- 圧縮の既定値(作成ダイアログの初期値) ----
    var compressDefaultFormat: String
        get() = safeString(KEY_COMPRESS_FORMAT, "ZIP") ?: "ZIP"
        set(value) = prefs.edit().putString(KEY_COMPRESS_FORMAT, value).apply()

    var compressDefaultLevel: Int
        get() = safeInt(KEY_COMPRESS_LEVEL, -1)
        set(value) = prefs.edit().putInt(KEY_COMPRESS_LEVEL, value).apply()

    var compressDefaultEncryption: String
        get() = safeString(KEY_COMPRESS_ENCRYPTION, "NONE") ?: "NONE"
        set(value) = prefs.edit().putString(KEY_COMPRESS_ENCRYPTION, value).apply()

    var compressDefaultSplitBytes: Long
        get() = try { prefs.getLong(KEY_COMPRESS_SPLIT, 0L) } catch (e: ClassCastException) { 0L }
        set(value) = prefs.edit().putLong(KEY_COMPRESS_SPLIT, value).apply()

    /** アーカイブ内ファイル名の文字コード(ZIP/TAR作成時) */
    var compressCharset: String
        get() = safeString(KEY_COMPRESS_CHARSET, "UTF-8") ?: "UTF-8"
        set(value) = prefs.edit().putString(KEY_COMPRESS_CHARSET, value).apply()

    var sevenZMethod: SevenZMethodChoice
        get() = SevenZMethodChoice.entries.find { it.name == safeString(KEY_SEVEN_Z_METHOD, null) }
            ?: SevenZMethodChoice.LZMA2
        set(value) = prefs.edit().putString(KEY_SEVEN_Z_METHOD, value.name).apply()

    var compressDeleteAfterDefault: Boolean
        get() = safeBoolean(KEY_COMPRESS_DELETE_AFTER, false)
        set(value) = prefs.edit().putBoolean(KEY_COMPRESS_DELETE_AFTER, value).apply()

    // ---- 一覧 ----
    var showParentEntry: Boolean
        get() = safeBoolean(KEY_SHOW_PARENT_ENTRY, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_PARENT_ENTRY, value).apply()

    /** 画像サムネイル。既定はOFF(従来のアイコン表示) */
    var showThumbnails: Boolean
        get() = safeBoolean(KEY_SHOW_THUMBNAILS, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_THUMBNAILS, value).apply()

    /** スクロールつまみの常時表示。既定はOFF */
    var fastScrollThumb: Boolean
        get() = safeBoolean(KEY_FAST_SCROLL, false)
        set(value) = prefs.edit().putBoolean(KEY_FAST_SCROLL, value).apply()

    /** 日時表示に時刻を含めるか(日時表示が前提)。既定はON(従来の書式) */
    var showTime: Boolean
        get() = safeBoolean(KEY_SHOW_TIME, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_TIME, value).apply()

    // ---- 外観の追加 ----
    /** フォルダ色。nullならテーマカラーに従う(従来) */
    var folderColorPreset: AccentPreset?
        get() = AccentPreset.entries.find { it.name == safeString(KEY_FOLDER_COLOR, null) }
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_FOLDER_COLOR) else putString(KEY_FOLDER_COLOR, value.name)
        }.apply()

    /** 背景ティント。nullなら既定の環境光グラデーション */
    var backgroundTintPreset: AccentPreset?
        get() = AccentPreset.entries.find { it.name == safeString(KEY_BACKGROUND_TINT, null) }
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_BACKGROUND_TINT) else putString(KEY_BACKGROUND_TINT, value.name)
        }.apply()

    var fabVisible: Boolean
        get() = safeBoolean(KEY_FAB_VISIBLE, true)
        set(value) = prefs.edit().putBoolean(KEY_FAB_VISIBLE, value).apply()

    var fabTranslucent: Boolean
        get() = safeBoolean(KEY_FAB_TRANSLUCENT, false)
        set(value) = prefs.edit().putBoolean(KEY_FAB_TRANSLUCENT, value).apply()

    var animationsEnabled: Boolean
        get() = safeBoolean(KEY_ANIMATIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_ANIMATIONS, value).apply()

    /**
     * 設定のバックアップ(JSON)。ADB接続先とブックマークは端末固有のため含めない。
     * 復元は既知キーのみを型チェックして取り込む。
     */
    fun exportSettingsJson(): String {
        val obj = org.json.JSONObject()
        obj.put("app", "PrivFileManager")
        obj.put("version", 1)
        val values = org.json.JSONObject()
        for ((key, value) in prefs.all) {
            if (key == KEY_ADB_HOST || key == KEY_ADB_PORT || key == KEY_SAF_BOOKMARKS) continue
            when (value) {
                is Boolean, is Int, is Long, is String -> values.put(key, value)
            }
        }
        obj.put("values", values)
        return obj.toString(2)
    }

    /** 復元できた項目数を返す。形式が違う場合は例外 */
    fun importSettingsJson(json: String): Int {
        val obj = org.json.JSONObject(json)
        require(obj.optString("app") == "PrivFileManager") { "PrivFileManagerの設定ファイルではありません" }
        val values = obj.getJSONObject("values")
        val editor = prefs.edit()
        var count = 0
        val keys = values.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == KEY_ADB_HOST || key == KEY_ADB_PORT || key == KEY_SAF_BOOKMARKS) continue
            if (key !in KNOWN_KEYS) continue
            when (val value = values.get(key)) {
                is Boolean -> { editor.putBoolean(key, value); count++ }
                is Int -> { editor.putInt(key, value); count++ }
                is Long -> { editor.putLong(key, value); count++ }
                is String -> { editor.putString(key, value); count++ }
            }
        }
        editor.apply()
        return count
    }

    private val KNOWN_KEYS: Set<String> = setOf(
        KEY_SHELL_MODE, KEY_SHOW_HIDDEN, KEY_CONFIRM_DELETE, KEY_SORT_MODE,
        KEY_SORT_ASCENDING, KEY_BOTTOM_SHEET_MENUS, KEY_GLASS_EFFECT, KEY_GLASS_MODE, KEY_GLASS_SHADER_TYPE, KEY_GLASS_ALPHA, KEY_GLASS_BLUR, KEY_GLASS_SATURATION,
        KEY_GLASS_REFRACTION, KEY_GLASS_BEVEL, KEY_GLASS_CHROMATIC, KEY_GLASS_FRESNEL,
        KEY_GLASS_ABSORPTION, KEY_GLASS_SHEEN, KEY_GLASS_HALO,
        KEY_DYNAMIC_COLOR,
        KEY_SYSTEM_BAR, KEY_THEME_MODE, KEY_ACCENT_PRESET, KEY_CUSTOM_ACCENT, KEY_DENSITY,
        KEY_FONT_SCALE, KEY_VIEW_MODE, KEY_SHOW_SIZE, KEY_SHOW_DATE, KEY_SHOW_PERMISSIONS,
        KEY_SHOW_OWNER, KEY_CONFIRM_OVERWRITE, KEY_CONFIRM_CANCEL, KEY_ARCHIVE_OPEN_ACTION,
        KEY_COMPRESS_FORMAT, KEY_COMPRESS_LEVEL, KEY_COMPRESS_ENCRYPTION, KEY_COMPRESS_SPLIT,
        KEY_COMPRESS_CHARSET, KEY_SEVEN_Z_METHOD, KEY_COMPRESS_DELETE_AFTER,
        KEY_SHOW_PARENT_ENTRY, KEY_SHOW_THUMBNAILS, KEY_FAST_SCROLL, KEY_SHOW_TIME,
        KEY_FOLDER_COLOR, KEY_BACKGROUND_TINT, KEY_FAB_VISIBLE, KEY_FAB_TRANSLUCENT,
        KEY_ANIMATIONS
    )

}

enum class ArchiveOpenAction(val label: String) {
    MENU("メニューを表示"), BROWSE("中身を閲覧"), EXTRACT_HERE("ここに展開")
}

enum class SevenZMethodChoice(val label: String) {
    LZMA2("LZMA2(標準)"), LZMA("LZMA"), COPY("無圧縮(Copy)")
}

enum class SystemBarMode(val label: String) {
    AUTO("自動(背景に合わせる)"),
    DARK_ICONS("暗色アイコン(明るい背景用)"),
    LIGHT_ICONS("明色アイコン(暗い背景用)")
}

enum class ThemeMode(val label: String) {
    SYSTEM("システム"), LIGHT("ライト"), DARK("ダーク")
}

enum class AccentPreset(val label: String, val color: Int) {
    BLUE("青", 0xFF1F6FEB.toInt()),
    TEAL("ティール", 0xFF0E7C86.toInt()),
    GREEN("緑", 0xFF1E7A3C.toInt()),
    ORANGE("オレンジ", 0xFFB45F06.toInt()),
    RED("赤", 0xFFB4233A.toInt()),
    PURPLE("紫", 0xFF6D4AC8.toInt()),
    PINK("ピンク", 0xFFC2437B.toInt()),
    GRAY("グレー", 0xFF4B5563.toInt())
}

/** 一覧行の高さ。既定の標準は現行の72dp */
enum class ListDensity(val label: String, val rowHeightDp: Int) {
    COMPACT("コンパクト", 56), STANDARD("標準", 72), SPACIOUS("ゆったり", 88)
}

/** 一覧の文字サイズ。既定の標準は現行の名前17sp */
enum class ListFontScale(val label: String, val nameSp: Float, val metaSp: Float) {
    SMALL("小", 15f, 10f), NORMAL("標準", 17f, 11f), LARGE("大", 19f, 12f)
}

enum class ViewMode(val label: String) {
    LIST("一覧"), GRID("グリッド")
}

/** ガラス表現(5.5.7)。高度なガラスはAPI水準で実装が変わり、未対応では軽量へ縮退する */
enum class GlassMode(val label: String, val summary: String) {
    NONE("ガラスなし", "不透明な面。透けだけを消し、色と光の線は変えない"),
    LIGHT("軽量なガラス", "半透明+グラデーション+ハイライト。全API水準で動く"),
    ADVANCED("高度なガラス", "ぼかしと反射を足す。古いAndroidでは軽量へ自動で縮退")
}

/**
 * 高度なガラスのシェーダーの種類(5.5.11)。描画基盤の選択で、味付けではない。
 * 端末が対応していない種類を選んだ場合は、その端末で使える最も近い経路へ落とす。
 */
enum class GlassShaderType(val label: String, val summary: String, val minApi: Int) {
    AUTO("自動", "端末に合わせて自動で選ぶ(既定)", 0),
    AGSL("AGSL", "RuntimeShaderで描く。Android 13(API 33)以降", 33),
    RENDER_EFFECT("RenderEffect", "ぼかしと彩度を合成する。Android 12(API 31)以降", 31),
    OPENGL("OpenGL", "GLSLでオフスクリーン描画する後方互換。全API水準", 0);

    /** このAPI水準で実際に使う経路。AUTOは従来のフォールバック順そのまま */
    fun effective(sdkInt: Int): GlassShaderType = when (this) {
        AUTO -> when {
            sdkInt >= 33 -> AGSL
            sdkInt >= 31 -> RENDER_EFFECT
            else -> OPENGL
        }
        AGSL -> when {
            sdkInt >= 33 -> AGSL
            sdkInt >= 31 -> RENDER_EFFECT
            else -> OPENGL
        }
        RENDER_EFFECT -> if (sdkInt >= 31) RENDER_EFFECT else OPENGL
        OPENGL -> OPENGL
    }

    /** 選んだ種類がこの端末でそのまま使えるか(AUTOは常に使える扱い) */
    fun isSupported(sdkInt: Int): Boolean = sdkInt >= minApi
}
