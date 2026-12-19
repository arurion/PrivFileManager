// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import android.view.LayoutInflater
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import com.privfm.explorer.databinding.ActivityMainBinding
import com.privfm.explorer.fs.FileEntry
import com.privfm.explorer.ui.Breadcrumb
import com.privfm.explorer.fs.SortMode
import com.privfm.explorer.ui.FileAdapter
import com.privfm.explorer.ui.ViewSortPanel
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.GlassMode
import com.privfm.explorer.util.GlassShaderType
import com.privfm.explorer.util.GlassTheme
import org.junit.Rule
import org.junit.Test

/** 実レイアウト＋実アダプタをLayoutLibで描画し、UI破綻を目視確認するためのスナップショット。 */
abstract class MainScreenSnapshotBase(night: Boolean) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(
            nightMode = if (night) NightMode.NIGHT else NightMode.NOTNIGHT
        ),
        theme = "Theme.PrivFileManager",
        showSystemUi = false
    )

    private fun entry(name: String, dir: Boolean = false, size: Long = 0) = FileEntry(
        name = name,
        path = "/storage/emulated/0/$name",
        isDirectory = dir,
        isSymlink = false,
        sizeBytes = size,
        permissions = if (dir) "drwxrwx---" else "-rw-rw----",
        owner = "u0_a123",
        group = "media_rw",
        lastModifiedMillis = 1766000000000L
    )

    protected fun screen(
        title: String,
        parentPath: String,
        entries: List<FileEntry>,
        selection: Boolean = false,
        emptyText: String? = null,
        status: String? = null,
        breadcrumbPath: String = "/storage/emulated/0"
    ): View {
        AppPreferences.init(paparazzi.context)
        val binding = ActivityMainBinding.inflate(LayoutInflater.from(paparazzi.context))
        binding.toolbar.navigationIcon =
            androidx.core.content.ContextCompat.getDrawable(
                paparazzi.context,
                if (selection) R.drawable.ic_close else R.drawable.ic_arrow_back
            )
        binding.headerTitle.text = title
        binding.headerParentPath.text = parentPath
        binding.storageTriangle.visibility = if (selection) View.GONE else View.VISIBLE
        Breadcrumb.render(
            paparazzi.context, binding.breadcrumbScroll, binding.breadcrumbBar,
            breadcrumbPath, "/", "デバイス (/)"
        ) {}
        if (status != null) {
            binding.statusBar.visibility = View.VISIBLE
            binding.statusBar.text = status
        }
        binding.toolbar.inflateMenu(if (selection) R.menu.menu_selection else R.menu.menu_main)
        val selected = entries.take(2).map { it.path }.toSet()
        binding.fileListView.layoutManager = LinearLayoutManager(paparazzi.context)
        binding.fileListView.adapter = FileAdapter(
            items = entries,
            onClick = {},
            onLongClick = { true },
            isSelectionMode = { selection },
            isSelected = { selected.contains(it.path) },
            onToggleSelect = {}
        )
        binding.fabCreate.visibility = View.VISIBLE
        if (emptyText != null) {
            binding.emptyView.visibility = View.VISIBLE
            binding.emptyView.text = emptyText
        }
        return binding.root
    }

    protected fun sampleEntries() = listOf(
        entry("..", dir = true).copy(isParentEntry = true),
        entry("Download", dir = true),
        entry("Documents", dir = true),
        entry("とても長いファイル名のドキュメント_最終版_修正済み_2026-12-19_バックアップコピー.pdf", size = 12_345_678),
        entry("IMG_20261219_093000.jpg", size = 4_567_890),
        entry("archive.tar.xz", size = 534_000),
        entry("app-debug.apk", size = 23_456_789),
        entry("notes.txt", size = 1_234),
        entry("music.flac", size = 45_678_901),
        entry("script.kt", size = 8_765)
    )

    @Test fun normal() {
        paparazzi.snapshot(
            screen("0 (9)", "/storage/emulated", sampleEntries())
        )
    }

    @Test fun selection() {
        paparazzi.snapshot(
            screen(
                "2件", "/storage/emulated/0", sampleEntries(), selection = true
            )
        )
    }

    @Test fun deepPath() {
        paparazzi.snapshot(
            screen(
                "backup (9)",
                "/storage/emulated/0/Android/data/com.example.verylongpackagename/files/documents/2026/12",
                sampleEntries(),
                status = "モード: Shizuku / 並び: 更新日時↓ / 隠し表示",
                breadcrumbPath = "/storage/emulated/0/Android/data/com.example.verylongpackagename/files/documents/2026/12/backup"
            )
        )
    }

    @Test fun rightMenu() {
        val root = screen("0 (9)", "/storage/emulated", sampleEntries())
        val binding = ActivityMainBinding.bind(root)
        // 右メニューの中身を実物と同じ構成で組み立てる
        val menu = binding.navigationView.menu
        val ops = menu.addSubMenu("操作")
        listOf("新規フォルダ", "新規ファイル", "貼り付け", "複数選択", "Shizuku権限を要求", "Root確認")
            .forEach { ops.add(it) }
        val places = menu.addSubMenu("よく使う場所")
        listOf("内部ストレージ", "Download", "Android/data", "デバイスのルート (/)", "/system", "/data")
            .forEach { places.add(it).setIcon(R.drawable.ic_folder) }
        menu.add("＋ 外部ストレージを追加").setIcon(R.drawable.ic_add)
        val tools = menu.addSubMenu("ツール")
        tools.add("パスを指定して移動").setIcon(R.drawable.ic_path)
        tools.add("設定").setIcon(R.drawable.ic_settings)
        binding.drawerLayout.openDrawer(binding.navigationView, false)
        paparazzi.snapshot(root)
    }

    @Test fun viewPanel() {
        val root = screen("0 (9)", "/storage/emulated", sampleEntries())
        val panel = ViewSortPanel.build(
            context = paparazzi.context,
            sortMode = SortMode.NAME,
            sortAscending = true,
            onHiddenChanged = {},
            onSortChanged = { _, _ -> },
            onViewModeChanged = {}
        )
        val density = paparazzi.context.resources.displayMetrics.density
        val wrapper = android.widget.FrameLayout(paparazzi.context)
        wrapper.addView(root)
        wrapper.addView(
            panel,
            android.widget.FrameLayout.LayoutParams(
                (340 * density).toInt(),
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP or android.view.Gravity.END
            ).apply {
                topMargin = (108 * density).toInt()
                marginEnd = (8 * density).toInt()
            }
        )
        paparazzi.snapshot(wrapper)
    }

    @Test fun empty() {
        paparazzi.snapshot(
            screen(
                "Download (0)",
                "/storage/emulated/0",
                listOf(entry("..", dir = true).copy(isParentEntry = true)),
                emptyText = "このフォルダは空です"
            )
        )
    }
}

