// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer

import android.view.LayoutInflater
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import com.privfm.explorer.databinding.ActivityMainBinding
import com.privfm.explorer.databinding.ItemBreadcrumbBinding
import com.privfm.explorer.fs.FileEntry
import com.privfm.explorer.ui.FileAdapter
import com.privfm.explorer.util.AppPreferences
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

    private fun screen(
        title: String,
        subtitle: String,
        crumbs: List<String>,
        entries: List<FileEntry>,
        selection: Boolean = false,
        emptyText: String? = null
    ): View {
        AppPreferences.init(paparazzi.context)
        val binding = ActivityMainBinding.inflate(LayoutInflater.from(paparazzi.context))
        binding.toolbar.navigationIcon =
            androidx.core.content.ContextCompat.getDrawable(paparazzi.context, R.drawable.ic_menu)
        binding.toolbar.title = title
        binding.toolbar.subtitle = subtitle
        binding.toolbar.inflateMenu(if (selection) R.menu.menu_selection else R.menu.menu_main)
        crumbs.forEachIndexed { i, label ->
            val item = ItemBreadcrumbBinding.inflate(
                LayoutInflater.from(paparazzi.context), binding.breadcrumbContainer, false
            )
            item.segmentLabel.text = label
            item.segmentSeparator.visibility =
                if (i == crumbs.lastIndex) View.GONE else View.VISIBLE
            binding.breadcrumbContainer.addView(item.root)
        }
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
        binding.fabCreate.visibility = View.GONE // 下部バー表示時は実機でもFABを重ねない
        binding.bottomBarNormal.visibility = if (selection) View.GONE else View.VISIBLE
        binding.bottomBarSelection.visibility = if (selection) View.VISIBLE else View.GONE
        if (emptyText != null) {
            binding.emptyView.visibility = View.VISIBLE
            binding.emptyView.text = emptyText
        }
        return binding.root
    }

    private fun sampleEntries() = listOf(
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
            screen(
                "内部ストレージ ▾",
                "通常権限 · 並び: 名前↑ · 9件",
                listOf("内部ストレージ"),
                sampleEntries()
            )
        )
    }

    @Test fun selection() {
        paparazzi.snapshot(
            screen(
                "2件",
                "通常権限 · 並び: 名前↑ · 9件",
                listOf("内部ストレージ"),
                sampleEntries(),
                selection = true
            )
        )
    }

    @Test fun deepPath() {
        paparazzi.snapshot(
            screen(
                "内部ストレージ ▾",
                "Shizuku · 並び: 更新日時↓ · 9件 / 隠し表示",
                listOf(
                    "内部ストレージ", "Android", "data", "com.example.verylongpackagename",
                    "files", "documents", "2026", "12", "backup"
                ),
                sampleEntries()
            )
        )
    }

    @Test fun empty() {
        paparazzi.snapshot(
            screen(
                "Download ▾",
                "通常権限 · 並び: 名前↑ · 0件",
                listOf("内部ストレージ", "Download"),
                listOf(entry("..", dir = true).copy(isParentEntry = true)),
                emptyText = "このフォルダは空です"
            )
        )
    }
}

class MainScreenLightSnapshotTest : MainScreenSnapshotBase(night = false)
class MainScreenDarkSnapshotTest : MainScreenSnapshotBase(night = true)
