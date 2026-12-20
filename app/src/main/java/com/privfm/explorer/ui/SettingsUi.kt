// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.privfm.explorer.R
import com.privfm.explorer.fs.SortMode
import com.privfm.explorer.shell.ShellManager
import com.privfm.explorer.shell.ShellMode
import com.privfm.explorer.util.AccentPreset
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.ArchiveOpenAction
import com.privfm.explorer.util.ListDensity
import com.privfm.explorer.util.GlassMode
import com.privfm.explorer.util.GlassParams
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.util.GlassShaderType
import com.privfm.explorer.util.ListFontScale
import com.privfm.explorer.util.SevenZMethodChoice
import com.privfm.explorer.util.SystemBarMode
import com.privfm.explorer.util.ThemeMode
import com.privfm.explorer.util.ViewMode

/**
 * 設定画面の組み立て(5.5.5)。
 *
 * tinted-glass-ui-philosophyの判断軸で、実物の設定UIの型(2階層・2行行・
 * 選択UIの3型・依存項目のグレーアウト)を翻訳したもの。素材・文言・XMLは
 * 流用せず、行はカードに分けず文脈の連続として並べ、境界は濃い罫線ではなく
 * 淡い面の差と余白で示す。長文の手順は「権限」分類の中だけに置く。
 */
object SettingsUi {

    enum class Category(val label: String) {
        GENERAL("一般"), APPEARANCE("表示"), LIST("一覧"),
        COMPRESSION("圧縮"), PERMISSION("権限"), OTHER("その他")
    }

    /** Activity側で実処理を持つ操作。スナップショットでは既定の無操作を使う */
    interface Actions {
        fun onCategory(category: Category?) {}
        fun onChanged() {}
        fun onBackup() {}
        fun onRestore() {}
        fun onClearBookmarks() {}
        fun onAdbPair(host: String, port: Int, code: String, status: (String) -> Unit) {}
        fun onAdbConnect(host: String, port: Int, status: (String) -> Unit) {}
        fun engineStatusText(): String = "接続状態を確認しています…"
        fun adbStatusText(): String = ""
    }

    private class Ctx(val context: Context, val actions: Actions) {
        val density: Float = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        fun color(res: Int): Int = GlassTheme.color(context, res)
    }

    fun build(context: Context, category: Category?, actions: Actions): View {
        val c = Ctx(context, actions)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(c.dp(20), c.dp(8), c.dp(20), c.dp(32))
        }
        when (category) {
            null -> buildTop(c, container)
            Category.GENERAL -> buildGeneral(c, container)
            Category.APPEARANCE -> buildAppearance(c, container)
            Category.LIST -> buildList(c, container)
            Category.COMPRESSION -> buildCompression(c, container)
            Category.PERMISSION -> buildPermission(c, container)
            Category.OTHER -> buildOther(c, container)
        }
        // 設定の項目名・値・見出しはガラス上の短い文字として
        // ハローを付ける。長文注記(note)はno_glowで除外(5.5.23)
        GlassTheme.applyOnGlassText(container)
        GlassTheme.applyAccentToView(container)
        return ScrollView(context).apply {
            tag = "glass_content"
            if (com.privfm.explorer.util.AccentPalette.current(context).isDefault) {
                setBackgroundResource(R.drawable.bg_content)
            } else {
                background = GlassTheme.contentDrawable(
                    context, com.privfm.explorer.util.AppPreferences.glassMode
                )
            }
            addView(
                container,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    // ---- 部品 ----

    /**
     * 行の状態表示(5.5.17)。android.R.drawable.list_selector_backgroundは
     * 旧Holoのフォーカス色(全面オレンジ/黄色)で、テーマカラーとも無関係に
     * 文字が読めなくなるため使わない。テーマカラーを薄く敷き、フォーカス
     * 時だけ細い枠で示す(SKILL 5: 現在地は光沢枠、ベタ塗りしない)。
     * ガラス表現の有無では変えない。
     */
    private fun rowBackground(c: Ctx): Drawable {
        val accent = AppPreferences.accentColor
        fun tinted(alpha: Int, strokeAlpha: Int = 0): GradientDrawable =
            GradientDrawable().apply {
                cornerRadius = c.dp(4).toFloat()
                setColor(
                    Color.argb(
                        alpha, Color.red(accent), Color.green(accent), Color.blue(accent)
                    )
                )
                if (strokeAlpha > 0) {
                    setStroke(
                        c.dp(1).coerceAtLeast(1),
                        Color.argb(
                            strokeAlpha,
                            Color.red(accent), Color.green(accent), Color.blue(accent)
                        )
                    )
                }
            }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), tinted(0x40))
            addState(
                intArrayOf(android.R.attr.state_focused),
                tinted(0x2E, strokeAlpha = 0xCC)
            )
            addState(intArrayOf(android.R.attr.state_hovered), tinted(0x26))
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
    }

