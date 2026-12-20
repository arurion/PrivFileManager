// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import com.privfm.explorer.R
import com.privfm.explorer.fs.SortMode
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.GlassDrawable
import com.privfm.explorer.util.GlassMode
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.util.ViewMode

/**
 * 表示＆ソート統合パネルの中身。操作は即時反映し、パネルは閉じない。
 *
 * トリガーはヘッダー右側のレイアウトボタンなので、出現も上側
 * (ボタン直下のポップオーバー)に合わせる。以前は下から出るシートで、
 * 「上を押したのに下から出てくる」不一致があった。
 */
object ViewSortPanel {

    fun build(
        context: Context,
        sortMode: SortMode,
        sortAscending: Boolean,
        onHiddenChanged: (Boolean) -> Unit,
        onSortChanged: (SortMode, Boolean) -> Unit,
        onViewModeChanged: (ViewMode) -> Unit,
        backdrop: Bitmap? = null,
        backdropOriginX: Float = 0f,
        backdropOriginY: Float = 0f
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        var currentSort = sortMode
        var currentAscending = sortAscending
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(16))
            if (AppPreferences.glassMode == GlassMode.ADVANCED && GlassTheme.advancedSupported) {
                background = GlassDrawable(
                    context, GlassDrawable.Variant.PANEL,
                    backdrop = backdrop,
                    backdropOriginX = backdropOriginX,
                    backdropOriginY = backdropOriginY
                )
            } else {
                background = if (com.privfm.explorer.util.AccentPalette.current(context).isDefault) {
                    androidx.core.content.ContextCompat.getDrawable(
                        context, R.drawable.bg_panel_popup
                    )
                } else {
                    GlassTheme.panelDrawable(context)
                }
            }
            elevation = dp(
                if (AppPreferences.glassMode == GlassMode.ADVANCED) 8 else 12
            ).toFloat()
        }
        val headings = mutableListOf<TextView>()
        fun heading(text: String) = TextView(context).apply {
            this.text = text
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
            if (AppPreferences.glassMode == GlassMode.ADVANCED) {
                setTextColor(
                    androidx.core.content.ContextCompat.getColor(
                        context, R.color.text_on_chrome
                    )
                )
            }
        }.also { headings += it }
        fun choiceRow(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
            val group = RadioGroup(context).apply { orientation = RadioGroup.HORIZONTAL }
            labels.forEachIndexed { index, label ->
                group.addView(RadioButton(context).apply {
                    text = label
                    id = index + 1
                    isChecked = index == selected
                    if (AppPreferences.glassMode == GlassMode.ADVANCED) {
                        setTextColor(
                            androidx.core.content.ContextCompat.getColor(
                                context, R.color.text_primary
                            )
                        )
                    }
                })
            }
            group.setOnCheckedChangeListener { _, checkedId -> onPick(checkedId - 1) }
            layout.addView(group)
        }
        layout.addView(heading("表示形式"))
        val viewModes = ViewMode.entries
        choiceRow(
            viewModes.map { it.label },
            viewModes.indexOf(AppPreferences.viewMode).coerceAtLeast(0)
        ) { picked ->
            AppPreferences.viewMode = viewModes[picked]
            onViewModeChanged(viewModes[picked])
        }
        layout.addView(
            MaterialSwitch(context).apply {
                text = "隠しファイルを表示"
                isChecked = AppPreferences.showHiddenFiles
                if (AppPreferences.glassMode == GlassMode.ADVANCED) {
                    setTextColor(
                        androidx.core.content.ContextCompat.getColor(
                            context, R.color.text_primary
                        )
                    )
                }
                setOnCheckedChangeListener { _, checked ->
                    AppPreferences.showHiddenFiles = checked
                    onHiddenChanged(checked)
                }
            }
        )
        layout.addView(heading("並び順"))
        val sortModes = listOf(SortMode.NAME, SortMode.SIZE, SortMode.DATE_MODIFIED, SortMode.TYPE)
        choiceRow(
            sortModes.map { it.label },
            sortModes.indexOf(currentSort).coerceAtLeast(0)
        ) { picked ->
            currentSort = sortModes[picked]
            onSortChanged(currentSort, currentAscending)
        }
        choiceRow(listOf("昇順", "降順"), if (currentAscending) 0 else 1) { picked ->
            currentAscending = picked == 0
            onSortChanged(currentSort, currentAscending)
        }
        if (AppPreferences.glassMode == GlassMode.ADVANCED) {
            // 見出し・ラジオ・スイッチの短いラベル全般にハローを付ける
            // (HTMLプロトタイプの .on-glass-text と同じ線引き)
            GlassTheme.applyOnGlassText(layout)
            GlassTheme.applyAccentToView(layout)
        }
        return layout
    }
}
