// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.privfm.explorer.databinding.ActivitySettingsBinding
import com.privfm.explorer.shell.AdbShell
import com.privfm.explorer.shell.RootShell
import com.privfm.explorer.shell.ShellMode
import com.privfm.explorer.shell.ShellManager
import com.privfm.explorer.shell.ShizukuShell
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.util.AccentPreset
import com.privfm.explorer.util.ListDensity
import com.privfm.explorer.util.ListFontScale
import com.privfm.explorer.util.SystemBarMode
import com.privfm.explorer.util.ThemeMode
import com.privfm.explorer.util.ViewMode
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        GlassTheme.apply(this)
        setSupportActionBar(binding.settingsToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        when (ShellManager.preferredMode) {
            ShellMode.AUTO -> binding.modeAuto.isChecked = true
            ShellMode.SHIZUKU -> binding.modeShizuku.isChecked = true
            ShellMode.ROOT -> binding.modeRoot.isChecked = true
            ShellMode.ADB -> binding.modeAdb.isChecked = true
            ShellMode.NORMAL -> binding.modeNormal.isChecked = true
        }
        updateAdbGroupVisibility(ShellManager.preferredMode)
        updateEngineStatus()
        updateBookmarkStatus()
        binding.adbStatusView.text = when {
            AdbShell.isConnected() -> "接続中です"
            AdbShell.isConfigured() -> "接続先が保存されています(未接続)。接続テストで接続できます"
            else -> "未設定です"
        }

        binding.modeRadioGroup.setOnCheckedChangeListener { _, checkedId ->
            val newMode = when (checkedId) {
                binding.modeShizuku.id -> ShellMode.SHIZUKU
                binding.modeRoot.id -> ShellMode.ROOT
                binding.modeAdb.id -> ShellMode.ADB
                binding.modeNormal.id -> ShellMode.NORMAL
                else -> ShellMode.AUTO
            }
            ShellManager.preferredMode = newMode
            updateAdbGroupVisibility(newMode)
            updateEngineStatus()
        }

        binding.adbHostInput.setText(AppPreferences.adbHost)
        binding.adbPortInput.setText(if (AppPreferences.adbPort > 0) AppPreferences.adbPort.toString() else "")

        binding.adbPairButton.setOnClickListener {
            val host = binding.adbPairHostInput.text.toString().trim()
            val port = binding.adbPairPortInput.text.toString().trim().toIntOrNull()
            val code = binding.adbPairCodeInput.text.toString().trim()
            if (host.isEmpty() || port == null || port !in 1..65535 || code.isEmpty()) {
                Toast.makeText(this, "IPアドレス・ポート・ペア設定コードを正しく入力してください", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.adbStatusView.text = "ペア設定中…"
            setAdbButtonsEnabled(false)
            lifecycleScope.launch(Dispatchers.IO) {
                val result = AdbShell.pair(this@SettingsActivity, host, port, code)
                withContext(Dispatchers.Main) {
                    setAdbButtonsEnabled(true)
                    result.onSuccess {
                        binding.adbStatusView.text = "ペア設定に成功しました。続けて②の接続用IP/ポートを入力し、接続テストしてください。"
                    }.onFailure {
                        binding.adbStatusView.text = "ペア設定に失敗しました: ${it.message}"
                    }
                }
            }
        }

        binding.adbConnectTestButton.setOnClickListener {
            val host = binding.adbHostInput.text.toString().trim()
            val port = binding.adbPortInput.text.toString().trim().toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) {
                Toast.makeText(this, "IPアドレスとポート番号を正しく入力してください", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            AppPreferences.adbHost = host
            AppPreferences.adbPort = port
            binding.adbStatusView.text = "接続中…"
            setAdbButtonsEnabled(false)
            lifecycleScope.launch(Dispatchers.IO) {
                val result = AdbShell.connect(this@SettingsActivity, host, port)
                withContext(Dispatchers.Main) {
                    setAdbButtonsEnabled(true)
                    updateEngineStatus()
                    result.onSuccess {
                        binding.adbStatusView.text = "接続成功: ADB経由でシェルを実行できる状態になりました"
                    }.onFailure {
                        binding.adbStatusView.text = "接続失敗: ${it.message}\n" +
                            "①のペア設定がまだの場合は、先にペア設定を行ってください。"
                    }
                }
            }
        }

        binding.switchShowHidden.isChecked = AppPreferences.showHiddenFiles
        binding.switchShowHidden.setOnCheckedChangeListener { _, checked ->
            AppPreferences.showHiddenFiles = checked
        }

        binding.switchConfirmDelete.isChecked = AppPreferences.confirmBeforeDelete
        binding.switchConfirmDelete.setOnCheckedChangeListener { _, checked ->
            AppPreferences.confirmBeforeDelete = checked
        }

        binding.switchBottomSheetMenus.isChecked = AppPreferences.useBottomSheetMenus
        binding.switchBottomSheetMenus.setOnCheckedChangeListener { _, checked ->
            AppPreferences.useBottomSheetMenus = checked
        }

        binding.switchGlassEffect.isChecked = AppPreferences.glassEffect
        binding.switchGlassEffect.setOnCheckedChangeListener { _, checked ->
            AppPreferences.glassEffect = checked
            GlassTheme.apply(this)
        }

        binding.switchDynamicColor.isChecked = AppPreferences.dynamicColor
        binding.switchDynamicColor.setOnCheckedChangeListener { _, checked ->
            AppPreferences.dynamicColor = checked
            Toast.makeText(this, "アプリ再起動後に反映されます", Toast.LENGTH_SHORT).show()
        }

        buildAppearanceSettings()

        binding.clearBookmarksButton.setOnClickListener {
            AppPreferences.clearSafBookmarks()
            updateBookmarkStatus()
            Toast.makeText(this, "ブックマークを削除しました", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 外観カスタマイズ(テーマ/テーマカラー/密度/文字サイズ/表示形式/表示項目)と
     * システムバー調光。5.6.0で入れて5.5.1で戻したものを、構造は5.5.3のまま復活。
     * 既定値は現行の見た目と同一で、保存済み設定があればそれを引き継ぐ。
     */
    private fun buildAppearanceSettings() {
        val container = binding.appearanceContainer
        container.removeAllViews()
        fun heading(text: String) = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (16 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        fun <T> choiceRow(
            label: String,
            entries: List<T>,
            labelOf: (T) -> String,
            current: () -> T,
            onPick: (T) -> Unit
        ) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = (52 * resources.displayMetrics.density).toInt()
                isClickable = true
                isFocusable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@SettingsActivity)
                        .setTitle(label)
                        .setSingleChoiceItems(
                            entries.map(labelOf).toTypedArray(),
                            entries.indexOf(current()).coerceAtLeast(0)
                        ) { dialog, which ->
                            dialog.dismiss()
                            onPick(entries[which])
                            buildAppearanceSettings()
                        }
                        .setNegativeButton("キャンセル", null)
                        .show()
                }
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = labelOf(current())
                textSize = 14f
                alpha = 0.75f
            })
            container.addView(row)
        }
        fun switchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            container.addView(MaterialSwitch(this).apply {
                text = label
                isChecked = checked
                setOnCheckedChangeListener { _, value -> onChange(value) }
            })
        }

        container.addView(heading("テーマ"))
        choiceRow("テーマ", ThemeMode.entries, { it.label }, { AppPreferences.themeMode }) { picked ->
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
        choiceRow(
            "テーマカラー", AccentPreset.entries, { it.label }, { AppPreferences.accentPreset }
        ) { picked ->
            AppPreferences.accentPreset = picked
            AppPreferences.customAccentColor = 0
        }
        // カスタム色は16進入力。空で確定するとプリセットへ戻る
        val customRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = (52 * resources.displayMetrics.density).toInt()
            isClickable = true
            isFocusable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            setOnClickListener {
                val input = android.widget.EditText(this@SettingsActivity).apply {
                    hint = "#RRGGBB"
                    if (AppPreferences.customAccentColor != 0) {
                        setText(String.format("#%06X", AppPreferences.customAccentColor and 0xFFFFFF))
                    }
                }
                MaterialAlertDialogBuilder(this@SettingsActivity)
                    .setTitle("カスタムテーマカラー")
                    .setMessage("16進カラーコードを入力してください。空で確定すると固定色に戻ります。")
                    .setView(input)
                    .setPositiveButton("適用") { _, _ ->
                        val text = input.text.toString().trim()
                        if (text.isEmpty()) {
                            AppPreferences.customAccentColor = 0
                        } else {
                            try {
                                AppPreferences.customAccentColor =
                                    android.graphics.Color.parseColor(
                                        if (text.startsWith("#")) text else "#$text"
                                    )
                            } catch (e: Exception) {
                                Toast.makeText(
                                    this@SettingsActivity,
                                    "カラーコードが不正です",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        buildAppearanceSettings()
                    }
                    .setNegativeButton("キャンセル", null)
                    .show()
            }
        }
        customRow.addView(TextView(this).apply {
            text = "カスタムテーマカラー"
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        customRow.addView(TextView(this).apply {
            text = if (AppPreferences.customAccentColor != 0)
                String.format("#%06X", AppPreferences.customAccentColor and 0xFFFFFF)
            else "未設定"
            textSize = 14f
            alpha = 0.75f
        })
        container.addView(customRow)

        container.addView(heading("一覧"))
        choiceRow("表示形式", ViewMode.entries, { it.label }, { AppPreferences.viewMode }) { picked ->
            AppPreferences.viewMode = picked
        }
        choiceRow("密度", ListDensity.entries, { it.label }, { AppPreferences.listDensity }) { picked ->
            AppPreferences.listDensity = picked
        }
        choiceRow(
            "文字サイズ", ListFontScale.entries, { it.label }, { AppPreferences.listFontScale }
        ) { picked ->
            AppPreferences.listFontScale = picked
        }
        switchRow("サイズを表示", AppPreferences.showSize) { AppPreferences.showSize = it }
        switchRow("日時を表示", AppPreferences.showDate) { AppPreferences.showDate = it }
        switchRow("権限を表示", AppPreferences.showPermissions) {
            AppPreferences.showPermissions = it
        }
        switchRow("所有者を表示", AppPreferences.showOwner) { AppPreferences.showOwner = it }

        container.addView(heading("システムバー"))
        choiceRow(
            "システムバーのアイコン",
            SystemBarMode.entries,
            { it.label },
            { AppPreferences.systemBarMode }
        ) { picked ->
            AppPreferences.systemBarMode = picked
            GlassTheme.apply(this@SettingsActivity)
        }
    }

    private fun updateAdbGroupVisibility(mode: ShellMode) {
        // AUTOでもADBが選ばれることがあるため、設定欄はAUTO/ADBで表示する
        binding.adbSettingsGroup.visibility =
            if (mode == ShellMode.ADB || mode == ShellMode.AUTO) View.VISIBLE else View.GONE
    }

    private fun setAdbButtonsEnabled(enabled: Boolean) {
        binding.adbPairButton.isEnabled = enabled
        binding.adbConnectTestButton.isEnabled = enabled
    }

    private fun updateBookmarkStatus() {
        val count = AppPreferences.safBookmarks.size
        binding.bookmarkStatusView.text = "外部ストレージのブックマーク: ${count}件"
        binding.clearBookmarksButton.isEnabled = count > 0
    }

    /** 現在の接続可否を表示する(Root判定はバックグラウンドで) */
    private fun updateEngineStatus() {
        binding.engineStatusView.text = "接続状態を確認しています…"
        lifecycleScope.launch(Dispatchers.IO) {
            val shizuku = ShizukuShell.isAvailable()
            val root = RootShell.isAvailable()
            val adb = AdbShell.isConnected()
            val current = ShellManager.current().label()
            withContext(Dispatchers.Main) {
                binding.engineStatusView.text =
                    "現在: $current / Shizuku: ${if (shizuku) "接続中" else "未接続"} / " +
                        "Root: ${if (root) "検出" else "なし"} / ADB: ${if (adb) "接続中" else "未接続"}"
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }
}
