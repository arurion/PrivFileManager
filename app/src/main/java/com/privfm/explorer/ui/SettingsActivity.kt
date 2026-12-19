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
import com.privfm.explorer.util.AccentPreset
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.BottomBarOrder
import com.privfm.explorer.util.ColorSource
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.util.ListDensity
import com.privfm.explorer.util.ListFontScale
import com.privfm.explorer.util.SystemBarMode
import com.privfm.explorer.util.ThemeMode
import com.privfm.explorer.util.ViewMode
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import android.graphics.Color
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.privfm.explorer.util.UiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiTheme.apply(this)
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

        buildAppearanceSettings()

        binding.clearBookmarksButton.setOnClickListener {
            AppPreferences.clearSafBookmarks()
            updateBookmarkStatus()
            Toast.makeText(this, "ブックマークを削除しました", Toast.LENGTH_SHORT).show()
        }
    }


    // ---- 外観・表示カスタマイズ ----
    // 固定パレットを強制せず、テーマ・色・密度・表示項目などを選べるようにする。
    // 色とテーマの変更は画面再生成で即時反映する。

    private fun buildAppearanceSettings() {
        val container = binding.appearanceContainer
        container.removeAllViews()

        addChoiceRow(container, "実用プリセットを適用", "高密度・下部バー") {
            AppPreferences.viewMode = ViewMode.LIST
            AppPreferences.listDensity = ListDensity.COMPACT
            AppPreferences.listFontScale = ListFontScale.SMALL
            AppPreferences.showSize = true
            AppPreferences.showDate = true
            AppPreferences.showPermissions = true
            AppPreferences.bottomActionBar = true
            AppPreferences.glassEffect = false
            AppPreferences.colorSource = ColorSource.PRESET
            AppPreferences.accentPreset = AccentPreset.TEAL
            GlassTheme.apply(this)
            buildAppearanceSettings()
            Toast.makeText(this, "実用プリセットを適用しました", Toast.LENGTH_SHORT).show()
        }
        addChoiceRow(container, "テーマ", AppPreferences.themeMode.label) {
            choose("テーマ", ThemeMode.entries.map { it.label },
                ThemeMode.entries.indexOf(AppPreferences.themeMode)) { picked ->
                AppPreferences.themeMode = ThemeMode.entries[picked]
                recreate()
            }
        }
        addChoiceRow(container, "テーマカラー", AppPreferences.colorSource.label) {
            choose("テーマカラー", ColorSource.entries.map { it.label },
                ColorSource.entries.indexOf(AppPreferences.colorSource)) { picked ->
                AppPreferences.colorSource = ColorSource.entries[picked]
                recreate()
            }
        }
        if (AppPreferences.colorSource == ColorSource.PRESET) {
            addChoiceRow(container, "固定色", AppPreferences.accentPreset.label) {
                choose("固定色", AccentPreset.entries.map { it.label },
                    AccentPreset.entries.indexOf(AppPreferences.accentPreset)) { picked ->
                    AppPreferences.accentPreset = AccentPreset.entries[picked]
                    recreate()
                }
            }
        }
        if (AppPreferences.colorSource == ColorSource.CUSTOM) {
            addChoiceRow(
                container, "カスタム色",
                String.format("#%06X", AppPreferences.customAccentColor and 0xFFFFFF)
            ) { showCustomColorDialog() }
        }
        addChoiceRow(container, "システムバーのアイコン", AppPreferences.systemBarMode.label) {
            choose("システムバーのアイコン", SystemBarMode.entries.map { it.label },
                SystemBarMode.entries.indexOf(AppPreferences.systemBarMode)) { picked ->
                AppPreferences.systemBarMode = SystemBarMode.entries[picked]
                GlassTheme.apply(this)
                buildAppearanceSettings()
            }
        }
        addSwitchRow(container, "ガラス効果(半透明の枠と本体)", AppPreferences.glassEffect) {
            AppPreferences.glassEffect = it
            GlassTheme.apply(this)
        }
        addChoiceRow(container, "一覧形式", AppPreferences.viewMode.label) {
            choose("一覧形式", ViewMode.entries.map { it.label },
                ViewMode.entries.indexOf(AppPreferences.viewMode)) { picked ->
                AppPreferences.viewMode = ViewMode.entries[picked]
                buildAppearanceSettings()
            }
        }
        addChoiceRow(container, "表示密度", AppPreferences.listDensity.label) {
            choose("表示密度", ListDensity.entries.map { it.label },
                ListDensity.entries.indexOf(AppPreferences.listDensity)) { picked ->
                AppPreferences.listDensity = ListDensity.entries[picked]
                buildAppearanceSettings()
            }
        }
        addChoiceRow(container, "文字サイズ", AppPreferences.listFontScale.label) {
            choose("文字サイズ", ListFontScale.entries.map { it.label },
                ListFontScale.entries.indexOf(AppPreferences.listFontScale)) { picked ->
                AppPreferences.listFontScale = ListFontScale.entries[picked]
                buildAppearanceSettings()
            }
        }
        addSwitchRow(container, "サイズを表示", AppPreferences.showSize) {
            AppPreferences.showSize = it
        }
        addSwitchRow(container, "更新日時を表示", AppPreferences.showDate) {
            AppPreferences.showDate = it
        }
        addSwitchRow(container, "パーミッションを表示", AppPreferences.showPermissions) {
            AppPreferences.showPermissions = it
        }
        addSwitchRow(container, "所有者:グループを表示", AppPreferences.showOwner) {
            AppPreferences.showOwner = it
        }
        addSwitchRow(container, "下部アクションバー", AppPreferences.bottomActionBar) {
            AppPreferences.bottomActionBar = it
        }
        addChoiceRow(container, "下部バーの並び順", AppPreferences.bottomBarOrder.label) {
            choose("下部バーの並び順", BottomBarOrder.entries.map { it.label },
                BottomBarOrder.entries.indexOf(AppPreferences.bottomBarOrder)) { picked ->
                AppPreferences.bottomBarOrder = BottomBarOrder.entries[picked]
                buildAppearanceSettings()
            }
        }
        addSwitchRow(container, "ツールバーに「並び替え」", AppPreferences.toolbarShowSort) {
            AppPreferences.toolbarShowSort = it
        }
        addSwitchRow(container, "ツールバーに「新規」", AppPreferences.toolbarShowNew) {
            AppPreferences.toolbarShowNew = it
        }
        addSwitchRow(container, "ツールバーに「貼り付け」", AppPreferences.toolbarShowPaste) {
            AppPreferences.toolbarShowPaste = it
        }
        addSwitchRow(container, "ツールバーに「選択モード」", AppPreferences.toolbarShowSelection) {
            AppPreferences.toolbarShowSelection = it
        }
    }

    private fun addChoiceRow(
        container: LinearLayout, title: String, value: String, onClick: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = (52 * resources.displayMetrics.density).toInt()
            isClickable = true
            isFocusable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = value
            textSize = 14f
            alpha = 0.75f
        })
        container.addView(row)
    }

    private fun addSwitchRow(
        container: LinearLayout, title: String, checked: Boolean, onChange: (Boolean) -> Unit
    ) {
        container.addView(MaterialSwitch(this).apply {
            text = title
            textSize = 15f
            minimumHeight = (52 * resources.displayMetrics.density).toInt()
            isChecked = checked
            setOnCheckedChangeListener { _, value -> onChange(value) }
        })
    }

    private fun choose(
        title: String, labels: List<String>, selected: Int, onPick: (Int) -> Unit
    ) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, which ->
                dialog.dismiss()
                onPick(which)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun showCustomColorDialog() {
        val input = EditText(this).apply {
            setText(String.format("#%06X", AppPreferences.customAccentColor and 0xFFFFFF))
            hint = "#RRGGBB"
            setSingleLine(true)
        }
        val swatches = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            AccentPreset.entries.forEach { preset ->
                addView(android.view.View(this@SettingsActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(0, (40 * resources.displayMetrics.density).toInt(), 1f)
                        .apply { setMargins(4, 8, 4, 8) }
                    setBackgroundColor(preset.color)
                    contentDescription = preset.label
                    setOnClickListener {
                        input.setText(String.format("#%06X", preset.color and 0xFFFFFF))
                    }
                })
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
            addView(swatches)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("カスタム色")
            .setView(layout)
            .setPositiveButton("適用") { _, _ ->
                val parsed = try {
                    Color.parseColor(input.text.toString().trim())
                } catch (e: Exception) {
                    null
                }
                if (parsed == null) {
                    Toast.makeText(this, "#RRGGBB形式で入力してください", Toast.LENGTH_SHORT).show()
                } else {
                    AppPreferences.customAccentColor = parsed
                    recreate()
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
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
