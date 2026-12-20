// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.privfm.explorer.R
import com.privfm.explorer.databinding.ActivitySettingsBinding
import com.privfm.explorer.shell.AdbShell
import com.privfm.explorer.shell.RootShell
import com.privfm.explorer.shell.ShellManager
import com.privfm.explorer.shell.ShizukuShell
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.GlassTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 設定画面。トップは分類リストだけ、各分類は別画面(2階層)。
 * 中身の組み立ては [SettingsUi]、ここは遷移と実処理(ADB・バックアップ)を持つ。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private var category: SettingsUi.Category? = null
    private var engineStatus: String = "接続状態を確認しています…"

    private val backupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(AppPreferences.exportSettingsJson().toByteArray(Charsets.UTF_8))
                } ?: error("書き出し先を開けませんでした")
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@SettingsActivity,
                    if (result.isSuccess) "設定をバックアップしました"
                    else "バックアップ失敗: ${result.exceptionOrNull()?.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private val restoreLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val json = contentResolver.openInputStream(uri)?.use { input ->
                    input.readBytes().toString(Charsets.UTF_8)
                } ?: error("読み込み元を開けませんでした")
                AppPreferences.importSettingsJson(json)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { count ->
                    Toast.makeText(
                        this@SettingsActivity, "設定を復元しました(${count}項目)",
                        Toast.LENGTH_LONG
                    ).show()
                    GlassTheme.apply(this@SettingsActivity)
                    render()
                }.onFailure {
                    Toast.makeText(
                        this@SettingsActivity, "復元失敗: ${it.message}", Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private val actions = object : SettingsUi.Actions {
        override fun onCategory(category: SettingsUi.Category?) {
            this@SettingsActivity.category = category
            render()
        }

        override fun onChanged() {
            GlassTheme.apply(this@SettingsActivity)
            // スライダーを離した直後に先頭へ飛ぶと、文字グローの
            // プレビュー(5.5.20)も含め今触っていた項目が見えなくなる
            render(preserveScroll = true)
        }

        override fun onBackup() {
            backupLauncher.launch("privfm-settings.json")
        }

        override fun onRestore() {
            restoreLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        override fun onClearBookmarks() {
            AppPreferences.clearSafBookmarks()
            Toast.makeText(this@SettingsActivity, "ブックマークを削除しました", Toast.LENGTH_SHORT).show()
            render()
        }

        override fun onAdbPair(host: String, port: Int, code: String, status: (String) -> Unit) {
            lifecycleScope.launch(Dispatchers.IO) {
                val result = AdbShell.pair(this@SettingsActivity, host, port, code)
                withContext(Dispatchers.Main) {
                    status(
                        if (result.isSuccess) {
                            "ペア設定に成功しました。続けて②の接続用IP/ポートを入力し、接続テストしてください。"
                        } else {
                            "ペア設定に失敗しました: ${result.exceptionOrNull()?.message}"
                        }
                    )
                }
            }
        }

        override fun onAdbConnect(host: String, port: Int, status: (String) -> Unit) {
            AppPreferences.adbHost = host
            AppPreferences.adbPort = port
            lifecycleScope.launch(Dispatchers.IO) {
                val result = AdbShell.connect(this@SettingsActivity, host, port)
                withContext(Dispatchers.Main) {
                    updateEngineStatus()
                    status(
                        if (result.isSuccess) {
                            "接続成功: ADB経由でシェルを実行できる状態になりました"
                        } else {
                            "接続失敗: ${result.exceptionOrNull()?.message}\n" +
                                "①のペア設定がまだの場合は、先にペア設定を行ってください。"
                        }
                    )
                }
            }
        }

        override fun engineStatusText(): String = engineStatus

        override fun adbStatusText(): String = when {
            AdbShell.isConnected() -> "接続中です"
            AdbShell.isConfigured() -> "接続先が保存されています(未接続)。接続テストで接続できます"
            else -> "未設定です"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        GlassTheme.apply(this)
        setSupportActionBar(binding.settingsToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        category = savedInstanceState?.getString(KEY_CATEGORY)?.let { name ->
            SettingsUi.Category.entries.find { it.name == name }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (category != null) {
                    category = null
                    render()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        updateEngineStatus()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CATEGORY, category?.name)
    }

    private fun render(preserveScroll: Boolean = false) {
        supportActionBar?.title = category?.label ?: getString(R.string.menu_settings)
        GlassTheme.applyOnGlassText(binding.settingsToolbar)
        val scrollY = if (preserveScroll) {
            (binding.settingsContainer.getChildAt(0) as? android.widget.ScrollView)?.scrollY ?: 0
        } else {
            0
        }
        binding.settingsContainer.removeAllViews()
        val content = SettingsUi.build(this, category, actions)
        binding.settingsContainer.addView(content)
        if (scrollY > 0) {
            val scrollView = content as? android.widget.ScrollView
            scrollView?.post { scrollView.scrollTo(0, scrollY) }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // バックアップ/復元はトップ右上メニューからも届くようにする
        menu.add(0, MENU_BACKUP, 0, "設定をバックアップ")
        menu.add(0, MENU_RESTORE, 1, "設定を復元")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        MENU_BACKUP -> { actions.onBackup(); true }
        MENU_RESTORE -> { actions.onRestore(); true }
        else -> super.onOptionsItemSelected(item)
    }

    /** 現在の接続可否を表示する(Root判定はバックグラウンドで) */
    private fun updateEngineStatus() {
        lifecycleScope.launch(Dispatchers.IO) {
            val shizuku = ShizukuShell.isAvailable()
            val root = RootShell.isAvailable()
            val adb = AdbShell.isConnected()
            val current = ShellManager.current().label()
            withContext(Dispatchers.Main) {
                engineStatus =
                    "現在: $current / Shizuku: ${if (shizuku) "接続中" else "未接続"} / " +
                        "Root: ${if (root) "検出" else "なし"} / ADB: ${if (adb) "接続中" else "未接続"}"
                if (category == SettingsUi.Category.PERMISSION) render()
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    companion object {
        private const val KEY_CATEGORY = "settings_category"
        private const val MENU_BACKUP = 1
        private const val MENU_RESTORE = 2
    }
}
