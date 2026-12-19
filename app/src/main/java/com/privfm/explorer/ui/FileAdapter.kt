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
import com.privfm.explorer.fs.FileEntry
import com.privfm.explorer.fs.FileTypeDetector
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

    inner class VH(val binding: ItemFileBinding) : RecyclerView.ViewHolder(binding.root)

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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemFileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val context = holder.itemView.context

        if (entry.isParentEntry) {
            holder.binding.iconView.setImageResource(R.drawable.ic_folder_up)
            holder.binding.iconView.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, R.color.icon_folder)
            )
            holder.binding.nameView.text = ".."
            holder.binding.sizeView.text = ""
            holder.binding.selectedBadge.visibility = android.view.View.GONE
            holder.itemView.background = null
            holder.itemView.isSelected = false
            holder.itemView.contentDescription = context.getString(R.string.up_directory)
            holder.itemView.setOnClickListener { onClick(entry) }
            holder.itemView.setOnLongClickListener { true }
            holder.binding.iconTapArea.setOnClickListener(null)
            holder.binding.iconTapArea.isClickable = false
            holder.binding.iconTapArea.isFocusable = false
            return
        }

        val selectionMode = isSelectionMode()
        val selected = selectionMode && isSelected(entry)

        val (iconRes, tintRes) = iconFor(entry)
        holder.binding.iconView.setImageResource(iconRes)
        holder.binding.iconView.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, tintRes)
        )
        holder.binding.selectedBadge.visibility =
            if (selected) android.view.View.VISIBLE else android.view.View.GONE
        holder.binding.selectedBadge.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.chrome_tint)
        )

        holder.binding.nameView.text = entry.name
        // サイズだけを右下に小さく出す。フォルダは <DIR>。日時・権限は出さない
        holder.binding.sizeView.text =
            if (entry.isDirectory) "<DIR>" else humanReadableSize(entry.sizeBytes)

        holder.itemView.setBackgroundResource(
            if (selected) R.drawable.bg_selected_row else 0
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
        holder.binding.iconTapArea.isClickable = true
        holder.binding.iconTapArea.isFocusable = true
        holder.binding.iconTapArea.contentDescription = "${entry.name}を選択"
        holder.binding.iconTapArea.setOnClickListener { onToggleSelect(entry) }
    }

    override fun getItemCount(): Int = items.size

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