class MainScreenLightSnapshotTest : MainScreenSnapshotBase(night = false)
class MainScreenDarkSnapshotTest : MainScreenSnapshotBase(night = true)

/** ガラス3種(なし/軽量/高度)の見え方。選択行とヘッダーで差が出る */
abstract class GlassSnapshotBase(night: Boolean) : MainScreenSnapshotBase(night) {
    private fun glassScreen(
        mode: GlassMode,
        shader: GlassShaderType = GlassShaderType.AUTO
    ): View {
        AppPreferences.init(paparazzi.context)
        AppPreferences.glassMode = mode
        AppPreferences.glassShaderType = shader
        val root = screen("2件", "/storage/emulated/0", sampleEntries(), selection = true)
        GlassTheme.applyToView(root, mode)
        return root
    }

    @Test fun glassNone() { paparazzi.snapshot(glassScreen(GlassMode.NONE)) }
    @Test fun glassLight() { paparazzi.snapshot(glassScreen(GlassMode.LIGHT)) }
    @Test fun glassAdvanced() { paparazzi.snapshot(glassScreen(GlassMode.ADVANCED)) }

    // 高度ガラス×シェーダーの種類。LayoutLibでは描画基盤が縮退する場合がある
    @Test fun glassAdvancedAuto() {
        paparazzi.snapshot(glassScreen(GlassMode.ADVANCED, GlassShaderType.AUTO))
    }
    @Test fun glassAdvancedAgsl() {
        paparazzi.snapshot(glassScreen(GlassMode.ADVANCED, GlassShaderType.AGSL))
    }
    @Test fun glassAdvancedRenderEffect() {
        paparazzi.snapshot(glassScreen(GlassMode.ADVANCED, GlassShaderType.RENDER_EFFECT))
    }
    @Test fun glassAdvancedOpenGl() {
        paparazzi.snapshot(glassScreen(GlassMode.ADVANCED, GlassShaderType.OPENGL))
    }
}

class GlassLightSnapshotTest : GlassSnapshotBase(night = false)
class GlassDarkSnapshotTest : GlassSnapshotBase(night = true)
