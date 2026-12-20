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
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.AccentPalette
import com.privfm.explorer.util.GlassMode
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.util.ViewMode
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
        applyAppearance(holder)

        if (entry.isParentEntry) {
            holder.binding.iconView.setImageResource(R.drawable.ic_folder_up)
            holder.binding.iconView.imageTintList = ColorStateList.valueOf(
                AppPreferences.folderColorPreset?.color
                    ?: GlassTheme.color(context, R.color.icon_folder)
            )
            holder.binding.nameView.text = ".."
            holder.binding.sizeView.text = ""
            holder.binding.metaView.visibility = android.view.View.GONE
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
        val thumbnail = if (AppPreferences.showThumbnails && !entry.isDirectory) {
            thumbnailFor(entry)
        } else {
            null
        }
        if (thumbnail != null) {
            holder.binding.iconView.setImageBitmap(thumbnail)
            holder.binding.iconView.imageTintList = null
        } else {
            holder.binding.iconView.setImageResource(iconRes)
            holder.binding.iconView.imageTintList = ColorStateList.valueOf(
                when {
                    entry.isDirectory && AppPreferences.folderColorPreset != null ->
                        AppPreferences.folderColorPreset!!.color
                    entry.isDirectory && !AppPreferences.isDefaultAccent ->
                        AccentPalette.current(context).chrome
                    else -> GlassTheme.color(context, tintRes)
                }
            )
        }
        holder.binding.selectedBadge.visibility =
            if (selected) android.view.View.VISIBLE else android.view.View.GONE
        holder.binding.selectedBadge.imageTintList = ColorStateList.valueOf(
            GlassTheme.color(context, R.color.chrome_tint)
        )
        // 補助文字(サイズ・メタ)もテーマカラーへ寄せる
        val secondary = GlassTheme.color(context, R.color.text_secondary)
        holder.binding.sizeView.setTextColor(secondary)
        holder.binding.metaView.setTextColor(secondary)

        holder.binding.nameView.text = entry.name
        // サイズは右下に小さく出す。フォルダは <DIR>。表示項目設定で消せる
        holder.binding.sizeView.visibility =
            if (AppPreferences.showSize) android.view.View.VISIBLE else android.view.View.GONE
        holder.binding.sizeView.text =
            if (entry.isDirectory) "<DIR>" else humanReadableSize(entry.sizeBytes)
        // 日時・権限・所有者は表示項目設定でオンにした分だけ名前の下に出す
        val meta = mutableListOf<String>()
        if (AppPreferences.showDate && entry.lastModifiedMillis > 0) {
            meta += SimpleDateFormat(
                if (AppPreferences.showTime) "yyyy/MM/dd HH:mm" else "yyyy/MM/dd",
                Locale.ROOT
            ).format(Date(entry.lastModifiedMillis))
        }
        if (AppPreferences.showPermissions && entry.permissions.isNotEmpty()) {
            meta += entry.permissions
        }
        if (AppPreferences.showOwner && entry.owner.isNotEmpty()) {
            meta += if (entry.group.isNotEmpty()) "${entry.owner}:${entry.group}" else entry.owner
        }
        holder.binding.metaView.text = meta.joinToString("  ")
        holder.binding.metaView.visibility =
            if (meta.isEmpty() || AppPreferences.viewMode == ViewMode.GRID)
                android.view.View.GONE else android.view.View.VISIBLE

        // 選択行はシェーダーを都度生成せず、クリアな光沢枠で示す。
        // 高度ガラスだけ専用の枠にし、軽量/なしの見た目は変えない
        if (!selected) {
            holder.itemView.background = null
        } else if (!AccentPalette.current(context).isDefault) {
            holder.itemView.background = GlassTheme.selectedRowDrawable(context)
        } else {
            holder.itemView.setBackgroundResource(
                if (AppPreferences.glassMode == GlassMode.ADVANCED) {
                    R.drawable.bg_selected_row_advanced
                } else {
                    R.drawable.bg_selected_row
                }
            )
        }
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

    /**
     * 画像サムネイル。直接読めるファイルだけを小さくデコードし、読めなければ
     * nullを返してアイコン表示へ戻す。特権経由の読み取りは一覧を重くするため行わない。
     */
    private fun thumbnailFor(entry: FileEntry): android.graphics.Bitmap? {
        val lower = entry.name.lowercase(Locale.ROOT)
        if (!listOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp").any { lower.endsWith(it) }) {
            return null
        }
        thumbnailCache[entry.path]?.let { return it }
        val file = java.io.File(entry.path)
        if (!file.canRead() || file.length() > 32L * 1024 * 1024) return null
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(entry.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 128 || bounds.outHeight / sample > 128) sample *= 2
        val bitmap = android.graphics.BitmapFactory.decodeFile(
            entry.path,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        if (thumbnailCache.size > 64) thumbnailCache.clear()
        thumbnailCache[entry.path] = bitmap
        return bitmap
    }

    companion object {
        private val thumbnailCache = mutableMapOf<String, android.graphics.Bitmap>()
    }

    /**
     * 密度・文字サイズ・一覧/グリッドのカスタマイズを反映する。
     * 既定値(標準72dp・名前17sp・一覧)では従来の見た目と同一になる。
     * ViewHolderは再利用されるため、毎回すべての寸法を明示的に戻す。
     */
    private fun applyAppearance(holder: VH) {
        val density = holder.itemView.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val grid = AppPreferences.viewMode == ViewMode.GRID
        val b = holder.binding
        b.root.layoutParams = (b.root.layoutParams ?: RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )).apply {
            height = dp(if (grid) 124 else AppPreferences.listDensity.rowHeightDp)
        }
        b.nameView.textSize = AppPreferences.listFontScale.nameSp
        b.sizeView.textSize = AppPreferences.listFontScale.metaSp
        b.metaView.textSize = AppPreferences.listFontScale.metaSp
        val iconParams = b.iconTapArea.layoutParams as android.widget.FrameLayout.LayoutParams
        val iconViewParams = b.iconView.layoutParams as android.widget.FrameLayout.LayoutParams
        val nameParams = b.nameView.layoutParams as android.widget.FrameLayout.LayoutParams
        val sizeParams = b.sizeView.layoutParams as android.widget.FrameLayout.LayoutParams
        if (grid) {
            iconParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            iconViewParams.gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
            iconViewParams.topMargin = dp(10)
            nameParams.marginStart = dp(6)
            nameParams.marginEnd = dp(6)
            nameParams.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
            nameParams.bottomMargin = dp(22)
            b.nameView.gravity = android.view.Gravity.CENTER
            sizeParams.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
            sizeParams.marginEnd = 0
        } else {
            iconParams.width = dp(68)
            iconViewParams.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            iconViewParams.topMargin = 0
            nameParams.marginStart = dp(72)
            nameParams.marginEnd = dp(8)
            nameParams.gravity = android.view.Gravity.CENTER_VERTICAL
            nameParams.bottomMargin = 0
            b.nameView.gravity = android.view.Gravity.START
            sizeParams.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
            sizeParams.marginEnd = dp(6)
        }
        b.iconTapArea.layoutParams = iconParams
        b.iconView.layoutParams = iconViewParams
        b.nameView.layoutParams = nameParams
        b.sizeView.layoutParams = sizeParams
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
