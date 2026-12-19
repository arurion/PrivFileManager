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
import com.privfm.explorer.util.SystemBarMode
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

        buildSystemBarSetting()

        binding.clearBookmarksButton.setOnClickListener {
            AppPreferences.clearSafBookmarks()
            updateBookmarkStatus()
            Toast.makeText(this, "ブックマークを削除しました", Toast.LENGTH_SHORT).show()
        }
    }

    /** システムバー調光の手動上書き(5.8.0機能)。5.5.0の設定画面構成のまま1行だけ足す */
    private fun buildSystemBarSetting() {
        val container = binding.appearanceContainer
        container.removeAllViews()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = (52 * resources.displayMetrics.density).toInt()
            isClickable = true
            isFocusable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            setOnClickListener {
                MaterialAlertDialogBuilder(this@SettingsActivity)
                    .setTitle("システムバーのアイコン")
                    .setSingleChoiceItems(
                        SystemBarMode.entries.map { it.label }.toTypedArray(),
                        SystemBarMode.entries.indexOf(AppPreferences.systemBarMode)
                    ) { dialog, which ->
                        dialog.dismiss()
                        AppPreferences.systemBarMode = SystemBarMode.entries[which]
                        GlassTheme.apply(this@SettingsActivity)
                        buildSystemBarSetting()
                    }
                    .setNegativeButton("キャンセル", null)
                    .show()
            }
        }
        row.addView(TextView(this).apply {
            text = "システムバーのアイコン"
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = AppPreferences.systemBarMode.label
            textSize = 14f
            alpha = 0.75f
        })
        container.addView(row)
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
