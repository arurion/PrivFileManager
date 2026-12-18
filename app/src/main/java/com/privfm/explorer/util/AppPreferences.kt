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
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_COLOR_SOURCE = "color_source"
    private const val KEY_ACCENT_PRESET = "accent_preset"
    private const val KEY_CUSTOM_ACCENT = "custom_accent_color"
    private const val KEY_DENSITY = "list_density"
    private const val KEY_FONT_SCALE = "list_font_scale"
    private const val KEY_VIEW_MODE = "view_mode"
    private const val KEY_SHOW_SIZE = "show_size"
    private const val KEY_SHOW_DATE = "show_date"
    private const val KEY_SHOW_PERMISSIONS = "show_permissions"
    private const val KEY_SHOW_OWNER = "show_owner"
    private const val KEY_BOTTOM_BAR = "bottom_action_bar"
    private const val KEY_BOTTOM_ORDER = "bottom_bar_order"
    private const val KEY_TOOLBAR_SORT = "toolbar_sort"
    private const val KEY_TOOLBAR_NEW = "toolbar_new"
    private const val KEY_TOOLBAR_PASTE = "toolbar_paste"
    private const val KEY_TOOLBAR_SELECTION = "toolbar_selection"
    private const val KEY_SYSTEM_BAR = "system_bar_mode"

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

    /** ガラス効果(半透明の枠と本体)。任意の見た目で、既定はオフ */
    var glassEffect: Boolean
        get() = safeBoolean(KEY_GLASS_EFFECT, false)
        set(value) = prefs.edit().putBoolean(KEY_GLASS_EFFECT, value).apply()

    /**
     * Material You(Dynamic Color)。既定はオフ。
     * ティントを単一トークンから派生させるガラスの方針と衝突するため、
     * 有効化した場合もMaterial部品の色ロールだけが壁紙色になる。
     */
    var dynamicColor: Boolean
        get() = safeBoolean(KEY_DYNAMIC_COLOR, false)
        set(value) = prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()


    var themeMode: ThemeMode
        get() = ThemeMode.entries.find { it.name == safeString(KEY_THEME_MODE, null) } ?: ThemeMode.SYSTEM
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value.name).apply()

    /**
     * テーマカラーの出どころ。未設定時は旧Dynamic Color設定を引き継ぎ、
     * それも無ければシステム(Dynamic Color)を既定にする。固定色を強制しない。
     */
    var colorSource: ColorSource
        get() = ColorSource.entries.find { it.name == safeString(KEY_COLOR_SOURCE, null) }
            ?: if (prefs.contains(KEY_DYNAMIC_COLOR) && !dynamicColor) ColorSource.PRESET
               else ColorSource.SYSTEM_DYNAMIC
        set(value) = prefs.edit().putString(KEY_COLOR_SOURCE, value.name).apply()

    var accentPreset: AccentPreset
        get() = AccentPreset.entries.find { it.name == safeString(KEY_ACCENT_PRESET, null) }
            ?: AccentPreset.BLUE
        set(value) = prefs.edit().putString(KEY_ACCENT_PRESET, value.name).apply()

    /** カスタムアクセント色(ARGB)。既定は青 */
    var customAccentColor: Int
        get() = safeInt(KEY_CUSTOM_ACCENT, 0xFF1F6FEB.toInt())
        set(value) = prefs.edit().putInt(KEY_CUSTOM_ACCENT, value or 0xFF000000.toInt()).apply()

    /** 現在のアクセント色(プリセット/カスタム時)。Dynamic時は種色として使わない */
    val accentColor: Int
        get() = if (colorSource == ColorSource.CUSTOM) customAccentColor else accentPreset.color

    var listDensity: ListDensity
        get() = ListDensity.entries.find { it.name == safeString(KEY_DENSITY, null) }
            ?: ListDensity.COMPACT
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
        get() = safeBoolean(KEY_SHOW_DATE, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_DATE, value).apply()

    var showPermissions: Boolean
        get() = safeBoolean(KEY_SHOW_PERMISSIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_PERMISSIONS, value).apply()

    var showOwner: Boolean
        get() = safeBoolean(KEY_SHOW_OWNER, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_OWNER, value).apply()

    /** 下部アクションバー(上へ/貼り付け/新規/並び替え/選択など)。既定オン */
    var bottomActionBar: Boolean
        get() = safeBoolean(KEY_BOTTOM_BAR, true)
        set(value) = prefs.edit().putBoolean(KEY_BOTTOM_BAR, value).apply()

    var bottomBarOrder: BottomBarOrder
        get() = BottomBarOrder.entries.find { it.name == safeString(KEY_BOTTOM_ORDER, null) }
            ?: BottomBarOrder.STANDARD
        set(value) = prefs.edit().putString(KEY_BOTTOM_ORDER, value.name).apply()

    var toolbarShowSort: Boolean
        get() = safeBoolean(KEY_TOOLBAR_SORT, true)
        set(value) = prefs.edit().putBoolean(KEY_TOOLBAR_SORT, value).apply()

    var toolbarShowNew: Boolean
        get() = safeBoolean(KEY_TOOLBAR_NEW, true)
        set(value) = prefs.edit().putBoolean(KEY_TOOLBAR_NEW, value).apply()

    var toolbarShowPaste: Boolean
        get() = safeBoolean(KEY_TOOLBAR_PASTE, true)
        set(value) = prefs.edit().putBoolean(KEY_TOOLBAR_PASTE, value).apply()

    var toolbarShowSelection: Boolean
        get() = safeBoolean(KEY_TOOLBAR_SELECTION, true)
        set(value) = prefs.edit().putBoolean(KEY_TOOLBAR_SELECTION, value).apply()

    /** システムバーアイコンの明暗。自動は背景輝度(テーマの明暗)で決める */
    var systemBarMode: SystemBarMode
        get() = SystemBarMode.entries.find { it.name == safeString(KEY_SYSTEM_BAR, null) }
            ?: SystemBarMode.AUTO
        set(value) = prefs.edit().putString(KEY_SYSTEM_BAR, value.name).apply()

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
}

enum class ThemeMode(val label: String) {
    SYSTEM("システム"), LIGHT("ライト"), DARK("ダーク")
}

enum class ColorSource(val label: String) {
    SYSTEM_DYNAMIC("システム (Dynamic Color)"),
    PRESET("固定色から選択"),
    CUSTOM("カスタム色")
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

enum class ListDensity(val label: String) {
    COMPACT("コンパクト"), COMFORTABLE("標準"), SPACIOUS("ゆったり")
}

enum class ListFontScale(val label: String, val nameSp: Float, val metaSp: Float) {
    SMALL("小", 14f, 11f), NORMAL("標準", 15f, 12f), LARGE("大", 17f, 13f)
}

enum class ViewMode(val label: String) {
    LIST("一覧"), GRID("グリッド")
}

enum class BottomBarOrder(val label: String) {
    STANDARD("標準"), CREATE_FIRST("作成優先"), SELECT_FIRST("選択優先")
}

enum class SystemBarMode(val label: String) {
    AUTO("自動(背景に合わせる)"),
    DARK_ICONS("暗色アイコン(明るい背景用)"),
    LIGHT_ICONS("明色アイコン(暗い背景用)")
}
