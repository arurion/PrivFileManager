// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.privfm.explorer.R
import com.privfm.explorer.fs.ShellQuote
import com.privfm.explorer.util.GlassTheme

/**
 * 小さめのパンくず行。ヘッダーの現在名＋親パス表示はそのままに、
 * 祖先階層への直接ジャンプだけを補う。横スクロールで深い階層でも崩れず、
 * 末尾（現在地）を太字・濃色にして区別する。
 */
object Breadcrumb {

    /** パンくずの1要素。(表示名, ジャンプ先パス) */
    fun segments(currentPath: String, rootPath: String, rootLabel: String): List<Pair<String, String>> {
        val current = ShellQuote.normalizePath(currentPath)
        val root = ShellQuote.normalizePath(rootPath)
        if (root != "/" && ShellQuote.isSameOrDescendant(root, current)) {
            // セッションルート配下ではルートより上を見せない
            val result = mutableListOf(rootLabel to root)
            if (current != root) {
                var path = root
                current.removePrefix("$root/").split('/').filter { it.isNotEmpty() }.forEach { name ->
                    path = "$path/$name"
                    result.add(name to path)
                }
            }
            return result
        }
        if (current == "/") return listOf("/" to "/")
        val result = mutableListOf("/" to "/")
        var path = ""
        current.trim('/').split('/').filter { it.isNotEmpty() }.forEach { name ->
            path = "$path/$name"
            result.add(name to path)
        }
        return result
    }

    fun render(
        context: Context,
        scroll: HorizontalScrollView,
        container: LinearLayout,
        currentPath: String,
        rootPath: String,
        rootLabel: String,
        onNavigate: (String) -> Unit
    ) {
        container.removeAllViews()
        val items = segments(currentPath, rootPath, rootLabel)
        items.forEachIndexed { index, (label, path) ->
            if (index > 0) {
                container.addView(TextView(context).apply {
                    text = "›"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    gravity = Gravity.CENTER_VERTICAL
                })
            }
            val isCurrent = index == items.lastIndex
            container.addView(TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isCurrent) R.color.text_on_chrome else R.color.text_secondary
                    )
                )
                if (isCurrent) setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER_VERTICAL
                val padH = (6 * resources.displayMetrics.density).toInt()
                setPadding(padH, 0, padH, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
                if (!isCurrent) {
                    val out = TypedValue()
                    context.theme.resolveAttribute(
                        android.R.attr.selectableItemBackground, out, true
                    )
                    setBackgroundResource(out.resourceId)
                    isClickable = true
                    isFocusable = true
                    contentDescription = "$label へ移動"
                    setOnClickListener { onNavigate(path) }
                }
            })
        }
        // パンくずはヘッダー(ガラス枠)上の短い文字。動的生成のため
        // ここでハローを付ける(5.5.23)
        GlassTheme.applyOnGlassText(container)
        // 深い階層では現在地（末尾）が見える位置まで寄せる。
        // レイアウト確定前だとスクロール量が決まらないため、確定時にも寄せる
        scroll.post { scroll.fullScroll(HorizontalScrollView.FOCUS_RIGHT) }
        scroll.addOnLayoutChangeListener(object : android.view.View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: android.view.View?, l: Int, t: Int, r: Int, b: Int,
                ol: Int, ot: Int, orr: Int, ob: Int
            ) {
                scroll.removeOnLayoutChangeListener(this)
                scroll.fullScroll(HorizontalScrollView.FOCUS_RIGHT)
            }
        })
    }
}
