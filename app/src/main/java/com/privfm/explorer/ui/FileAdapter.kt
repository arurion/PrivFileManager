// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.privfm.explorer.R
import com.privfm.explorer.databinding.ItemFileBinding
import com.privfm.explorer.databinding.ItemFileGridBinding
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.ListDensity
import com.privfm.explorer.util.UiTheme
import com.privfm.explorer.util.ViewMode
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.privfm.explorer.fs.FileEntry
import com.privfm.explorer.fs.FileTypeDetector
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ファイル一覧アダプタ。
 * 絵文字ではなくベクタードロアブルでアイコンを表示し、複数選択モードに対応する。
 *
 * 選択状態は薄い塗りだけでは見分けにくいため、光沢のある枠(bg_selected_row)と
 * アイコンのチェック差し替えで示す。行の高さや幅は変えないので、
 * 選択モードの出入りで一覧がずれることはない。
 */
class FileAdapter(
    private var items: List<FileEntry>,
    private val onClick: (FileEntry) -> Unit,
    private val onLongClick: (FileEntry) -> Boolean,
    private val isSelectionMode: () -> Boolean = { false },
    private val isSelected: (FileEntry) -> Boolean = { false },
    private val onToggleSelect: (FileEntry) -> Unit = {}
) : RecyclerView.Adapter<FileAdapter.VH>() {

    inner class VH(
        itemView: View,
        val iconView: ImageView,
        val iconTapArea: View,
        val nameView: TextView,
        val metaView: TextView,
        val sizeView: TextView? = null
    ) : RecyclerView.ViewHolder(itemView)

    fun submitList(newItems: List<FileEntry>) {
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = items.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                items[oldPos].path == newItems[newPos].path &&
                    items[oldPos].isParentEntry == newItems[newPos].isParentEntry

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                items[oldPos] == newItems[newPos]
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
    }

    /** 選択トグル時に該当行だけ再描画する */
    fun notifyItemChangedForPath(path: String) {
        val index = items.indexOfFirst { it.path == path }
        if (index >= 0) notifyItemChanged(index)
    }

    override fun getItemViewType(position: Int): Int =
        if (AppPreferences.viewMode == ViewMode.GRID && !items[position].isParentEntry) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) {
            val b = ItemFileGridBinding.inflate(inflater, parent, false)
            VH(b.root, b.iconView, b.iconTapArea, b.nameView, b.metaView)
        } else {
            val b = ItemFileBinding.inflate(inflater, parent, false)
            VH(b.root, b.iconView, b.iconTapArea, b.nameView, b.metaView, b.sizeView)
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val context = holder.itemView.context
        applyDisplaySettings(holder)

        if (entry.isParentEntry) {
            holder.iconView.setImageResource(R.drawable.ic_arrow_upward)
            holder.iconView.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, R.color.text_secondary)
            )
            holder.nameView.text = context.getString(R.string.up_directory)
            holder.metaView.text = ""
            holder.sizeView?.text = ""
            holder.itemView.setBackgroundResource(R.drawable.bg_file_row)
            holder.itemView.isSelected = false
            holder.itemView.contentDescription = context.getString(R.string.up_directory)
            holder.itemView.setOnClickListener { onClick(entry) }
            holder.itemView.setOnLongClickListener { true }
            holder.iconTapArea.setOnClickListener(null)
            holder.iconTapArea.isClickable = false
            holder.iconTapArea.isFocusable = false
            return
        }

        val selectionMode = isSelectionMode()
        val selected = selectionMode && isSelected(entry)

        if (selected) {
            holder.iconView.setImageResource(R.drawable.ic_check_circle)
            holder.iconView.imageTintList = ColorStateList.valueOf(
                UiTheme.themeColor(context, androidx.appcompat.R.attr.colorPrimary)
            )
        } else {
            val (iconRes, tintRes) = iconFor(entry)
            holder.iconView.setImageResource(iconRes)
            holder.iconView.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, tintRes)
            )
        }

        holder.nameView.text = entry.name
        holder.metaView.text = metaLabel(entry, includeSize = holder.sizeView == null)
        holder.sizeView?.text = if (AppPreferences.showSize && !entry.isDirectory) {
            humanReadableSize(entry.sizeBytes)
        } else {
            ""
        }

        holder.itemView.setBackgroundResource(
            if (selected) R.drawable.bg_selected_row else R.drawable.bg_file_row
        )
        holder.itemView.isSelected = selected
        holder.itemView.contentDescription = buildString {
            append(entry.name)
            if (entry.isDirectory) append("、フォルダ")
            if (selected) append("、選択中")
        }

        holder.itemView.setOnClickListener {
            if (isSelectionMode()) onToggleSelect(entry) else onClick(entry)
        }
        holder.itemView.setOnLongClickListener { onLongClick(entry) }

        // アイコン部分のタップは選択トグル(選択モードでなくても)
        holder.iconTapArea.isClickable = true
        holder.iconTapArea.isFocusable = true
        holder.iconTapArea.contentDescription = "${entry.name}を選択"
        holder.iconTapArea.setOnClickListener { onToggleSelect(entry) }
    }

    override fun getItemCount(): Int = items.size

    private fun applyDisplaySettings(holder: VH) {
        val density = AppPreferences.listDensity
        val font = AppPreferences.listFontScale
        val grid = AppPreferences.viewMode == ViewMode.GRID
        holder.nameView.setTextSize(
            TypedValue.COMPLEX_UNIT_SP, if (grid) font.nameSp - 2f else font.nameSp
        )
        holder.metaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, font.metaSp)
        holder.sizeView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, font.metaSp)
        if (!grid) {
            val minHeightDp = when (density) {
                ListDensity.COMPACT -> 44
                ListDensity.COMFORTABLE -> 52
                ListDensity.SPACIOUS -> 64
            }
            holder.itemView.minimumHeight =
                (minHeightDp * holder.itemView.resources.displayMetrics.density).toInt()
        }
    }

    private fun iconFor(entry: FileEntry): Pair<Int, Int> {
        if (entry.isSymlink) return R.drawable.ic_symlink to R.color.icon_generic
        if (entry.isDirectory) return R.drawable.ic_folder to R.color.icon_folder
        return when (FileTypeDetector.iconCategory(entry.name)) {
            FileTypeDetector.IconCategory.IMAGE -> R.drawable.ic_file_image to R.color.icon_image
            FileTypeDetector.IconCategory.VIDEO -> R.drawable.ic_file_video to R.color.icon_video
            FileTypeDetector.IconCategory.AUDIO -> R.drawable.ic_file_audio to R.color.icon_audio
            FileTypeDetector.IconCategory.ARCHIVE -> R.drawable.ic_file_archive to R.color.icon_archive
            FileTypeDetector.IconCategory.PDF -> R.drawable.ic_file_pdf to R.color.icon_pdf
            FileTypeDetector.IconCategory.APK -> R.drawable.ic_file_apk to R.color.icon_apk
            FileTypeDetector.IconCategory.CODE -> R.drawable.ic_file_code to R.color.icon_code
            FileTypeDetector.IconCategory.DOCUMENT -> R.drawable.ic_file_document to R.color.icon_document
            FileTypeDetector.IconCategory.GENERIC -> R.drawable.ic_file to R.color.icon_generic
        }
    }

    private fun metaLabel(entry: FileEntry, includeSize: Boolean = true): String {
        val parts = mutableListOf<String>()
        if (AppPreferences.showPermissions && entry.permissions.isNotBlank()) {
            parts += entry.permissions
        }
        if (AppPreferences.showOwner && entry.owner.isNotBlank()) {
            parts += "${entry.owner}:${entry.group}"
        }
        if (includeSize && AppPreferences.showSize && !entry.isDirectory) {
            parts += humanReadableSize(entry.sizeBytes)
        }
        if (AppPreferences.showDate && entry.lastModifiedMillis > 0) {
            parts += SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                .format(Date(entry.lastModifiedMillis))
        }
        entry.linkTarget?.let { parts += "→ $it" }
        return parts.joinToString(" ")
    }

    private fun humanReadableSize(bytes: Long): String {
        if (bytes < 1024) return "${bytes}B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1024 && unitIndex < units.size - 1) {
            value /= 1024
            unitIndex++
        }
        return if (unitIndex < 0) "${bytes}B" else String.format(Locale.ROOT, "%.1f%s", value, units[unitIndex])
    }
}
