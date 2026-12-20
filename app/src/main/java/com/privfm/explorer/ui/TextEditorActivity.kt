// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.privfm.explorer.R
import com.privfm.explorer.databinding.ActivityEditorBinding
import com.privfm.explorer.fs.PrivilegedFileSystem
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.shell.ShellManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 内部テキストエディタ。
 *
 * 状態(読み込み中/編集可/プレビュー/失敗)を保存メニューの有効・無効と
 * タイトルへ反映し、読み込み前や失敗時に空文字で上書きできないようにする。
 * 未保存の変更があるまま戻る場合は確認し、回転・再生成でも本文を保持する。
 * 文字コードはBOMから判定し、保存時も同じ文字コードで書き戻す。
 * UTF-8として厳密に読めないファイルは、破損保存を防ぐため読み取り専用にする。
 */
class TextEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEditorBinding
    private var path: String = ""
    private var runAsPackage: String? = null

    private enum class State { LOADING, READY, PREVIEW, FAILED }
    private var state: State = State.LOADING
    private var dirty: Boolean = false
    private var charsetName: String = Charsets.UTF_8.name()
    private var suppressDirty: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        GlassTheme.apply(this)
        setSupportActionBar(binding.editorToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        path = intent.getStringExtra(EXTRA_PATH) ?: ""
        runAsPackage = intent.getStringExtra(EXTRA_RUN_AS_PACKAGE)
        updateTitle()

        setupFindBar()
        binding.editorText.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                if (!suppressDirty && state == State.READY && !dirty) {
                    dirty = true
                    updateTitle()
                }
                // 本文が変わったら検索の一致位置は古くなるため再計算する
                if (binding.findBar.visibility == android.view.View.VISIBLE) {
                    runSearch(binding.findQueryInput.text?.toString().orEmpty(), jump = false)
                }
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (dirty) {
                    MaterialAlertDialogBuilder(this@TextEditorActivity)
                        .setTitle("未保存の変更があります")
                        .setMessage("変更を保存せずに閉じますか?")
                        .setPositiveButton("保存して閉じる") { _, _ -> saveFile(closeAfter = true) }
                        .setNegativeButton("破棄して閉じる") { _, _ -> finish() }
                        .setNeutralButton("キャンセル", null)
                        .show()
                        .also { GlassTheme.applyToDialog(it) }
                } else {
                    finish()
                }
            }
        })

        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_TEXT)) {
            // 再生成時は非同期読み込みで未保存編集を上書きしない
            state = State.valueOf(
                savedInstanceState.getString(STATE_STATE) ?: State.FAILED.name
            )
            dirty = savedInstanceState.getBoolean(STATE_DIRTY)
            charsetName = savedInstanceState.getString(STATE_CHARSET) ?: Charsets.UTF_8.name()
            suppressDirty = true
            binding.editorText.setText(savedInstanceState.getString(STATE_TEXT).orEmpty())
            suppressDirty = false
            applyState()
            updateTitle()
        } else {
            loadFile()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TEXT, binding.editorText.text?.toString().orEmpty())
        outState.putString(STATE_STATE, state.name)
        outState.putBoolean(STATE_DIRTY, dirty)
        outState.putString(STATE_CHARSET, charsetName)
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_editor, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: android.view.Menu): Boolean {
        // 保存できる状態かどうかを見た目にも反映する
        menu.findItem(R.id.action_save)?.isEnabled = state == State.READY
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == R.id.action_save) {
            when (state) {
                State.READY -> saveFile()
                State.PREVIEW -> Toast.makeText(
                    this, "プレビューのみのため保存できません", Toast.LENGTH_LONG
                ).show()
                State.LOADING -> Toast.makeText(
                    this, "読み込み中です", Toast.LENGTH_SHORT
                ).show()
                State.FAILED -> Toast.makeText(
                    this, "読み込みに失敗しているため保存できません", Toast.LENGTH_LONG
                ).show()
            }
            return true
        }
        if (item.itemId == R.id.action_find) {
            toggleFindBar()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun updateTitle() {
        val name = path.substringAfterLast('/')
        supportActionBar?.title = if (dirty) "● $name" else name
        supportActionBar?.subtitle = when (state) {
            State.LOADING -> "読み込み中…"
            State.PREVIEW -> "プレビュー(読み取り専用)"
            State.FAILED -> "読み込み失敗"
            State.READY -> if (dirty) "未保存の変更があります" else null
        }
        // 題名・副題のViewは設定時に作られるため、設定後に
        // ハローを付け直す(5.5.23)
        com.privfm.explorer.util.GlassTheme.applyOnGlassText(binding.editorToolbar)
    }

    private fun applyState() {
        binding.editorText.isEnabled = state == State.READY || state == State.PREVIEW
        if (state == State.PREVIEW || state == State.FAILED) {
            binding.editorText.keyListener = null
        }
        invalidateOptionsMenu()
        updateTitle()
    }

    // ---- 検索 ----

    private var findMatches: List<Int> = emptyList()
    private var findCurrentIndex: Int = -1

    private fun setupFindBar() {
        binding.findQueryInput.setOnEditorActionListener { _, _, _ -> findNext(); true }
        binding.findQueryInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                // 入力中はフォーカスを奪わず、件数だけ更新する
                runSearch(s?.toString().orEmpty(), jump = false)
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        binding.btnFindNext.setOnClickListener { findNext() }
        binding.btnFindPrev.setOnClickListener { findPrev() }
        binding.btnFindClose.setOnClickListener {
            binding.findBar.visibility = android.view.View.GONE
            findMatches = emptyList()
            findCurrentIndex = -1
            binding.editorText.requestFocus()
        }
    }

    private fun toggleFindBar() {
        val show = binding.findBar.visibility != android.view.View.VISIBLE
        binding.findBar.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE
        if (show) {
            binding.findQueryInput.requestFocus()
            runSearch(binding.findQueryInput.text?.toString().orEmpty(), jump = false)
        } else {
            findMatches = emptyList()
            findCurrentIndex = -1
        }
    }

    private fun runSearch(query: String, jump: Boolean) {
        val fullText = binding.editorText.text?.toString().orEmpty()
        findMatches = if (query.isEmpty()) emptyList() else {
            val matches = mutableListOf<Int>()
            var idx = fullText.indexOf(query, 0, ignoreCase = true)
            while (idx >= 0) {
                matches.add(idx)
                idx = fullText.indexOf(query, idx + 1, ignoreCase = true)
            }
            matches
        }
        findCurrentIndex = if (findMatches.isEmpty()) -1 else 0
        updateFindCountLabel()
        if (jump && findCurrentIndex >= 0) highlightCurrentMatch(query.length)
    }

    private fun findNext() {
        if (findMatches.isEmpty()) {
            runSearch(binding.findQueryInput.text?.toString().orEmpty(), jump = false)
            if (findMatches.isEmpty()) return
        }
        findCurrentIndex = (findCurrentIndex + 1) % findMatches.size
        updateFindCountLabel()
        highlightCurrentMatch(binding.findQueryInput.text?.length ?: 0)
    }

    private fun findPrev() {
        if (findMatches.isEmpty()) return
        findCurrentIndex = (findCurrentIndex - 1 + findMatches.size) % findMatches.size
        updateFindCountLabel()
        highlightCurrentMatch(binding.findQueryInput.text?.length ?: 0)
    }

    private fun updateFindCountLabel() {
        binding.findCountView.text = if (findMatches.isEmpty()) "0件"
        else "${findCurrentIndex + 1}/${findMatches.size}"
    }

    private fun highlightCurrentMatch(queryLength: Int) {
        val start = findMatches.getOrNull(findCurrentIndex) ?: return
        val textLength = binding.editorText.text?.length ?: return
        if (start > textLength) return
        val end = (start + queryLength).coerceAtMost(textLength)
        binding.editorText.requestFocus()
        binding.editorText.setSelection(start, end)
        val layout = binding.editorText.layout
        if (layout != null) {
            val line = layout.getLineForOffset(start)
            val y = layout.getLineTop(line)
            binding.editorScroll.smoothScrollTo(0, y)
        }
    }

    // ---- 読み込み・保存 ----

    /**
     * 巨大なファイルをEditTextへ丸ごと読み込むとOOMやフリーズの原因になるため、
     * 上限を超える場合は先頭のみの読み取り専用プレビューにする(Amazeの方針に倣う)。
     * サイズ取得に失敗した場合は安全側に倒し、全文読み込みへ進まない。
     */
    private fun loadFile() {
        state = State.LOADING
        applyState()
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val size = fs.fileSize(path).getOrElse { error ->
                withContext(Dispatchers.Main) {
                    state = State.FAILED
                    applyState()
                    Toast.makeText(
                        this@TextEditorActivity,
                        "読み込み失敗: ${error.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return@launch
            }

            if (size > MAX_FULL_LOAD_BYTES) {
                val preview = fs.peekFile(path, maxBytes = MAX_FULL_LOAD_BYTES.toInt())
                withContext(Dispatchers.Main) {
                    preview.onSuccess { bytes ->
                        state = State.PREVIEW
                        setPreviewText(bytes, size)
                        applyState()
                        showPreviewOnlyNotice(size)
                    }.onFailure {
                        state = State.FAILED
                        applyState()
                        Toast.makeText(
                            this@TextEditorActivity,
                            "読み込み失敗: ${it.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                return@launch
            }

            val result = fs.readFile(path)
            withContext(Dispatchers.Main) {
                try {
                    result.onSuccess { bytes ->
                        val decoded = decodeText(bytes)
                        suppressDirty = true
                        binding.editorText.setText(decoded.text)
                        suppressDirty = false
                        charsetName = decoded.charsetName
                        state = if (decoded.lossy) State.PREVIEW else State.READY
                        if (decoded.lossy) {
                            Toast.makeText(
                                this@TextEditorActivity,
                                "文字コードを特定できないため読み取り専用で表示しています",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        applyState()
                    }.onFailure {
                        state = State.FAILED
                        applyState()
                        Toast.makeText(
                            this@TextEditorActivity,
                            "読み込み失敗: ${it.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } catch (e: OutOfMemoryError) {
                    Toast.makeText(
                        this@TextEditorActivity,
                        "メモリ不足のため開けませんでした(ファイルが大きすぎます)",
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                }
            }
        }
    }

    private data class DecodedText(val text: String, val charsetName: String, val lossy: Boolean)

    /** BOMで文字コードを判定し、UTF-8は厳密デコードで破損を検出する */
    private fun decodeText(bytes: ByteArray): DecodedText {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return DecodedText(
                String(bytes, 3, bytes.size - 3, Charsets.UTF_8),
                CHARSET_UTF8_BOM,
                lossy = false
            )
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return DecodedText(String(bytes, Charsets.UTF_16LE), Charsets.UTF_16LE.name(), false)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return DecodedText(String(bytes, Charsets.UTF_16BE), Charsets.UTF_16BE.name(), false)
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            DecodedText(decoder.decode(ByteBuffer.wrap(bytes)).toString(), Charsets.UTF_8.name(), false)
        } catch (e: Exception) {
            // Shift_JIS等は置換文字で表示するだけにし、保存はさせない
            DecodedText(String(bytes, Charsets.UTF_8), Charsets.UTF_8.name(), lossy = true)
        }
    }

    private fun encodeText(text: String): ByteArray {
        return when (charsetName) {
            CHARSET_UTF8_BOM -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                text.toByteArray(Charsets.UTF_8)
            Charsets.UTF_16LE.name() -> {
                val body = text.removePrefix("\uFEFF")
                byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + body.toByteArray(Charsets.UTF_16LE)
            }
            Charsets.UTF_16BE.name() -> {
                val body = text.removePrefix("\uFEFF")
                byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + body.toByteArray(Charsets.UTF_16BE)
            }
            else -> text.toByteArray(Charset.forName(charsetName))
        }
    }

    private fun setPreviewText(bytes: ByteArray, fullSize: Long) {
        val decoded = decodeText(bytes)
        suppressDirty = true
        binding.editorText.setText(
            "${decoded.text}\n\n----- (${formatSize(fullSize)} 中 先頭 ${formatSize(MAX_FULL_LOAD_BYTES)} のみ表示・読み取り専用) -----"
        )
        suppressDirty = false
    }

    private fun showPreviewOnlyNotice(fullSize: Long) {
        MaterialAlertDialogBuilder(this)
            .setTitle("大きなファイルです")
            .setMessage(
                "このファイルは ${formatSize(fullSize)} あり、内部エディタで安全に扱える範囲(${formatSize(MAX_FULL_LOAD_BYTES)})を超えています。\n\n" +
                    "先頭部分のみを読み取り専用で表示しています。編集する場合は「外部アプリで開く」をご利用ください。"
            )
            .setPositiveButton("OK", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "${bytes}B"
        val units = arrayOf("KB", "MB", "GB")
        var value = bytes.toDouble()
        var i = -1
        while (value >= 1024 && i < units.size - 1) { value /= 1024; i++ }
        return if (i < 0) "${bytes}B" else String.format(java.util.Locale.ROOT, "%.1f%s", value, units[i])
    }

    private fun saveFile(closeAfter: Boolean = false) {
        if (state != State.READY) return
        val bytes = encodeText(binding.editorText.text.toString())
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val result = fs.writeFile(path, bytes)
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    dirty = false
                    updateTitle()
                    Toast.makeText(this@TextEditorActivity, "保存しました", Toast.LENGTH_SHORT).show()
                    if (closeAfter) finish()
                }.onFailure {
                    Toast.makeText(this@TextEditorActivity, "保存失敗: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_PATH = "extra_path"
        const val EXTRA_RUN_AS_PACKAGE = "extra_run_as_package"

        private const val CHARSET_UTF8_BOM = "UTF-8-BOM"
        private const val STATE_TEXT = "state_text"
        private const val STATE_STATE = "state_state"
        private const val STATE_DIRTY = "state_dirty"
        private const val STATE_CHARSET = "state_charset"

        /** これを超えるファイルは先頭のみの読み取り専用プレビューにする */
        private const val MAX_FULL_LOAD_BYTES = 50L * 1024
    }
}