    private fun divider(c: Ctx, parent: LinearLayout) {
        parent.addView(View(c.context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1
            )
            // 境界は線ではなく面の差で。区切りは意識に上らない濃さに留める
            setBackgroundColor(c.color(R.color.surface_variant))
            alpha = 0.55f
        })
    }

    private fun heading(c: Ctx, parent: LinearLayout, text: String) {
        parent.addView(TextView(c.context).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(c.color(R.color.text_secondary))
            setPadding(0, c.dp(20), 0, c.dp(4))
        })
    }

    private fun note(c: Ctx, parent: LinearLayout, text: String) {
        parent.addView(TextView(c.context).apply {
            tag = "no_glow" // 長文注記にはグロー付けない(SKILL 4-6)
            this.text = text
            textSize = 12f
            setTextColor(c.color(R.color.text_secondary))
            setPadding(0, c.dp(4), 0, c.dp(4))
        })
    }

    /**
     * 2行行: 項目名+現在値/一言説明。右端に任意の部品(スイッチ・色見本)。
     * 無効時は消さずに薄くして触れなくする(位置が安定し、依存が見える)。
     */
    private fun row(
        c: Ctx,
        parent: LinearLayout,
        title: String,
        summary: String,
        enabled: Boolean = true,
        trailing: View? = null,
        onClick: (() -> Unit)? = null
    ) {
        val row = LinearLayout(c.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = c.dp(60)
            // フォーカス枠が文字に触れないよう左右に余白を取る(5.5.17)
            setPadding(c.dp(12), c.dp(8), c.dp(12), c.dp(8))
            alpha = if (enabled) 1f else 0.42f
            if (onClick != null && enabled) {
                isClickable = true
                isFocusable = true
                background = rowBackground(c)
                setOnClickListener { onClick() }
            }
        }
        val texts = LinearLayout(c.context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(c.context).apply {
            text = title
            textSize = 16f
            setTextColor(c.color(R.color.text_primary))
        })
        if (summary.isNotEmpty()) {
            texts.addView(TextView(c.context).apply {
                text = summary
                textSize = 13f
                setTextColor(c.color(R.color.text_secondary))
            })
        }
        row.addView(texts)
        if (trailing != null) row.addView(trailing)
        parent.addView(row)
        divider(c, parent)
    }

    private fun switchRow(
        c: Ctx, parent: LinearLayout, title: String, summary: String,
        checked: Boolean, enabled: Boolean = true,
        onChange: (Boolean) -> Unit
    ) {
        val sw = MaterialSwitch(c.context).apply {
            isChecked = checked
            isEnabled = enabled
            contentDescription = title
            setOnCheckedChangeListener { _, value -> onChange(value) }
        }
        row(c, parent, title, summary, enabled, sw) {
            if (enabled) sw.isChecked = !sw.isChecked
        }
    }

    /** 選択行。タップで中央のラジオダイアログ(現在値に印、選ぶと即反映) */
    private fun <T> choiceRow(
        c: Ctx, parent: LinearLayout, title: String,
        entries: List<T>, labelOf: (T) -> String, current: () -> T,
        enabled: Boolean = true, summaryOf: ((T) -> String)? = null,
        onPick: (T) -> Unit
    ) {
        val cur = current()
        row(
            c, parent, title,
            summaryOf?.invoke(cur) ?: labelOf(cur),
            enabled
        ) {
            MaterialAlertDialogBuilder(c.context)
                .setTitle(title)
                .setSingleChoiceItems(
                    entries.map(labelOf).toTypedArray(),
                    entries.indexOf(current()).coerceAtLeast(0)
                ) { dialog, which ->
                    dialog.dismiss()
                    onPick(entries[which])
                    c.actions.onChanged()
                }
                .setNegativeButton("キャンセル", null)
                .show()
                .also { GlassTheme.applyToDialog(it) }
        }
    }

    /**
     * スライダー行(5.5.16、高度なガラスのパラメータ用)。
     * ドラッグ中は保存と値表示だけ行い、離したときにonChangedで面へ反映する
     * (ドラッグ中に画面を組み直すとつまみが飛ぶため)。
     */
    private fun sliderRow(
        c: Ctx, parent: LinearLayout, title: String, summary: String,
        value: Int, min: Int, max: Int, step: Int,
        enabled: Boolean = true,
        format: (Int) -> String,
        // 指定するとスライダーの直上に、ガラス面を模した帯へ短い文字を
        // 置いたプレビューを出し、ドラッグ中にその場で反映する(5.5.20)。
        // 文字グローのように設定画面自体では変化が見えない項目向け
        previewText: String? = null,
        onChange: (Int) -> Unit
    ) {
        val container = LinearLayout(c.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, c.dp(8), 0, c.dp(4))
            alpha = if (enabled) 1f else 0.42f
        }
        val header = LinearLayout(c.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(c.context).apply {
            text = title
            textSize = 16f
            setTextColor(c.color(R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        val valueView = TextView(c.context).apply {
            text = format(value)
            textSize = 14f
            setTextColor(c.color(R.color.text_secondary))
        }
        header.addView(valueView)
        container.addView(header)
        if (summary.isNotEmpty()) {
            container.addView(TextView(c.context).apply {
                text = summary
                textSize = 13f
                setTextColor(c.color(R.color.text_secondary))
            })
        }
        // プレビュー帯は前面ガラスの等価不透明色に枠の文字色を乗せ、
        // ドロワーやダイアログで実際に見える組み合わせをそのまま出す。
        // グローは本番と同じapplyCaptionGlowで付ける
        val preview = previewText?.let { label ->
            TextView(c.context).apply {
                text = label
                textSize = 16f
                setTextColor(c.color(R.color.text_on_chrome))
                setPadding(c.dp(16), c.dp(12), c.dp(16), c.dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = c.dp(6).toFloat()
                    setColor(c.color(R.color.glass_active_opaque))
                    setStroke(c.dp(1).coerceAtLeast(1), c.color(R.color.chrome_edge))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = c.dp(8)
                    bottomMargin = c.dp(4)
                }
                contentDescription = "文字グローのプレビュー"
                GlassTheme.applyCaptionGlow(this)
            }
        }
        if (preview != null) container.addView(preview)
        container.addView(Slider(c.context).apply {
            valueFrom = min.toFloat()
            valueTo = max.toFloat()
            stepSize = step.toFloat()
            isTickVisible = false
            this.value = value.coerceIn(min, max).toFloat()
            isEnabled = enabled
            contentDescription = title
            setLabelFormatter { format(it.toInt()) }
            addOnChangeListener { _, newValue, fromUser ->
                if (fromUser) {
                    valueView.text = format(newValue.toInt())
                    onChange(newValue.toInt())
                    // 保存済みの新しい値でプレビューへ即時反映する
                    if (preview != null) GlassTheme.applyCaptionGlow(preview)
                }
            }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}
                override fun onStopTrackingTouch(slider: Slider) {
                    c.actions.onChanged()
                }
            })
        })
        parent.addView(container)
        divider(c, parent)
    }

    /** 色見本(自前描画の丸)。枠は光源側を明るく、影側を落とす */
    private fun swatch(c: Ctx, color: Int): View = View(c.context).apply {
        val size = c.dp(26)
        layoutParams = LinearLayout.LayoutParams(size, size).apply {
            marginStart = c.dp(12)
        }
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(c.dp(1), c.color(R.color.chrome_edge))
        }
        contentDescription = "色見本"
    }

    /** 色選択行。ダイアログは色見本付きリスト */
    private fun colorChoiceRow(
        c: Ctx, parent: LinearLayout, title: String,
        current: AccentPreset?, allowDefault: Boolean, defaultLabel: String,
        onPick: (AccentPreset?) -> Unit
    ) {
        val options: List<AccentPreset?> =
            (if (allowDefault) listOf(null) else emptyList()) + AccentPreset.entries
        val currentLabel = current?.label ?: defaultLabel
        val trailing = if (current != null) swatch(c, current.color) else null
        row(c, parent, title, currentLabel, true, trailing) {
            val list = LinearLayout(c.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(c.dp(8), c.dp(8), c.dp(8), c.dp(8))
            }
            val dialog = MaterialAlertDialogBuilder(c.context)
                .setTitle(title)
                .setView(ScrollView(c.context).apply { addView(list) })
                .setNegativeButton("キャンセル", null)
                .create()
            for (option in options) {
                val item = LinearLayout(c.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = c.dp(52)
                    setPadding(c.dp(12), 0, c.dp(12), 0)
                    isClickable = true
                    isFocusable = true
                    background = rowBackground(c)
                    setOnClickListener {
                        dialog.dismiss()
                        onPick(option)
                        c.actions.onChanged()
                    }
                }
                if (option != null) {
                    item.addView(swatch(c, option.color).apply {
                        (layoutParams as LinearLayout.LayoutParams).marginStart = 0
                        (layoutParams as LinearLayout.LayoutParams).marginEnd = c.dp(14)
                    })
                } else {
                    item.addView(View(c.context).apply {
                        layoutParams = LinearLayout.LayoutParams(c.dp(26), c.dp(26)).apply {
                            marginEnd = c.dp(14)
                        }
                    })
                }
                item.addView(TextView(c.context).apply {
                    text = (option?.label ?: defaultLabel) +
                        if (option == current) "  ●" else ""
                    textSize = 16f
                    setTextColor(c.color(R.color.text_primary))
                })
                list.addView(item)
            }
            dialog.show()
            GlassTheme.applyToDialog(dialog)
        }
    }

    // ---- トップ(分類リストだけ。目的は現在値の要約で先に見せる) ----

    private fun buildTop(c: Ctx, parent: LinearLayout) {
        fun categoryRow(category: Category, summary: String) {
            row(c, parent, category.label, summary) { c.actions.onCategory(category) }
        }
        val confirms = listOfNotNull(
            if (AppPreferences.confirmBeforeDelete) "削除" else null,
            if (AppPreferences.confirmBeforeOverwrite) "上書き" else null,
            if (AppPreferences.confirmBeforeCancel) "中止" else null
        ).joinToString("・").ifEmpty { "なし" }
        categoryRow(
            Category.GENERAL,
            "アーカイブ: ${AppPreferences.archiveOpenAction.label} / 確認: $confirms"
        )
        categoryRow(
            Category.APPEARANCE,
            "${AppPreferences.themeMode.label} / " +
                (if (AppPreferences.customAccentColor != 0) "カスタム色"
                else AppPreferences.accentPreset.label) +
                " / ${AppPreferences.glassMode.label}"
        )
        categoryRow(
            Category.LIST,
            "${AppPreferences.viewMode.label} / ${AppPreferences.listDensity.label} / " +
                "並び: ${AppPreferences.sortMode.label}${if (AppPreferences.sortAscending) "↑" else "↓"}"
        )
        categoryRow(
            Category.COMPRESSION,
            "既定: ${compressFormatLabel(AppPreferences.compressDefaultFormat)} / " +
                "レベル${levelLabel(AppPreferences.compressDefaultLevel)}"
        )
        categoryRow(Category.PERMISSION, "シェル: ${shellModeLabel(ShellManager.preferredMode)}")
        categoryRow(Category.OTHER, "バックアップ / ブックマーク ${AppPreferences.safBookmarks.size}件")
    }

    // ---- 一般 ----

    private fun buildGeneral(c: Ctx, parent: LinearLayout) {
        choiceRow(
            c, parent, "アーカイブを開く動作",
            ArchiveOpenAction.entries, { it.label }, { AppPreferences.archiveOpenAction }
        ) { AppPreferences.archiveOpenAction = it }
        switchRow(
            c, parent, "削除前に確認する", "削除の前に確認ダイアログを出す",
            AppPreferences.confirmBeforeDelete
        ) { AppPreferences.confirmBeforeDelete = it }
        switchRow(
            c, parent, "上書き前に確認する", "同名ファイルがあるとき確認する",
            AppPreferences.confirmBeforeOverwrite
        ) { AppPreferences.confirmBeforeOverwrite = it }
        switchRow(
            c, parent, "中止前に確認する", "実行中の処理を止める前に確認する",
            AppPreferences.confirmBeforeCancel
        ) { AppPreferences.confirmBeforeCancel = it }
        switchRow(
            c, parent, "操作メニューを下からのシートで出す", "オフでは画面中央のダイアログ",
            AppPreferences.useBottomSheetMenus
        ) { AppPreferences.useBottomSheetMenus = it }
    }

    // ---- 表示 ----

    private fun buildAppearance(c: Ctx, parent: LinearLayout) {
        choiceRow(
            c, parent, "テーマ",
            ThemeMode.entries, { it.label }, { AppPreferences.themeMode }
        ) { picked ->
            AppPreferences.themeMode = picked
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                when (picked) {
                    ThemeMode.SYSTEM ->
                        androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                    ThemeMode.LIGHT -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                    ThemeMode.DARK -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                }
            )
        }
        colorChoiceRow(
            c, parent, "テーマカラー",
            AppPreferences.accentPreset, allowDefault = false, defaultLabel = ""
        ) { picked ->
            if (picked != null) {
                AppPreferences.accentPreset = picked
                AppPreferences.customAccentColor = 0
            }
        }
        // カスタム色は16進入力。空で確定すると固定色へ戻る
        val custom = AppPreferences.customAccentColor
        row(
            c, parent, "カスタムテーマカラー",
            if (custom != 0) String.format("#%06X", custom and 0xFFFFFF) else "未設定(固定色を使う)",
            true,
            if (custom != 0) swatch(c, custom) else null
        ) {
            val input = EditText(c.context).apply {
                hint = "#RRGGBB"
                if (custom != 0) setText(String.format("#%06X", custom and 0xFFFFFF))
            }
            MaterialAlertDialogBuilder(c.context)
                .setTitle("カスタムテーマカラー")
                .setMessage("16進カラーコードを入力してください。空で確定すると固定色に戻ります。")
                .setView(input)
                .setPositiveButton("適用") { _, _ ->
                    val text = input.text.toString().trim()
                    if (text.isEmpty()) {
                        AppPreferences.customAccentColor = 0
                    } else {
                        try {
                            AppPreferences.customAccentColor = android.graphics.Color.parseColor(
                                if (text.startsWith("#")) text else "#$text"
                            )
                        } catch (e: Exception) {
                            Toast.makeText(c.context, "カラーコードが不正です", Toast.LENGTH_SHORT).show()
                        }
                    }
                    c.actions.onChanged()
                }
                .setNegativeButton("キャンセル", null)
                .show()
                .also { GlassTheme.applyToDialog(it) }
        }
        choiceRow(
            c, parent, "ガラス表現",
            GlassMode.entries, { it.label }, { AppPreferences.glassMode },
            summaryOf = { "${it.label}。${it.summary}" }
        ) {
            AppPreferences.glassMode = it
            c.actions.onChanged()
        }
        // 高度なガラスオプション: シェーダーの種類(描画基盤の選択)。
        // 高度なガラスでないときは従属項目としてグレーアウトする
        heading(c, parent, "高度なガラスオプション")
        val sdk = android.os.Build.VERSION.SDK_INT
        choiceRow(
            c, parent, "シェーダーの種類",
            GlassShaderType.entries, { it.label }, { AppPreferences.glassShaderType },
            enabled = AppPreferences.glassMode == GlassMode.ADVANCED,
            summaryOf = {
                if (it.isSupported(sdk)) {
                    "${it.label}。${it.summary}"
                } else {
                    "${it.label}。この端末は未対応のため" +
                        "${it.effective(sdk).label}で描画します"
                }
            }
        ) {
            AppPreferences.glassShaderType = it
            c.actions.onChanged()
        }
        // 高度なガラスのパラメータ(5.5.16)。既定値は5.5.15の固定値そのまま。
        // 高度なガラスでないときは従属項目としてグレーアウトする
        val glassEnabled = AppPreferences.glassMode == GlassMode.ADVANCED
        val gp = AppPreferences.glassParams
        note(
            c, parent,
            "以下のパラメータは高度なガラスだけに効きます。既定値が標準の見た目です。" +
                "ぼかし・屈折・面取り・色収差は背後像のある面(ドロワー等)で効き、" +
                "RenderEffect経路では面取りと色収差は効きません。"
        )
        fun percent(v: Int) = "$v%"
        fun deciDp(v: Int) = String.format(java.util.Locale.US, "%.1fdp", v / 10f)
        sliderRow(
            c, parent, "ティントの濃さ", "面の色の濃さ。既定100%",
            gp.alphaPercent, 0, 200, 5, glassEnabled, ::percent
        ) { AppPreferences.glassParams = AppPreferences.glassParams.copy(alphaPercent = it) }
        sliderRow(
            c, parent, "ぼかし", "背後像のぼかし半径。既定4.0dp",
            gp.blurDeciDp, 0, 120, 2, glassEnabled, ::deciDp
        ) { AppPreferences.glassParams = AppPreferences.glassParams.copy(blurDeciDp = it) }
        sliderRow(
            c, parent, "彩度", "背後像の彩度。100%で等倍、既定135%",
            gp.saturationPercent, 0, 250, 5, glassEnabled, ::percent
        ) {
            AppPreferences.glassParams =
                AppPreferences.glassParams.copy(saturationPercent = it)
        }
        sliderRow(
            c, parent, "屈折の強さ", "縁で背後像がずれる量。既定100%",
            gp.refractionPercent, 0, 300, 5, glassEnabled, ::percent
        ) {
            AppPreferences.glassParams =
                AppPreferences.glassParams.copy(refractionPercent = it)
        }
        sliderRow(
            c, parent, "面取りの幅", "屈折する縁の帯の幅。既定12.0dp",
            gp.bevelDeciDp, 0, 300, 5, glassEnabled, ::deciDp
        ) { AppPreferences.glassParams = AppPreferences.glassParams.copy(bevelDeciDp = it) }
        sliderRow(
            c, parent, "色収差", "縁で色が分かれる広がり。既定100%",
            gp.chromaticPercent, 0, 300, 5, glassEnabled, ::percent
        ) {
            AppPreferences.glassParams =
                AppPreferences.glassParams.copy(chromaticPercent = it)
        }
        sliderRow(
            c, parent, "フレネル", "縁の白み。既定100%",
            gp.fresnelPercent, 0, 300, 5, glassEnabled, ::percent
        ) { AppPreferences.glassParams = AppPreferences.glassParams.copy(fresnelPercent = it) }
        sliderRow(
            c, parent, "吸収", "ティント色への寄り(Beer-Lambert)。既定100%",
            gp.absorptionPercent, 0, 300, 5, glassEnabled, ::percent
        ) {
            AppPreferences.glassParams =
                AppPreferences.glassParams.copy(absorptionPercent = it)
        }
        sliderRow(
            c, parent, "光沢", "上端の艶。既定100%",
            gp.sheenPercent, 0, 300, 5, glassEnabled, ::percent
        ) { AppPreferences.glassParams = AppPreferences.glassParams.copy(sheenPercent = it) }
        sliderRow(
            c, parent, "文字グロー", "ガラス上の短い文字のハロー。既定100%",
            gp.haloPercent, 0, 300, 5, glassEnabled, ::percent,
            previewText = "プレビュー　新規フォルダ　貼り付け"
        ) { AppPreferences.glassParams = AppPreferences.glassParams.copy(haloPercent = it) }
        row(
            c, parent, "ガラスパラメータをリセット",
            if (gp == GlassParams.DEFAULT) "現在は既定値です" else "すべて既定値へ戻す",
            enabled = glassEnabled && gp != GlassParams.DEFAULT
        ) {
            AppPreferences.resetGlassParams()
            c.actions.onChanged()
        }
        switchRow(
            c, parent, "Material You(Dynamic Color)", "壁紙色を優先する。再起動後に反映",
            AppPreferences.dynamicColor
        ) { AppPreferences.dynamicColor = it }
        choiceRow(
            c, parent, "システムバーのアイコン",
            SystemBarMode.entries, { it.label }, { AppPreferences.systemBarMode }
        ) {
            AppPreferences.systemBarMode = it
            c.actions.onChanged()
        }
        colorChoiceRow(
            c, parent, "フォルダの色",
            AppPreferences.folderColorPreset, allowDefault = true, defaultLabel = "テーマカラーに従う"
        ) { AppPreferences.folderColorPreset = it }
        colorChoiceRow(
            c, parent, "背景の色味",
            AppPreferences.backgroundTintPreset, allowDefault = true, defaultLabel = "既定"
        ) { AppPreferences.backgroundTintPreset = it }
        switchRow(
            c, parent, "作成ボタンを表示する", "右下の＋ボタン。オフでも右メニューから作成できる",
            AppPreferences.fabVisible
        ) {
            AppPreferences.fabVisible = it
            c.actions.onChanged()
        }
        switchRow(
            c, parent, "作成ボタンを半透明にする", "一覧の上に重なる部分を見通しやすくする",
            AppPreferences.fabTranslucent, enabled = AppPreferences.fabVisible
        ) { AppPreferences.fabTranslucent = it }
        switchRow(
            c, parent, "アニメーション", "一覧の更新などの動き",
            AppPreferences.animationsEnabled
        ) { AppPreferences.animationsEnabled = it }
    }

    // ---- 一覧 ----

    private fun buildList(c: Ctx, parent: LinearLayout) {
        choiceRow(
            c, parent, "表示形式",
            ViewMode.entries, { it.label }, { AppPreferences.viewMode }
        ) { AppPreferences.viewMode = it }
        choiceRow(
            c, parent, "密度",
            ListDensity.entries, { it.label }, { AppPreferences.listDensity }
        ) { AppPreferences.listDensity = it }
        choiceRow(
            c, parent, "文字サイズ",
            ListFontScale.entries, { it.label }, { AppPreferences.listFontScale }
        ) { AppPreferences.listFontScale = it }
        choiceRow(
            c, parent, "並び替えの基準",
            SortMode.entries, { it.label }, { AppPreferences.sortMode }
        ) { AppPreferences.sortMode = it }
        switchRow(
            c, parent, "昇順で並べる", "オフでは降順",
            AppPreferences.sortAscending
        ) { AppPreferences.sortAscending = it }
        switchRow(
            c, parent, "隠しファイルを表示する", "ドットで始まる名前のファイル",
            AppPreferences.showHiddenFiles
        ) { AppPreferences.showHiddenFiles = it }
        switchRow(
            c, parent, "「..」行を表示する", "一覧の先頭から上のフォルダへ戻る行",
            AppPreferences.showParentEntry
        ) { AppPreferences.showParentEntry = it }
        switchRow(
            c, parent, "画像サムネイルを表示する", "読み取れる画像だけ。ほかはアイコン",
            AppPreferences.showThumbnails
        ) { AppPreferences.showThumbnails = it }
        switchRow(
            c, parent, "スクロールつまみを常時表示する", "長い一覧での現在位置の目安",
            AppPreferences.fastScrollThumb
        ) { AppPreferences.fastScrollThumb = it }

        heading(c, parent, "表示項目")
        switchRow(c, parent, "サイズ", "行の右下に表示", AppPreferences.showSize) {
            AppPreferences.showSize = it
        }
        switchRow(c, parent, "日時", "名前の下に表示", AppPreferences.showDate) {
            AppPreferences.showDate = it
            c.actions.onChanged()
        }
        switchRow(
            c, parent, "時刻も表示する", "日時に時刻を付ける",
            AppPreferences.showTime, enabled = AppPreferences.showDate
        ) { AppPreferences.showTime = it }
        switchRow(c, parent, "権限", "名前の下に表示", AppPreferences.showPermissions) {
            AppPreferences.showPermissions = it
        }
        switchRow(c, parent, "所有者", "名前の下に表示", AppPreferences.showOwner) {
            AppPreferences.showOwner = it
        }
    }

    // ---- 圧縮 ----

    private val compressFormats = listOf(
        "ZIP" to "ZIP (.zip)", "SEVEN_Z" to "7z (.7z)", "TAR" to "TAR (.tar)",
        "TAR_GZ" to "TAR.GZ (.tar.gz)", "TAR_BZ2" to "TAR.BZ2 (.tar.bz2)",
        "TAR_XZ" to "TAR.XZ (.tar.xz)"
    )

    private fun compressFormatLabel(name: String): String =
        compressFormats.firstOrNull { it.first == name }?.second ?: "ZIP (.zip)"

    private fun levelLabel(level: Int): String = when (level) {
        -1 -> "標準"; 0 -> "無圧縮"; 1 -> "最速"; 3 -> "高速"; 6 -> "標準(6)"; 9 -> "最高"
        else -> level.toString()
    }

    private fun buildCompression(c: Ctx, parent: LinearLayout) {
        note(c, parent, "圧縮ダイアログの初期値です。その場で変えることもできます。")
        choiceRow(
            c, parent, "既定の形式",
            compressFormats.map { it.first }, { compressFormatLabel(it) },
            { AppPreferences.compressDefaultFormat }
        ) { AppPreferences.compressDefaultFormat = it }
        val levels = listOf(-1, 0, 1, 3, 6, 9)
        choiceRow(
            c, parent, "既定の圧縮レベル",
            levels, { levelLabel(it) }, { AppPreferences.compressDefaultLevel },
            enabled = AppPreferences.compressDefaultFormat != "TAR",
            summaryOf = {
                if (AppPreferences.compressDefaultFormat == "TAR") "TARは無圧縮のため無効"
                else levelLabel(it)
            }
        ) { AppPreferences.compressDefaultLevel = it }
        choiceRow(
            c, parent, "7zの圧縮方式",
            SevenZMethodChoice.entries, { it.label }, { AppPreferences.sevenZMethod },
            enabled = AppPreferences.compressDefaultFormat == "SEVEN_Z",
            summaryOf = {
                if (AppPreferences.compressDefaultFormat == "SEVEN_Z") it.label
                else "既定の形式が7zのときに使う"
            }
        ) { AppPreferences.sevenZMethod = it }
        val charsets = listOf("UTF-8", "Shift_JIS", "EUC-JP", "ISO-8859-1")
        choiceRow(
            c, parent, "ファイル名の文字コード",
            charsets, { it }, { AppPreferences.compressCharset },
            summaryOf = { "$it(ZIP/TAR作成時)" }
        ) { AppPreferences.compressCharset = it }
        val encryptions = listOf(
            "NONE" to "なし", "AES256" to "AES-256(ZIP/7z)",
            "ZIP_CRYPTO" to "ZipCrypto(ZIPのみ・弱い)"
        )
        choiceRow(
            c, parent, "既定の暗号化",
            encryptions.map { it.first },
            { name -> encryptions.first { it.first == name }.second },
            { AppPreferences.compressDefaultEncryption },
            summaryOf = { name ->
                encryptions.first { it.first == name }.second +
                    if (name == "NONE") "" else "。パスワードは作成時に入力"
            }
        ) { AppPreferences.compressDefaultEncryption = it }
        val splits = listOf(0L, 10L * 1024 * 1024, 100L * 1024 * 1024, 700L * 1024 * 1024)
        choiceRow(
            c, parent, "既定の分割サイズ",
            splits,
            { if (it == 0L) "分割しない" else "${it / 1024 / 1024}MBごと" },
            { AppPreferences.compressDefaultSplitBytes }
        ) { AppPreferences.compressDefaultSplitBytes = it }
        switchRow(
            c, parent, "圧縮後に元ファイルを削除する", "作成ダイアログの初期状態",
            AppPreferences.compressDeleteAfterDefault
        ) { AppPreferences.compressDeleteAfterDefault = it }
    }

    // ---- 権限 ----

    private fun shellModeLabel(mode: ShellMode): String = when (mode) {
        ShellMode.AUTO -> "自動 (Shizuku > Root > ADB > 通常)"
        ShellMode.SHIZUKU -> "Shizukuを強制使用"
        ShellMode.ROOT -> "Rootを強制使用"
        ShellMode.ADB -> "ADB(ワイヤレスデバッグ)を強制使用"
        ShellMode.NORMAL -> "通常権限のみ"
    }

    private fun buildPermission(c: Ctx, parent: LinearLayout) {
        choiceRow(
            c, parent, "使用するシェルエンジン",
            ShellMode.entries, { shellModeLabel(it) }, { ShellManager.preferredMode }
        ) { ShellManager.preferredMode = it }
        row(c, parent, "接続状態", c.actions.engineStatusText())

        heading(c, parent, "ADB(ワイヤレスデバッグ)")
        val adbEnabled = ShellManager.preferredMode == ShellMode.ADB ||
            ShellManager.preferredMode == ShellMode.AUTO
        note(
            c, parent,
            if (adbEnabled) {
                "Shizukuアプリ不要でADB(shell)権限を使う機能です。端末の「開発者向けオプション > " +
                    "ワイヤレスデバッグ」を有効にし、以下の手順で設定してください。"
            } else {
                "シェルエンジンが「自動」または「ADB」のときに使えます。"
            }
        )
        val statusView = TextView(c.context).apply {
            tag = "no_glow"
            text = c.actions.adbStatusText()
            textSize = 12f
            setTextColor(c.color(R.color.text_secondary))
            setPadding(0, c.dp(8), 0, c.dp(8))
        }
        fun input(hint: String, value: String, number: Boolean = false): EditText =
            EditText(c.context).apply {
                this.hint = hint
                setText(value)
                isEnabled = adbEnabled
                alpha = if (adbEnabled) 1f else 0.42f
                inputType = if (number) {
                    android.text.InputType.TYPE_CLASS_NUMBER
                } else {
                    android.text.InputType.TYPE_CLASS_TEXT
                }
                setTextColor(c.color(R.color.text_primary))
            }
        fun actionButton(label: String, onClick: () -> Unit): Button =
            Button(c.context).apply {
                text = label
                isEnabled = adbEnabled
                alpha = if (adbEnabled) 1f else 0.42f
                setOnClickListener { onClick() }
            }

        heading(c, parent, "① ペア設定(初回のみ)")
        note(
            c, parent,
            "ワイヤレスデバッグ画面の「ペア設定コードによるデバイスのペア設定」を開き、" +
                "表示されたIP・ポート・6桁のコードをここに入力してください。"
        )
        val pairHost = input("ペア設定用IPアドレス (例: 192.168.1.10)", "")
        val pairPort = input("ペア設定用ポート番号", "", number = true)
        val pairCode = input("6桁のペア設定コード", "", number = true)
        parent.addView(pairHost); parent.addView(pairPort); parent.addView(pairCode)
        parent.addView(actionButton("ペア設定する") {
            val host = pairHost.text.toString().trim()
            val port = pairPort.text.toString().trim().toIntOrNull()
            val code = pairCode.text.toString().trim()
            if (host.isEmpty() || port == null || port !in 1..65535 || code.isEmpty()) {
                Toast.makeText(
                    c.context, "IPアドレス・ポート・ペア設定コードを正しく入力してください",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                statusView.text = "ペア設定中…"
                c.actions.onAdbPair(host, port, code) { statusView.text = it }
            }
        })

        heading(c, parent, "② 接続")
        note(
            c, parent,
            "ペア設定完了後、ワイヤレスデバッグ画面の上部に表示されているIPアドレスと" +
                "ポート(ペア設定用とは別の番号)を入力してください。"
        )
        val hostInput = input("接続用IPアドレス (例: 192.168.1.10)", AppPreferences.adbHost)
        val portInput = input(
            "接続用ポート番号",
            if (AppPreferences.adbPort > 0) AppPreferences.adbPort.toString() else "",
            number = true
        )
        parent.addView(hostInput); parent.addView(portInput)
        parent.addView(actionButton("接続テスト") {
            val host = hostInput.text.toString().trim()
            val port = portInput.text.toString().trim().toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) {
                Toast.makeText(
                    c.context, "IPアドレスとポート番号を正しく入力してください",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                statusView.text = "接続中…"
                c.actions.onAdbConnect(host, port) { statusView.text = it }
            }
        })
        parent.addView(statusView)
    }

    // ---- その他 ----

    private fun buildOther(c: Ctx, parent: LinearLayout) {
        row(c, parent, "設定をバックアップする", "JSONファイルへ書き出す(ADB接続先とブックマークは含まない)") {
            c.actions.onBackup()
        }
        row(c, parent, "設定を復元する", "バックアップしたJSONを読み込む") {
            c.actions.onRestore()
        }
        val count = AppPreferences.safBookmarks.size
        row(
            c, parent, "外部ストレージのブックマークをすべて削除",
            "現在${count}件", enabled = count > 0
        ) { c.actions.onClearBookmarks() }
        val version = try {
            c.context.packageManager.getPackageInfo(c.context.packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        row(c, parent, "バージョン", version ?: "?")
    }
}
