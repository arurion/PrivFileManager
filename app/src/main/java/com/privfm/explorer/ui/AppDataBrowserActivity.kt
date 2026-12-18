// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.util.UiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.privfm.explorer.databinding.ActivityAppDataBinding
import com.privfm.explorer.fs.DebuggableAppHelper

/**
 * debuggable=true のアプリを一覧表示する画面。
 *
 * 選択すると [MainActivity] を「そのアプリの `/data/data/<package>` をルートとした
 * run-asブラウザ」として起動する。ファイル一覧・複数選択・コピー/切り取り/貼り付け・
 * 圧縮/展開・検索・並び替えなど、通常のストレージブラウズと全く同じ機能一式が
 * そのまま使える(以前はこの画面専用の簡易実装しかなく、機能差があった)。
 */
class AppDataBrowserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppDataBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiTheme.apply(this)
        binding = ActivityAppDataBinding.inflate(layoutInflater)
        setContentView(binding.root)
        GlassTheme.apply(this)
        setSupportActionBar(binding.appDataToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.appListView.layoutManager = LinearLayoutManager(this)

        val adapter = AppAdapter(emptyList(), packageManager) { app ->
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_ROOT_PATH, app.dataDir)
                putExtra(MainActivity.EXTRA_RUN_AS_PACKAGE, app.packageName)
                putExtra(MainActivity.EXTRA_TITLE, app.label)
            }
            startActivity(intent)
        }
        binding.appListView.adapter = adapter
        binding.appEmptyView.visibility = android.view.View.VISIBLE
        binding.appEmptyView.text = "読み込み中…"
        // アプリ列挙はメインスレッドで行わない
        lifecycleScope.launch(Dispatchers.IO) {
            val apps = DebuggableAppHelper.listDebuggableApps(this@AppDataBrowserActivity)
            withContext(Dispatchers.Main) {
                adapter.submitList(apps)
                binding.appEmptyView.visibility =
                    if (apps.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                binding.appEmptyView.text =
                    "debuggable=true のアプリが見つかりませんでした"
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }
}
