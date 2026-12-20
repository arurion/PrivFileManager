// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.privfm.explorer.R
import com.privfm.explorer.databinding.ActivityMainBinding
import com.privfm.explorer.fs.ArchiveUtil
import com.privfm.explorer.fs.ClipboardHolder
import com.privfm.explorer.fs.FileEntry
import com.privfm.explorer.fs.FileTypeDetector
import com.privfm.explorer.fs.PrivilegedFileSystem
import com.privfm.explorer.fs.ShellQuote
import com.privfm.explorer.fs.SortMode
import com.privfm.explorer.fs.sortEntries
import com.privfm.explorer.service.ArchiveService
import com.privfm.explorer.shell.RootShell
import com.privfm.explorer.shell.ShellManager
import com.privfm.explorer.shell.ShizukuShell
import com.privfm.explorer.util.AppPreferences
import com.privfm.explorer.util.ArchiveOpenAction
import com.privfm.explorer.util.ExternalOpener
import com.privfm.explorer.util.GlassTheme
import com.privfm.explorer.util.SafPathResolver
import com.privfm.explorer.util.ViewMode
import com.privfm.explorer.util.TermuxIntegration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * ファイルブラウザ画面。
 *
 * 通常はランチャーから起動され、端末ストレージ("/storage/emulated/0")をルートとして動作する。
 * [EXTRA_ROOT_PATH] / [EXTRA_RUN_AS_PACKAGE] / [EXTRA_TITLE] を付与して起動すると、
 * 任意のディレクトリ(例: debuggableアプリの `/data/data/<package>`)を
 * run-as経由のルートとして同じ機能一式(複数選択・コピー/切り取り/貼り付け・圧縮/展開・
 * 検索・並び替え・新規作成など)でブラウズできる。これにより
 * 「debuggableアプリ側だけ機能が少ない」という非対称性を解消している。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: FileAdapter

    // ランチャーから起動した場合のデフォルトルート。以前は "/storage/emulated/0" に
    // 固定していたが、「アクセスできる範囲は全て見られるように」という要望に応え、
    // 実際のファイルシステムルート "/" を起点にする(Shizuku/Rootが無ければ通常権限の
    // 範囲でしか実際には読めないので、過剰な露出にはならない)。
    private var rootPath: String = "/"
    private var runAsPackage: String? = null
    private var rootLabel: String = "デバイス (/)"

    private var currentPath: String = "/"
    private var currentEntries: List<FileEntry> = emptyList()
    private var visibleEntries: List<FileEntry> = emptyList()
    private var searchQuery: String = ""
    private var loadGeneration: Int = 0
    private var firstResume: Boolean = true
    private var pendingEditDialogShowing: Boolean = false
    private var searchMenuItem: android.view.MenuItem? = null
    private var sortMode: SortMode = AppPreferences.sortMode
    private var sortAscending: Boolean = AppPreferences.sortAscending

    // 複数選択モード
    private var selectionMode = false
    private val selectedPaths = mutableSetOf<String>()

    // 外部アプリで開いて編集後、変更を特権パスへ書き戻すための保留情報
    private data class PendingEdit(val cacheFile: File, val originalPath: String, val runAsPackage: String?, val originalMtime: Long)
    private var pendingEdit: PendingEdit? = null

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 結果は問わない: 拒否時は通知なしで処理続行 */ }

    private val archiveResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val success = intent.getBooleanExtra(ArchiveService.EXTRA_SUCCESS, false)
            val message = intent.getStringExtra(ArchiveService.EXTRA_MESSAGE)
            Toast.makeText(
                this@MainActivity,
                if (success) "処理が完了しました" else "処理に失敗しました: $message",
                Toast.LENGTH_LONG
            ).show()
            val refreshPath = intent.getStringExtra(ArchiveService.EXTRA_REFRESH_PATH)
            if (success && (refreshPath == null || refreshPath == currentPath)) {
                loadDirectory(currentPath, clearSelection = false)
            }
        }
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        val granted = grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED
        Toast.makeText(
            this,
            if (granted) "Shizuku権限が許可されました" else "Shizuku権限が拒否されました",
            Toast.LENGTH_SHORT
        ).show()
        refreshStatusBar()
        loadDirectory(currentPath)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        GlassTheme.apply(this)
        binding.drawerLayout.setScrimColor(
            if (com.privfm.explorer.util.AppPreferences.glassMode ==
                com.privfm.explorer.util.GlassMode.ADVANCED
            ) {
                // スクリムは背景の色味に寄せた低alpha(SKILL 4-5、0.3以下)
                com.privfm.explorer.util.AccentPalette.current(this).scrim
            } else {
                com.privfm.explorer.util.GlassTheme.color(this, R.color.scrim)
            }
        )
        if (com.privfm.explorer.util.AppPreferences.glassMode ==
            com.privfm.explorer.util.GlassMode.ADVANCED
        ) {
            binding.toolbar.setNavigationIconTint(getColor(R.color.text_on_chrome))
        }
        setSupportActionBar(binding.toolbar)
        // ヘッダー左端は戻る矢印(親階層へ)。タイトル領域(フォルダ名+親パス、
        // 右下の三角)はストレージ切替。メニューは右上のハンバーガーから右メニューとして開く。選択モード中のみ×に切り替わる。
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_arrow_back)
        binding.headerTitleArea.setOnClickListener { showStorageDropdown(it) }
        onBackPressedDispatcher.addCallback(this, object :
            androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { handleBack() }
        })

        rootPath = intent.getStringExtra(EXTRA_ROOT_PATH) ?: rootPath
        runAsPackage = intent.getStringExtra(EXTRA_RUN_AS_PACKAGE)
        rootLabel = intent.getStringExtra(EXTRA_TITLE) ?: rootLabel
        // ルート自体は"/"(全ファイルシステム)のままにしつつ、初期表示は使いやすい
        // ストレージ領域から始める。EXTRA_START_PATHで明示的に上書き可能。
        currentPath = intent.getStringExtra(EXTRA_START_PATH)
            ?: if (runAsPackage == null && rootPath == "/") "/storage/emulated/0" else rootPath
        // GET_CONTENT/PICK/CREATE_DOCUMENTで他アプリから呼び出された場合(EXTRA_ROOT_PATHは
        // 渡らない)、rootPathを"/"のままにしていると、実際の初期表示
        // ("/storage/emulated/0")との食い違いにより、戻るボタンを押した際に
        // 本来の起点を通り越して延々と上のディレクトリへ遡ってしまい、通常権限では
        // 権限不足で一覧取得に失敗するディレクトリに突き当たって「戻れなくなる」
        // 不具合があった。ピッカー系の呼び出しに限り、実際に表示を始めるディレクトリを
        // そのままrootPathとして扱う(アプリを通常起動した場合は、これまで通り
        // ファイルシステム全体を自由に行き来できるようにするため、他の起動経路では変更しない)。
        if (isPickMode || isCreateDocumentMode) {
            rootPath = currentPath
        }
        // 回転・再生成時は現在地と検索・選択・書き戻し保留を復元する
        if (savedInstanceState != null) {
            currentPath = savedInstanceState.getString(STATE_CURRENT_PATH) ?: currentPath
            searchQuery = savedInstanceState.getString(STATE_SEARCH_QUERY).orEmpty()
            selectionMode = savedInstanceState.getBoolean(STATE_SELECTION_MODE)
            selectedPaths.clear()
            selectedPaths.addAll(
                savedInstanceState.getStringArrayList(STATE_SELECTED_PATHS).orEmpty()
            )
            val cachePath = savedInstanceState.getString(STATE_PENDING_CACHE)
            val originalPath = savedInstanceState.getString(STATE_PENDING_ORIGINAL)
            if (cachePath != null && originalPath != null) {
                pendingEdit = PendingEdit(
                    File(cachePath),
                    originalPath,
                    savedInstanceState.getString(STATE_PENDING_RUN_AS),
                    savedInstanceState.getLong(STATE_PENDING_MTIME)
                )
            }
        }
        updateTitle()

        // 他アプリからGET_CONTENT/PICK/CREATE_DOCUMENTで呼び出された場合は「選択モード」になる。
        // Fossify File Manager等の実装(独自のDocumentsProviderではなく、アプリ自身をこれらの
        // intent-filterで受ける方式)を参考にした。詳細はNOTICE.mdを参照。
        if (isPickMode) {
            binding.headerParentPath.text = "ファイルを選択してください"
        } else if (isCreateDocumentMode) {
            binding.headerParentPath.text = "保存先のフォルダを選んで下さい"
        }

        Shizuku.addRequestPermissionResultListener(shizukuPermListener)

        adapter = FileAdapter(
            items = emptyList(),
            onClick = { entry -> onEntryClicked(entry) },
            onLongClick = { entry -> onEntryLongClicked(entry) },
            isSelectionMode = { selectionMode },
            isSelected = { entry -> selectedPaths.contains(entry.path) },
            onToggleSelect = { entry -> toggleSelection(entry) }
        )
        binding.fileListView.adapter = adapter
        applyViewMode()
        applyAccentColor()
        applyAppearanceExtras()

        setupNavigationDrawer()

        // ピッカー経由では右メニューの特権導線を出さない(選択に必要な範囲に絞る)
        if (isPickMode || isCreateDocumentMode) {
            binding.drawerLayout.setDrawerLockMode(
                androidx.drawerlayout.widget.DrawerLayout.LOCK_MODE_LOCKED_CLOSED
            )
            supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_arrow_back)
        }
        // 複数選択ピッカーではFABが「選択確定」になる
        if (isPickMode && !allowMultiplePick) {
            binding.fabCreate.visibility = android.view.View.GONE
        } else if (isCreateDocumentMode) {
            binding.fabCreate.setImageResource(R.drawable.ic_check)
            binding.fabCreate.contentDescription = "ここに保存"
        } else if (allowMultiplePick) {
            binding.fabCreate.setImageResource(R.drawable.ic_check)
            binding.fabCreate.contentDescription = "選択を確定"
        }
        binding.fabCreate.setOnClickListener {
            when {
                isCreateDocumentMode -> createDocumentAndReturn()
                allowMultiplePick -> confirmMultiplePick()
                else -> showCreateChoiceMenu(it)
            }
        }
        if (selectionMode) setSelectionMode(true)

        refreshStatusBar()
        if (runAsPackage == null && !isPickMode && !isCreateDocumentMode) {
            maybeRequestAllFilesAccess()
        }
        loadDirectory(currentPath, clearSelection = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CURRENT_PATH, currentPath)
        outState.putString(STATE_SEARCH_QUERY, searchQuery)
        outState.putBoolean(STATE_SELECTION_MODE, selectionMode)
        outState.putStringArrayList(STATE_SELECTED_PATHS, ArrayList(selectedPaths))
        pendingEdit?.let { pending ->
            outState.putString(STATE_PENDING_CACHE, pending.cacheFile.absolutePath)
            outState.putString(STATE_PENDING_ORIGINAL, pending.originalPath)
            outState.putString(STATE_PENDING_RUN_AS, pending.runAsPackage)
            outState.putLong(STATE_PENDING_MTIME, pending.originalMtime)
        }
    }

    /** ピッカーで複数選択が要求されているか */
    private val allowMultiplePick: Boolean by lazy {
        isPickMode && intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
    }

    /** ピッカーで受け付けるMIMEタイプ(空ならすべて) */
    private fun pickMimeTypes(): List<String> {
        val types = mutableListOf<String>()
        intent.type?.let { types += it }
        intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.let { types += it }
        return types.filter { it.isNotBlank() && it != "*/*" }
    }

    private fun matchesPickMime(entry: FileEntry): Boolean {
        val types = pickMimeTypes()
        if (types.isEmpty() || entry.isDirectory) return true
        val mime = ExternalOpener.mimeTypeFor(entry.name)
        return types.any { pattern ->
            when {
                pattern == mime -> true
                pattern.endsWith("/*") -> mime.startsWith(pattern.dropLast(1))
                else -> false
            }
        }
    }

    /** GET_CONTENT/PICK: ファイルをタップしたら開かず、呼び出し元アプリへ選択結果を返す */
    private val isPickMode: Boolean by lazy {
        intent.action == Intent.ACTION_GET_CONTENT || intent.action == Intent.ACTION_PICK
    }

    /** CREATE_DOCUMENT: 「名前を付けて保存」。フォルダを選んでFABから保存する */
    private val isCreateDocumentMode: Boolean by lazy {
        intent.action == Intent.ACTION_CREATE_DOCUMENT
    }

    private fun maybeRequestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            !android.os.Environment.isExternalStorageManager()
        ) {
            // 特権判定はsu実行を伴うためUIスレッドでは行わない
            lifecycleScope.launch(Dispatchers.IO) {
                val privileged = ShellManager.hasPrivilegedAccess()
                withContext(Dispatchers.Main) {
                    if (!privileged && !isFinishing) showAllFilesAccessDialog()
                }
            }
        }
    }

    private fun showAllFilesAccessDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("ファイルアクセス許可が必要です")
            .setMessage("Shizuku/Rootを使わない場合、全ファイルアクセスの許可が必要です。設定画面を開きますか?")
            .setPositiveButton("設定を開く") { _, _ ->
                val i = Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = android.net.Uri.parse("package:$packageName")
                }
                try {
                    startActivity(i)
                } catch (e: Exception) {
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
            .setNegativeButton("後で", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        GlassTheme.apply(this)
        if (::adapter.isInitialized) {
            applyViewMode()
            applyAccentColor()
            applyDrawerSelection()
            applyAppearanceExtras()
            adapter.notifyDataSetChanged()
            invalidateOptionsMenu()
        }
        refreshStatusBar()
        checkPendingEditWriteBack()
        if (firstResume) {
            firstResume = false
        } else {
            // 設定画面で隠しファイル表示やエンジンを変えた場合に反映する
            rebuildNavigationDrawerMenu()
            loadDirectory(currentPath, clearSelection = false)
        }
        val filter = IntentFilter(ArchiveService.BROADCAST_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(archiveResultReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(archiveResultReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(archiveResultReceiver) } catch (e: Exception) { /* 未登録なら無視 */ }
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(if (selectionMode) R.menu.menu_selection else R.menu.menu_main, menu)
        if (com.privfm.explorer.util.AppPreferences.glassMode ==
            com.privfm.explorer.util.GlassMode.ADVANCED
        ) {
            // 高度ガラスの枠上でアイコンが沈まないよう明暗を明示する
            val tint = getColor(R.color.text_on_chrome)
            for (i in 0 until menu.size()) {
                menu.getItem(i).icon?.mutate()?.setTint(tint)
            }
        }
        if (isPickMode || isCreateDocumentMode) {
            // ピッカー経由では作成・貼り付け・特権要求などの操作を出さない
            // 右メニュー自体をロックしているので、トリガーのハンバーガーも出さない
            menu.findItem(R.id.action_menu)?.isVisible = false
        }
        if (!selectionMode) {
            val searchItem = menu.findItem(R.id.action_search)
            searchMenuItem = searchItem
            val searchView = searchItem?.actionView as? SearchView
            // 検索欄もヘッダー(ガラス枠)上の短い文字(5.5.23)
            searchView?.findViewById<android.widget.TextView>(
                androidx.appcompat.R.id.search_src_text
            )?.let {
                if (com.privfm.explorer.util.AppPreferences.glassMode ==
                    com.privfm.explorer.util.GlassMode.ADVANCED
                ) {
                    com.privfm.explorer.util.GlassTheme.applyCaptionGlow(it)
                }
            }
            searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean = true
                override fun onQueryTextChange(newText: String?): Boolean {
                    searchQuery = newText.orEmpty()
                    applyFilterAndSort()
                    return true
                }
            })
            // 選択モードへ出入りするとinvalidateOptionsMenu()で検索メニュー自体が
            // 作り直され、以前入力していた検索語がそのまま残っているにもかかわらず、
            // SearchViewは折りたたまれた「検索していない」見た目で再生成されてしまい、
            // 閉じる手段(×ボタン)も無いまま検索状態から抜け出せなくなるバグがあった。
            // 検索語が残っている場合は展開状態を復元し、ユーザーが続きを確認・
            // クリアできるようにする。
            if (searchQuery.isNotBlank()) {
                searchItem.expandActionView()
                searchView?.setQuery(searchQuery, false)
            }
            // SearchViewの折りたたみ(端末の戻るボタン・×ボタン経由)を検知して
            // 検索状態を確実にリセットする。これが無いと「検索を閉じたつもりが
            // 実は検索語だけが残ったまま」という状態になり得る。
            searchItem?.setOnActionExpandListener(object : android.view.MenuItem.OnActionExpandListener {
                override fun onMenuItemActionExpand(item: android.view.MenuItem): Boolean = true
                override fun onMenuItemActionCollapse(item: android.view.MenuItem): Boolean {
                    searchQuery = ""
                    applyFilterAndSort()
                    return true
                }
            })
        } else {
            updateTitle()
        }
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_menu -> {
                // 右上のハンバーガーから右メニューを開く(トリガーと出現方向の一致)
                rebuildNavigationDrawerMenu()
                prepareDrawerBackdrop()
                binding.drawerLayout.openDrawer(binding.navigationView); true
            }
            R.id.action_view_sort -> { showViewSortPanel(); true }
            R.id.action_delete_selected -> { confirmDeleteSelected(); true }
            android.R.id.home -> {
                when {
                    selectionMode -> setSelectionMode(false)
                    isPickMode || isCreateDocumentMode -> handleBack()
                    parentDirectoryPath() != null -> navigateUp()
                    // ルートでは戻る先がない。メニューは右上のハンバーガーに一本化したので
                    // ここでは何もしない(左から出す導線は作らない)
                    else -> Unit
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }


    private fun requestShizukuPermission() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "Shizukuが起動していません。Shizukuアプリから開始してください", Toast.LENGTH_LONG).show()
        } else if (!ShizukuShell.isAvailable() && Shizuku.shouldShowRequestPermissionRationale()) {
            Toast.makeText(this, "Shizuku側の設定画面から手動で権限を許可してください", Toast.LENGTH_LONG).show()
        } else {
            ShizukuShell.requestPermission(REQ_SHIZUKU)
        }
    }

    private fun checkRoot() {
        RootShell.invalidate()
        lifecycleScope.launch(Dispatchers.IO) {
            val available = RootShell.isAvailable()
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, if (available) "Root権限を検出しました" else "Rootは利用できません", Toast.LENGTH_SHORT).show()
                refreshStatusBar()
            }
        }
    }

    private fun refreshStatusBar() {
        // 初期表示はキャッシュ判定で即出し、正確な判定はバックグラウンドで行う
        // (Root判定のsu実行やADB再接続でUIスレッドを塞がない)
        updateStatusText(ShellManager.currentLabelCached())
        lifecycleScope.launch(Dispatchers.IO) {
            val label = ShellManager.current().label()
            withContext(Dispatchers.Main) { updateStatusText(label) }
        }
    }

    private fun updateStatusText(engineLabel: String) {
        val scope = if (runAsPackage != null) " / run-as: $runAsPackage" else ""
        val sortLabel = "並び: ${sortMode.label}${if (sortAscending) "↑" else "↓"}"
        val hiddenLabel = if (AppPreferences.showHiddenFiles) " / 隠し表示" else ""
        val searchLabel = if (searchQuery.isNotBlank()) {
            " / 検索「$searchQuery」${visibleEntries.size}件"
        } else {
            ""
        }
        val text = "モード: $engineLabel$scope / $sortLabel$hiddenLabel$searchLabel"
        binding.statusBar.text = text
        // 情報行は特権モード・run-as・検索中だけ出す(通常時はヘッダーを2行に保つ)
        binding.statusBar.visibility =
            if (engineLabel != "通常権限" || runAsPackage != null || searchQuery.isNotBlank())
                android.view.View.VISIBLE else android.view.View.GONE
        // ドロワーヘッダーも同じ状態を表示する(特権状態の誤認防止)
        binding.navigationView.getHeaderView(0)?.let { header ->
            header.findViewById<android.widget.TextView>(R.id.navHeaderMode)?.text = text
            // ドロワーヘッダーは親ドロワーのガラス面をそのまま使う。
            // 重ねて貼ると入れ子ガラスで濃度の継ぎ目ができる(SKILL 4-2)
        }
    }

    // ---- 読み込み・パンくず ----

    private fun loadDirectory(path: String, clearSelection: Boolean = true) {
        if (clearSelection && path != currentPath && selectionMode) {
            // 別ディレクトリへ選択を持ち越さない(件数と実対象の食い違い防止)
            setSelectionMode(false)
        }
        val generation = ++loadGeneration
        binding.loadingOverlay.visibility = android.view.View.VISIBLE
        binding.loadingText.text = "読み込み中: $path"
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val result = fs.listDirectory(path)
            withContext(Dispatchers.Main) {
                if (generation != loadGeneration) return@withContext
                binding.loadingOverlay.visibility = android.view.View.GONE
                result.onSuccess { entries ->
                    currentPath = path
                    currentEntries = entries
                    updateTitle()
                    updateDrawerChecked()
                    applyFilterAndSort()
                    refreshStatusBar()
                }.onFailure {
                    Toast.makeText(this@MainActivity, "エラー: ${it.message}", Toast.LENGTH_LONG).show()
                    applyFilterAndSort()
                }
            }
        }
    }

    private fun updateTitle() {
        Breadcrumb.render(
            this, binding.breadcrumbScroll, binding.breadcrumbBar,
            currentPath, rootPath, rootLabel
        ) { path -> loadDirectory(path) }
        if (selectionMode) {
            binding.headerTitle.text = "${selectedPaths.size}件"
            binding.headerParentPath.text = currentPath
            binding.storageTriangle.visibility = android.view.View.GONE
            return
        }
        binding.storageTriangle.visibility = android.view.View.VISIBLE
        val folderName = currentPath.trimEnd('/').substringAfterLast('/')
        val name = when {
            currentPath == "/" -> rootLabel
            folderName.isNotEmpty() -> folderName
            else -> intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.app_name)
        }
        binding.headerTitle.text = "$name (${visibleEntries.size})"
        binding.headerParentPath.text =
            parentDirectoryPath() ?: currentPath
    }

    private fun applyFilterAndSort() {
        val hiddenFiltered = if (AppPreferences.showHiddenFiles) currentEntries
        else currentEntries.filter { !it.name.startsWith(".") }
        val searchFiltered = if (searchQuery.isBlank()) hiddenFiltered
        else hiddenFiltered.filter { it.name.contains(searchQuery, ignoreCase = true) }
        val mimeFiltered = if (isPickMode) searchFiltered.filter { matchesPickMime(it) }
        else searchFiltered
        val sorted = sortEntries(mimeFiltered, sortMode, sortAscending)
        visibleEntries = sorted
        val withParent = buildParentEntry()?.let { listOf(it) + sorted } ?: sorted
        adapter.submitList(withParent)

        binding.emptyView.visibility =
            if (sorted.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        binding.emptyView.text = when {
            searchQuery.isNotBlank() -> "「$searchQuery」に一致する項目はありません"
            currentEntries.isNotEmpty() && hiddenFiltered.isEmpty() ->
                "隠しファイルのみのフォルダです。設定で表示できます"
            isPickMode && searchFiltered.isNotEmpty() ->
                "選択できる種類のファイルがありません"
            else -> "このフォルダは空です"
        }
        updateStatusText(ShellManager.currentLabelCached())
        updateTitle()
    }

    /**
     * 現在地がブラウズ範囲のルート([rootPath])でなければ、一覧の先頭に表示する
     * 「上のディレクトリへ」の疑似エントリを作る。検索中は一覧が絞り込み結果を示す
     * ものになるため表示しない。
     */
    private fun buildParentEntry(): FileEntry? {
        if (!AppPreferences.showParentEntry) return null
        if (searchQuery.isNotBlank()) return null
        val parentPath = parentDirectoryPath() ?: return null
        return FileEntry(
            name = "..",
            path = parentPath,
            isDirectory = true,
            isSymlink = false,
            sizeBytes = 0,
            permissions = "",
            owner = "",
            group = "",
            isParentEntry = true
        )
    }

    // ---- ソート ----

    /**
     * 表示＆ソート統合パネル。トリガーはヘッダー右側のレイアウトボタンなので、
     * 出現も上側(ボタン直下のポップオーバー)に合わせる。
     * 以前は下から出るシートで「上を押したのに下から出てくる」不一致があった。
     */
    private fun showViewSortPanel() {
        val panelWidth = (340 * resources.displayMetrics.density).toInt()
        // 背後キャプチャ(binding.root)内でのパネル左上。toolbar.bottomは
        // 親(headerPanel)基準でパンくず分ずれるため、画面座標の差で求める
        val rootLocation = IntArray(2).also { binding.root.getLocationOnScreen(it) }
        val toolbarLocation = IntArray(2).also { binding.toolbar.getLocationOnScreen(it) }
        val panelX = binding.root.width - panelWidth -
            (8 * resources.displayMetrics.density).toInt()
        val panelY = toolbarLocation[1] - rootLocation[1] + binding.toolbar.height
        val backdrop = if (com.privfm.explorer.util.AppPreferences.glassMode ==
            com.privfm.explorer.util.GlassMode.ADVANCED
        ) {
            com.privfm.explorer.util.GlassTheme.captureBackdrop(binding.root)
        } else {
            null
        }
        val content = ViewSortPanel.build(
            context = this,
            sortMode = sortMode,
            sortAscending = sortAscending,
            onHiddenChanged = { applyFilterAndSort() },
            onSortChanged = { mode, ascending ->
                sortMode = mode
                sortAscending = ascending
                AppPreferences.sortMode = mode
                AppPreferences.sortAscending = ascending
                applyFilterAndSort()
            },
            onViewModeChanged = {
                applyViewMode()
                adapter.notifyDataSetChanged()
            },
            backdrop = backdrop,
            backdropOriginX = panelX.toFloat(),
            backdropOriginY = panelY.toFloat()
        )
        val width = panelWidth
        val popup = android.widget.PopupWindow(
            content, width,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, true
        ).apply {
            elevation = (if (com.privfm.explorer.util.AppPreferences.glassMode ==
                com.privfm.explorer.util.GlassMode.ADVANCED
            ) 8 else 12) * resources.displayMetrics.density
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            isOutsideTouchable = true
        }
        // ボタン直下・右寄せで出す。アンカーはツールバー全体とし、
        // 右端に寄せることでトリガーボタンの下に来るようにする
        popup.showAsDropDown(
            binding.toolbar,
            binding.toolbar.width - width - (8 * resources.displayMetrics.density).toInt(),
            0
        )
    }

    /** 一覧/グリッドの表示形式を反映する */
    private fun applyViewMode() {
        binding.fileListView.layoutManager =
            if (AppPreferences.viewMode == ViewMode.GRID) GridLayoutManager(this, 3)
            else LinearLayoutManager(this)
    }

    /** 表示設定の追加分(FAB・つまみ・アニメーション・背景)を反映する */
    private fun applyAppearanceExtras() {
        val pickerFab = isCreateDocumentMode || allowMultiplePick
        binding.fabCreate.visibility = when {
            isPickMode && !allowMultiplePick -> android.view.View.GONE
            !pickerFab && !AppPreferences.fabVisible -> android.view.View.GONE
            else -> android.view.View.VISIBLE
        }
        binding.fabCreate.alpha = if (AppPreferences.fabTranslucent) 0.55f else 1f
        binding.fileListView.isVerticalScrollBarEnabled = AppPreferences.fastScrollThumb
        binding.fileListView.scrollBarStyle =
            if (AppPreferences.fastScrollThumb) android.view.View.SCROLLBARS_OUTSIDE_OVERLAY
            else android.view.View.SCROLLBARS_INSIDE_OVERLAY
        binding.fileListView.itemAnimator =
            if (AppPreferences.animationsEnabled) {
                androidx.recyclerview.widget.DefaultItemAnimator()
            } else {
                null
            }
        val tint = AppPreferences.backgroundTintPreset
        if (tint != null) {
            val color = android.graphics.Color.argb(
                36,
                android.graphics.Color.red(tint.color),
                android.graphics.Color.green(tint.color),
                android.graphics.Color.blue(tint.color)
            )
            binding.root.setBackgroundColor(color)
        } else if (!com.privfm.explorer.util.AccentPalette.current(this).isDefault) {
            binding.root.background = com.privfm.explorer.util.GlassTheme
                .environmentDrawable(
                    this,
                    AppPreferences.glassMode ==
                        com.privfm.explorer.util.GlassMode.ADVANCED
                )
        } else if (AppPreferences.glassMode ==
            com.privfm.explorer.util.GlassMode.ADVANCED
        ) {
            binding.root.setBackgroundResource(R.drawable.bg_environment_advanced)
        } else {
            binding.root.setBackgroundResource(R.drawable.bg_environment)
        }
        // 読み込みオーバーレイの面もテーマカラーへ
        binding.loadingOverlay.setBackgroundColor(
            com.privfm.explorer.util.GlassTheme.color(this, R.color.glass_wide)
        )
    }

    /** テーマカラー設定をFABへ反映する(既定ではテーマの色のまま) */
    private fun applyAccentColor() {
        // FABは実行ボタンとして輪郭をはっきり立たせる(SKILL 1)。
        // 高度ガラスでも半透明化せず、内部の矩形や影が透ける事故を防ぐ
        val palette = com.privfm.explorer.util.AccentPalette.current(this)
        binding.fabCreate.backgroundTintList =
            android.content.res.ColorStateList.valueOf(palette.chrome)
        binding.fabCreate.imageTintList =
            android.content.res.ColorStateList.valueOf(palette.onChrome)
    }

    /** ツールバータイトルから起点ストレージを切り替える */
    private fun showStorageDropdown(anchor: android.view.View) {
        if (isPickMode || isCreateDocumentMode || selectionMode) return
        val popup = android.widget.PopupMenu(this, anchor)
        val places = if (runAsPackage != null) {
            listOf(rootLabel to rootPath)
        } else {
            listOf(
                "内部ストレージ" to "/storage/emulated/0",
                "Download" to "/storage/emulated/0/Download",
                "Documents" to "/storage/emulated/0/Documents",
                "Android/data" to "/storage/emulated/0/Android/data",
                "デバイスのルート (/)" to "/"
            ) + AppPreferences.safBookmarks
        }
        places.forEachIndexed { index, (label, _) -> popup.menu.add(0, index, index, label) }
        if (runAsPackage == null) {
            popup.menu.add(0, places.size, places.size, "debuggableアプリのデータ…")
        }
        popup.setOnMenuItemClickListener { item ->
            if (item.itemId < places.size) loadDirectory(places[item.itemId].second)
            else startActivity(Intent(this, AppDataBrowserActivity::class.java))
            true
        }
        popup.show()
    }

    // ---- クイックアクセス・パス直接指定 ----

    /**
     * クイックアクセス(内部ストレージ・SAFブックマーク・特殊な操作)をナビゲーション
     * ドロワーへ組み込む。Amaze File Manager / Material Files / AOSP DocumentsUIと
     * 同様、これらの導線をオーバーフローメニューの奥に埋めず、スワイプまたは
     * ハンバーガーアイコンでいつでも開けるようにする。
     *
     * NavigationViewのメニューは、SAFブックマークが実行時に増減するため、
     * 静的なmenu XMLではなくコードから都度組み立て直す。
     */
    /**
     * 右ドロワーを開く直前に背後をキャプチャし、高度ガラスのぼかし+
     * 縁屈折に使う。最終位置を原点として渡すので、スライド中も背後像が
     * 画面に対して静止して見える。
     */
    private fun prepareDrawerBackdrop() {
        if (com.privfm.explorer.util.AppPreferences.glassMode !=
            com.privfm.explorer.util.GlassMode.ADVANCED
        ) return
        val backdrop = com.privfm.explorer.util.GlassTheme.captureBackdrop(
            binding.root, binding.navigationView
        ) ?: return
        val drawable = binding.navigationView.background as?
            com.privfm.explorer.util.GlassDrawable
            ?: com.privfm.explorer.util.GlassDrawable(
                this, com.privfm.explorer.util.GlassDrawable.Variant.DRAWER
            ).also { binding.navigationView.background = it }
        val finalLeft = (binding.root.width - binding.navigationView.width)
            .coerceAtLeast(0)
        drawable.setBackdrop(backdrop, finalLeft.toFloat(), 0f)
        // ドロワー内の操作ラベル等、短い文字全般にハローを付ける。
        // メニュー項目のViewは表示時に作られるためpostで拾う
        binding.navigationView.post {
            com.privfm.explorer.util.GlassTheme.applyOnGlassText(binding.navigationView)
            com.privfm.explorer.util.GlassTheme.applyAccentToView(binding.navigationView)
        }
        binding.navigationView.postDelayed({
            com.privfm.explorer.util.GlassTheme.applyAccentToView(binding.navigationView)
        }, 350)
    }

    /** ドロワーの現在地表示。高度ガラス、またはテーマカラー変更時に付ける */
    private fun applyDrawerSelection() {
        val palette = com.privfm.explorer.util.AccentPalette.current(this)
        if (com.privfm.explorer.util.AppPreferences.glassMode !=
            com.privfm.explorer.util.GlassMode.ADVANCED && palette.isDefault
        ) return
        val density = resources.displayMetrics.density
        val selected = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(palette.selectedTop, palette.selectedBottom)
        ).apply {
            cornerRadius = 4f * density
            setStroke((1f * density).toInt().coerceAtLeast(1), palette.selectedEdge)
        }
        binding.navigationView.itemBackground =
            android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), selected)
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    android.graphics.drawable.ColorDrawable(palette.pressed)
                )
                addState(
                    intArrayOf(),
                    android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
                )
            }
    }

    private fun setupNavigationDrawer() {
        if (com.privfm.explorer.util.AppPreferences.glassMode ==
            com.privfm.explorer.util.GlassMode.ADVANCED
        ) {
            // 現在地は巨大なピルではなく、4dp角丸のクリアな光沢枠で示す(SKILL 5)
            applyDrawerSelection()
            binding.drawerLayout.addDrawerListener(
                object : androidx.drawerlayout.widget.DrawerLayout.DrawerListener {
                    override fun onDrawerSlide(drawerView: android.view.View, slideOffset: Float) {
                        (binding.navigationView.background as?
                            com.privfm.explorer.util.GlassDrawable)
                            ?.setBackdropOrigin(
                                binding.navigationView.left.toFloat(),
                                binding.navigationView.top.toFloat()
                            )
                    }

                    override fun onDrawerOpened(drawerView: android.view.View) {
                        // メニュー項目Viewは表示時に作られるため、開いた時点で
                        // 見出し・区切り線へテーマカラーを届ける
                        com.privfm.explorer.util.GlassTheme.applyAccentToView(
                            binding.navigationView
                        )
                        (binding.navigationView.background as?
                            com.privfm.explorer.util.GlassDrawable)
                            ?.setBackdropOrigin(
                                binding.navigationView.left.toFloat(),
                                binding.navigationView.top.toFloat()
                            )
                    }

                    override fun onDrawerClosed(drawerView: android.view.View) = Unit

                    override fun onDrawerStateChanged(newState: Int) {
                        // 端スワイプで開き始めたら、その場で背後をキャプチャする。
                        // 前回のキャプチャを使い回すと、テーマ変更・回転・
                        // スクロール後に古い背後像が映るため毎回取り直す(5.5.17)
                        if (newState ==
                            androidx.drawerlayout.widget.DrawerLayout.STATE_DRAGGING
                        ) {
                            prepareDrawerBackdrop()
                        }
                    }
                }
            )
        }
        binding.navigationView.setNavigationItemSelectedListener { item ->
            binding.drawerLayout.closeDrawers()
            when (item.itemId) {
                NAV_ID_NEW_FOLDER -> showCreateDialog(isDirectory = true)
                NAV_ID_NEW_FILE -> showCreateDialog(isDirectory = false)
                NAV_ID_PASTE -> pasteClipboard()
                NAV_ID_SELECTION_MODE -> setSelectionMode(true)
                NAV_ID_REQUEST_SHIZUKU -> requestShizukuPermission()
                NAV_ID_ROOT_CHECK -> checkRoot()
                NAV_ID_SELECT_ALL -> selectAll()
                NAV_ID_INVERT -> invertSelection()
                NAV_ID_COPY -> copySelectedToClipboard(ClipboardHolder.Mode.COPY)
                NAV_ID_CUT -> copySelectedToClipboard(ClipboardHolder.Mode.CUT)
                NAV_ID_COMPRESS -> compressSelected()
                NAV_ID_DELETE_SELECTED -> confirmDeleteSelected()
                NAV_ID_ADD_SAF -> launchSafTreePicker()
                NAV_ID_GO_TO_PATH -> showGoToPathDialog()
                NAV_ID_JUMP_FOREGROUND -> jumpToForegroundApp()
                NAV_ID_TERMUX -> openInTermux(currentPath)
                NAV_ID_APP_DATA -> startActivity(Intent(this, AppDataBrowserActivity::class.java))
                NAV_ID_SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
                else -> {
                    val path = navPlacePaths[item.itemId]
                    val bookmarkPath = navBookmarkPaths[item.itemId]
                    when {
                        path != null -> loadDirectory(path)
                        bookmarkPath != null -> loadDirectory(bookmarkPath)
                    }
                }
            }
            true
        }
        rebuildNavigationDrawerMenu()
    }

    private val navPlacePaths = mutableMapOf<Int, String>()
    private val navBookmarkPaths = mutableMapOf<Int, String>()

    /** 移動後にドロワーの現在地チェックを追随させる */
    private fun updateDrawerChecked() {
        fun walk(menu: android.view.Menu) {
            for (i in 0 until menu.size()) {
                val item = menu.getItem(i)
                item.subMenu?.let { walk(it) }
                val path = navPlacePaths[item.itemId] ?: navBookmarkPaths[item.itemId]
                if (path != null) item.isChecked = currentPath == path
            }
        }
        walk(binding.navigationView.menu)
    }

    private fun rebuildNavigationDrawerMenu() {
        val menu = binding.navigationView.menu
        menu.clear()
        navPlacePaths.clear()
        navBookmarkPaths.clear()

        // 右メニューには、旧オーバーフロー(三点リーダー)の操作と
        // クイックアクセスを集約する。同じ操作を上下・左右に重複させない
        if (selectionMode) {
            val selGroup = menu.addSubMenu("${selectedPaths.size}件選択中")
            selGroup.add(0, NAV_ID_SELECT_ALL, 0, getString(R.string.action_select_all))
            selGroup.add(0, NAV_ID_INVERT, 0, getString(R.string.action_invert_selection))
            selGroup.add(0, NAV_ID_COPY, 0, getString(R.string.action_copy))
            selGroup.add(0, NAV_ID_CUT, 0, getString(R.string.action_cut))
            selGroup.add(0, NAV_ID_COMPRESS, 0, getString(R.string.action_compress))
            selGroup.add(0, NAV_ID_DELETE_SELECTED, 0, getString(R.string.action_delete))
                .setIcon(R.drawable.ic_delete)
        } else if (!isPickMode && !isCreateDocumentMode) {
            val opsGroup = menu.addSubMenu("操作")
            opsGroup.add(0, NAV_ID_NEW_FOLDER, 0, getString(R.string.action_new_folder))
            opsGroup.add(0, NAV_ID_NEW_FILE, 0, getString(R.string.action_new_file))
            opsGroup.add(0, NAV_ID_PASTE, 0, getString(R.string.action_paste))
                .isEnabled = !ClipboardHolder.isEmpty()
            opsGroup.add(0, NAV_ID_SELECTION_MODE, 0, getString(R.string.action_selection_mode))
            opsGroup.add(0, NAV_ID_REQUEST_SHIZUKU, 0, getString(R.string.menu_request_shizuku))
            opsGroup.add(0, NAV_ID_ROOT_CHECK, 0, getString(R.string.menu_root))
        }

        if (runAsPackage == null) {
            val placesGroup = menu.addSubMenu("よく使う場所")
            val places = linkedMapOf(
                "内部ストレージ" to "/storage/emulated/0",
                "Download" to "/storage/emulated/0/Download",
                "Android/data" to "/storage/emulated/0/Android/data",
                "デバイスのルート (/)" to "/",
                "/system" to "/system",
                "/data" to "/data"
            )
            var nextId = NAV_ID_PLACES_BASE
            for ((label, path) in places) {
                val id = nextId++
                val item = placesGroup.add(0, id, 0, label).setIcon(R.drawable.ic_folder)
                item.isCheckable = true
                item.isChecked = currentPath == path
                navPlacePaths[id] = path
            }

            val bookmarks = AppPreferences.safBookmarks
            if (bookmarks.isNotEmpty()) {
                val bookmarkGroup = menu.addSubMenu("外部ストレージ")
                var bookmarkId = NAV_ID_BOOKMARKS_BASE
                for ((name, path) in bookmarks) {
                    val id = bookmarkId++
                    val item = bookmarkGroup.add(0, id, 0, name).setIcon(R.drawable.ic_bookmark)
                    item.isCheckable = true
                    item.isChecked = currentPath == path
                    navBookmarkPaths[id] = path
                }
            }
            menu.add(0, NAV_ID_ADD_SAF, 0, "＋ 外部ストレージを追加").setIcon(R.drawable.ic_add)
        } else {
            // run-asセッションでは対象アプリのデータ領域の外への導線を出さない
            val placesGroup = menu.addSubMenu("よく使う場所")
            val item = placesGroup.add(0, NAV_ID_PLACES_BASE, 0, rootLabel)
                .setIcon(R.drawable.ic_folder)
            item.isCheckable = true
            item.isChecked = currentPath == rootPath
            navPlacePaths[NAV_ID_PLACES_BASE] = rootPath
        }

        val toolsGroup = menu.addSubMenu("ツール")
        toolsGroup.add(0, NAV_ID_GO_TO_PATH, 0, "パスを指定して移動")
            .setIcon(R.drawable.ic_path)
        if (runAsPackage == null) {
            toolsGroup.add(0, NAV_ID_JUMP_FOREGROUND, 0, getString(R.string.action_jump_foreground_app))
                .setIcon(R.drawable.ic_apps)
            toolsGroup.add(0, NAV_ID_APP_DATA, 0, getString(R.string.menu_app_data))
                .setIcon(R.drawable.ic_apps)
        }
        toolsGroup.add(0, NAV_ID_TERMUX, 0, getString(R.string.action_open_termux))
            .setIcon(R.drawable.ic_terminal)
        menu.add(0, NAV_ID_SETTINGS, 0, getString(R.string.menu_settings))
            .setIcon(R.drawable.ic_settings)
    }

    /**
     * SAF(ACTION_OPEN_DOCUMENT_TREE)でフォルダを選んでもらい、実際の絶対パスを
     * 推定してクイックアクセスに追加する。詳細は[SafPathResolver]のコメントを参照。
     * SAFの許可自体は「実パスを特定する」ためだけに使い、以降のファイル操作は
     * 通常通り特権シェル経由で行う(SAFのcontent://を経由し続けるわけではない)。
     */
    private fun launchSafTreePicker() {
        safTreePickerLauncher.launch(null)
    }

    private val safTreePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            // 永続化に失敗しても、今回のパス推定自体は試す
        }
        val resolvedPath = SafPathResolver.resolveTreeUriToPath(this, uri)
        if (resolvedPath == null) {
            MaterialAlertDialogBuilder(this)
                .setTitle("パスを特定できませんでした")
                .setMessage("選択された場所の実際の保存先を特定できませんでした。お使いの端末では、この方法での外部ストレージ追加に対応していない可能性があります。")
                .setPositiveButton("OK", null)
                .show()
                .also { GlassTheme.applyToDialog(it) }
            return@registerForActivityResult
        }
        val input = makeInputField(resolvedPath.substringAfterLast('/'), "ブックマーク名")
        MaterialAlertDialogBuilder(this)
            .setTitle("ブックマーク名")
            .setMessage("推定した保存先: $resolvedPath")
            .setView(input)
            .setPositiveButton("追加") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { resolvedPath.substringAfterLast('/') }
                AppPreferences.addSafBookmark(name, resolvedPath)
                rebuildNavigationDrawerMenu()
                loadDirectory(resolvedPath)
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    /** ラベルと余白のある入力欄を作る(素のEditTextを直接ダイアログへ入れない) */
    private fun makeInputField(initial: String, hint: String): android.widget.EditText {
        val density = resources.displayMetrics.density
        return android.widget.EditText(this).apply {
            setText(initial)
            this.hint = hint
            setSingleLine(true)
            setPadding(
                (20 * density).toInt(), (12 * density).toInt(),
                (20 * density).toInt(), (12 * density).toInt()
            )
            if (initial.isNotEmpty()) setSelection(initial.length)
        }
    }

    private fun showGoToPathDialog() {
        val input = makeInputField(currentPath, "絶対パス")
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.action_go_to_path))
            .setView(input)
            .setPositiveButton("移動") { _, _ ->
                val path = input.text.toString().trim()
                if (path.isEmpty()) return@setPositiveButton
                if (!path.startsWith("/")) {
                    Toast.makeText(this, "絶対パスを入力してください", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (runAsPackage != null && !ShellQuote.isSameOrDescendant(rootPath, path)) {
                    Toast.makeText(this, "このアプリのデータ領域の外へは移動できません", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                loadDirectory(path)
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    /**
     * `ps` で取得した実行中プロセスの一覧のうち、debuggableなアプリだけを選択肢として表示し、
     * 選んだアプリのデータ領域を新しいブラウザとして開く。
     *
     * 以前はAccessibilityServiceで「今画面に表示されているアプリ」を自動検知する方式を
     * 試みたが、com.android.systemui のオーバーレイウィンドウ(ステータスバー等)まで
     * 拾ってしまい実用に耐えなかったため、この一覧選択方式に置き換えている。
     */
    private fun jumpToForegroundApp() {
        binding.loadingOverlay.visibility = android.view.View.VISIBLE
        binding.loadingText.text = "実行中のアプリを確認しています…"
        lifecycleScope.launch(Dispatchers.IO) {
            val shell = ShellManager.current()
            if (!shell.isAvailable()) {
                withContext(Dispatchers.Main) {
                    binding.loadingOverlay.visibility = android.view.View.GONE
                    Toast.makeText(this@MainActivity, "実行中プロセスの取得にはShizukuまたはRootが必要です", Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            val running = com.privfm.explorer.fs.RunningAppsHelper.listRunningApps(shell)
                .map { it.packageName }.toSet()
            val debuggableApps = com.privfm.explorer.fs.DebuggableAppHelper.listDebuggableApps(this@MainActivity)
            val candidates = debuggableApps.filter { it.packageName in running }

            withContext(Dispatchers.Main) {
                binding.loadingOverlay.visibility = android.view.View.GONE
                if (candidates.isEmpty()) {
                    Toast.makeText(this@MainActivity, "実行中のdebuggableアプリが見つかりませんでした", Toast.LENGTH_LONG).show()
                    return@withContext
                }
                val labels = candidates.map { "${it.label} (${it.packageName})" }.toTypedArray()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(getString(R.string.action_jump_foreground_app))
                    .setItems(labels) { _, which ->
                        val app = candidates[which]
                        val intent = Intent(this@MainActivity, MainActivity::class.java).apply {
                            putExtra(EXTRA_ROOT_PATH, app.dataDir)
                            putExtra(EXTRA_RUN_AS_PACKAGE, app.packageName)
                            putExtra(EXTRA_TITLE, app.label)
                        }
                        startActivity(intent)
                    }
                    .show()
                    .also { GlassTheme.applyToDialog(it) }
            }
        }
    }

    // ---- パーミッション変更(chmod) ----

    private fun showChmodDialog(entry: FileEntry) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_chmod, null)
        val checks = listOf(
            R.id.chkOwnerRead, R.id.chkOwnerWrite, R.id.chkOwnerExec,
            R.id.chkGroupRead, R.id.chkGroupWrite, R.id.chkGroupExec,
            R.id.chkOtherRead, R.id.chkOtherWrite, R.id.chkOtherExec
        ).map { dialogView.findViewById<android.widget.CheckBox>(it) }

        // "drwxr-xr-x" のようなpermissions文字列末尾9文字を反映。
        // s/S(setuid/setgid)とt/T(sticky)は実行ビットと特殊ビットの両方を表す
        val perm = entry.permissions.takeLast(9).padStart(9, '-')
        val flags = perm.map { it != '-' }
        checks.forEachIndexed { i, cb -> cb.isChecked = flags.getOrElse(i) { false } }
        val chkSetuid = dialogView.findViewById<android.widget.CheckBox>(R.id.chkSetuid)
        val chkSetgid = dialogView.findViewById<android.widget.CheckBox>(R.id.chkSetgid)
        val chkSticky = dialogView.findViewById<android.widget.CheckBox>(R.id.chkSticky)
        chkSetuid.isChecked = perm.getOrNull(2) in listOf('s', 'S')
        chkSetgid.isChecked = perm.getOrNull(5) in listOf('s', 'S')

        chkSticky.isChecked = perm.getOrNull(8) in listOf('t', 'T')
        // チェックボックス ⇔ 8進数入力の双方向同期
        val octalInput = dialogView.findViewById<android.widget.EditText>(R.id.chmodOctalInput)
        var syncing = false
        fun currentOctal(): String {
            var mode = 0
            val bits = intArrayOf(0b100, 0b010, 0b001)
            for (group in 0 until 3) {
                var v = 0
                for (b in 0 until 3) if (checks[group * 3 + b].isChecked) v = v or bits[b]
                mode = mode or (v shl ((2 - group) * 3))
            }
            var special = 0
            if (chkSetuid.isChecked) special = special or 0b100
            if (chkSetgid.isChecked) special = special or 0b010
            if (chkSticky.isChecked) special = special or 0b001
            return if (special != 0) String.format(java.util.Locale.ROOT, "%d%03o", special, mode)
            else String.format(java.util.Locale.ROOT, "%03o", mode)
        }
        fun syncFromChecks() {
            if (syncing) return
            syncing = true
            octalInput.setText(currentOctal())
            syncing = false
        }
        (checks + listOf(chkSetuid, chkSetgid, chkSticky)).forEach { cb ->
            cb.setOnCheckedChangeListener { _, _ -> syncFromChecks() }
        }
        octalInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) = Unit
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) = Unit
            override fun afterTextChanged(editable: android.text.Editable?) {
                if (syncing) return
                val text = editable?.toString()?.trim().orEmpty()
                if (!text.matches(Regex("[0-7]{3,4}"))) return
                val padded = text.padStart(4, '0')
                val special = padded[0].digitToInt()
                syncing = true
                chkSetuid.isChecked = special and 0b100 != 0
                chkSetgid.isChecked = special and 0b010 != 0
                chkSticky.isChecked = special and 0b001 != 0
                for (group in 0 until 3) {
                    val v = padded[group + 1].digitToInt()
                    checks[group * 3].isChecked = v and 0b100 != 0
                    checks[group * 3 + 1].isChecked = v and 0b010 != 0
                    checks[group * 3 + 2].isChecked = v and 0b001 != 0
                }
                syncing = false
            }
        })
        syncFromChecks()

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.action_change_permissions))
            .setView(dialogView)
            .setPositiveButton("適用") { _, _ ->
                var mode = 0
                val bits = intArrayOf(0b100, 0b010, 0b001)
                for (group in 0 until 3) {
                    var groupVal = 0
                    for (b in 0 until 3) {
                        if (checks[group * 3 + b].isChecked) groupVal = groupVal or bits[b]
                    }
                    mode = mode or (groupVal shl ((2 - group) * 3))
                }
                var special = 0
                if (chkSetuid.isChecked) special = special or 0b100
                if (chkSetgid.isChecked) special = special or 0b010
                if (chkSticky.isChecked) special = special or 0b001
                val octal = if (special != 0) String.format(java.util.Locale.ROOT, "%d%03o", special, mode)
                else String.format("%03o", mode)
                lifecycleScope.launch(Dispatchers.IO) {
                    val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
                    val result = fs.chmod(entry.path, octal)
                    withContext(Dispatchers.Main) {
                        result.onSuccess {
                            Toast.makeText(this@MainActivity, "権限を $octal に変更しました", Toast.LENGTH_SHORT).show()
                            clearSearch()
                            loadDirectory(currentPath, clearSelection = false)
                        }.onFailure { Toast.makeText(this@MainActivity, "変更失敗: ${it.message}", Toast.LENGTH_LONG).show() }
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }


    /**
     * 操作メニューを表示する共通ヘルパー。[AppPreferences.useBottomSheetMenus]の設定に応じて、
     * 画面中央のダイアログ / 下からせり出すボトムシートのどちらかを出し分ける。
     * (開発者個人の好みを一方的に押し付けず、設定で選べるようにするため)
     */
    private fun showActionMenu(title: String, items: List<String>, onSelect: (Int) -> Unit) {
        if (AppPreferences.useBottomSheetMenus) {
            val sheet = BottomSheetDialog(this)
            val view = layoutInflater.inflate(R.layout.bottomsheet_action_menu, null)
            view.findViewById<android.widget.TextView>(R.id.actionSheetTitle).text = title
            val container = view.findViewById<android.widget.LinearLayout>(R.id.actionSheetItems)
            items.forEachIndexed { index, label ->
                val itemView = layoutInflater.inflate(R.layout.item_action_sheet, container, false)
                val textView = itemView.findViewById<android.widget.TextView>(R.id.actionItemText)
                textView.text = label
                if (label == getString(R.string.action_delete) || label == "削除") {
                    textView.setTextColor(getColor(R.color.danger))
                }
                itemView.setOnClickListener {
                    sheet.dismiss()
                    onSelect(index)
                }
                container.addView(itemView)
            }
            GlassTheme.applyToDialogSurface(view)
            sheet.setContentView(view)
            sheet.show()
            GlassTheme.applyAccentToWindow(sheet)
        } else {
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setItems(items.toTypedArray()) { _, which -> onSelect(which) }
                .show()
            GlassTheme.applyToDialog(dialog)
        }
    }

    /** FABタップ時に「新規フォルダ」「新規ファイル」を選ぶポップアップメニュー */
    private fun showCreateChoiceMenu(anchor: android.view.View) {
        val popup = android.widget.PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.action_new_folder)
        popup.menu.add(0, 2, 1, R.string.action_new_file)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showCreateDialog(isDirectory = true)
                2 -> showCreateDialog(isDirectory = false)
            }
            true
        }
        popup.show()
    }

    private fun showCreateDialog(isDirectory: Boolean) {
        val input = makeInputField("", if (isDirectory) "フォルダ名" else "ファイル名")
        MaterialAlertDialogBuilder(this)
            .setTitle(if (isDirectory) getString(R.string.action_new_folder) else getString(R.string.action_new_file))
            .setView(input)
            .setPositiveButton("作成") { _, _ ->
                val name = input.text.toString().trim()
                if (!ShellQuote.isValidEntryName(name)) {
                    Toast.makeText(this, "名前が不正です(/ や . .. は使えません)", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val newPath = "${currentPath.trimEnd('/')}/$name"
                lifecycleScope.launch(Dispatchers.IO) {
                    val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
                    val result = if (isDirectory) fs.mkdir(newPath) else fs.createEmptyFile(newPath)
                    withContext(Dispatchers.Main) {
                        result.onSuccess { loadDirectory(currentPath) }
                            .onFailure { Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show() }
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    // ---- 複数選択・クリップボード・圧縮 ----

    /** 全選択・反転の対象は表示中(検索・隠し・MIME絞り込み後)のエントリのみ */
    private fun selectableEntries(): List<FileEntry> = visibleEntries

    private fun selectAll() {
        selectedPaths.clear()
        selectedPaths.addAll(selectableEntries().map { it.path })
        if (selectedPaths.isEmpty()) { setSelectionMode(false); return }
        updateTitle()
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    private fun invertSelection() {
        val all = selectableEntries().map { it.path }
        val inverted = all.filterNot { selectedPaths.contains(it) }
        selectedPaths.clear()
        selectedPaths.addAll(inverted)
        if (selectedPaths.isEmpty()) { setSelectionMode(false); return }
        updateTitle()
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
    }

    private fun setSelectionMode(enabled: Boolean) {
        selectionMode = enabled
        if (!enabled) selectedPaths.clear()
        invalidateOptionsMenu()
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
        // 以前は "5件選択中" のような長い文言をタイトルに詰め込んでいたため、
        // 戻る矢印やメニューアイコンと合わせて表示スペースが狭く文字が潰れていた。
        // 選択モードであること自体はナビゲーションアイコンを「閉じる(×)」に
        // 差し替えることで示し、タイトルは短い件数表示のみにする。
        if (enabled) {
            supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_close)
        } else {
            supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_arrow_back)
        }
        updateTitle()
    }

    private fun toggleSelection(entry: FileEntry) {
        if (entry.isParentEntry) return
        if (!selectionMode) setSelectionMode(true)
        if (selectedPaths.contains(entry.path)) selectedPaths.remove(entry.path) else selectedPaths.add(entry.path)
        if (selectedPaths.isEmpty()) {
            // 選択数が0になったら、選択モード表示だけが空虚に残らないよう自動で解除する
            setSelectionMode(false)
        } else {
            updateTitle()
            adapter.notifyItemChangedForPath(entry.path)
        }
    }

    /** 検索語をクリアし、一覧を通常表示に戻す(検索結果に対する操作が完了した後などに呼ぶ) */
    private fun clearSearch() {
        if (searchQuery.isBlank()) return
        searchQuery = ""
        applyFilterAndSort()
        invalidateOptionsMenu()
    }

    private fun copySelectedToClipboard(mode: ClipboardHolder.Mode) {
        val entries = currentEntries.filter { selectedPaths.contains(it.path) }
            .map { ClipboardHolder.Entry(it.path, it.name, it.isDirectory) }
        ClipboardHolder.set(entries, mode, sourceRunAsPackage = runAsPackage)
        invalidateOptionsMenu()
        setSelectionMode(false)
        clearSearch()
        showClipboardReadySnackbar(entries.size, mode)
    }

    /**
     * コピー/切り取り後、Amaze File Manager等の一般的なファイルマネージャーと同様、
     * 一瞬で消えるToastだけでなく「あと何件貼り付け可能か」が分かる、押すまで
     * 消えないSnackbarを表示する(「貼り付け」「取消」ボタン付き)。
     * 以前はToastのみで、コピー内容を後から確認・取り消す手段が無かった。
     */
    private fun showClipboardReadySnackbar(count: Int, mode: ClipboardHolder.Mode) {
        val verb = if (mode == ClipboardHolder.Mode.CUT) "切り取り" else "コピー"
        val snackbar = com.google.android.material.snackbar.Snackbar
            .make(binding.fileListView, "$count 件を${verb}しました。貼り付け先へ移動してください(長押しで取消)", com.google.android.material.snackbar.Snackbar.LENGTH_INDEFINITE)
            .setAction("貼り付け") { pasteClipboard() }
            .setActionTextColor(com.privfm.explorer.util.GlassTheme.color(this, R.color.inverse_primary))
        snackbar.anchorView = binding.fabCreate
        snackbar.show()
        // Snackbarのアクションは1つだけのため、取消は長押しに割り当てる
        snackbar.view.setOnLongClickListener {
            ClipboardHolder.clear()
            invalidateOptionsMenu()
            snackbar.dismiss()
            Toast.makeText(this, "クリップボードを消しました", Toast.LENGTH_SHORT).show()
            true
        }
    }

    private enum class ConflictAction { SKIP, REPLACE, RENAME }

    private fun pasteClipboard() {
        if (ClipboardHolder.isEmpty()) return
        val items = ClipboardHolder.items
        val cutMode = ClipboardHolder.mode == ClipboardHolder.Mode.CUT
        val destDir = currentPath
        val destRunAs = runAsPackage
        val sourceRunAs = ClipboardHolder.sourceRunAsPackage
        lifecycleScope.launch(Dispatchers.IO) {
            val destFs = PrivilegedFileSystem(ShellManager.current(), destRunAs)
            val conflicts = items.filter {
                destFs.exists("${destDir.trimEnd('/')}/${it.name}") &&
                    !(sourceRunAs == destRunAs &&
                        ShellQuote.normalizePath(it.path) ==
                        ShellQuote.normalizePath("${destDir.trimEnd('/')}/${it.name}"))
            }
            withContext(Dispatchers.Main) {
                if (!AppPreferences.confirmBeforeOverwrite && conflicts.isNotEmpty()) {
                    // 確認オフでは競合はすべて置換として進める
                    val decisions = conflicts.associate { it.path to ConflictAction.REPLACE }
                    executePaste(items, cutMode, destDir, destRunAs, sourceRunAs, decisions)
                    return@withContext
                }
                resolveConflicts(conflicts, 0, mutableMapOf(), null) { decisions, cancelled ->
                    if (!cancelled) {
                        executePaste(items, cutMode, destDir, destRunAs, sourceRunAs, decisions)
                    }
                }
            }
        }
    }

    private fun resolveConflicts(
        conflicts: List<ClipboardHolder.Entry>,
        index: Int,
        decisions: MutableMap<String, ConflictAction>,
        applyAll: ConflictAction?,
        done: (Map<String, ConflictAction>, Boolean) -> Unit
    ) {
        if (index >= conflicts.size) { done(decisions, false); return }
        val item = conflicts[index]
        if (applyAll != null) {
            decisions[item.path] = applyAll
            resolveConflicts(conflicts, index + 1, decisions, applyAll, done)
            return
        }
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        layout.addView(android.widget.TextView(this).apply {
            tag = "no_glow" // ダイアログ本文相当の長文
            text = "${item.name} は既に存在します。どうしますか?"
        })
        val applyAllCheck = android.widget.CheckBox(this).apply {
            text = "すべてのファイルに適用する"
        }
        layout.addView(applyAllCheck)
        fun choose(action: ConflictAction) {
            decisions[item.path] = action
            resolveConflicts(
                conflicts, index + 1, decisions,
                if (applyAllCheck.isChecked) action else null, done
            )
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("上書き確認")
            .setView(layout)
            .setPositiveButton("置換") { _, _ -> choose(ConflictAction.REPLACE) }
            .setNeutralButton("名前を変更") { _, _ -> choose(ConflictAction.RENAME) }
            .setNegativeButton("スキップ") { _, _ -> choose(ConflictAction.SKIP) }
            .setOnCancelListener { done(decisions, true) }
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun executePaste(
        items: List<ClipboardHolder.Entry>,
        cutMode: Boolean,
        destDir: String,
        destRunAs: String?,
        sourceRunAs: String?,
        decisions: Map<String, ConflictAction>
    ) {
        binding.loadingOverlay.visibility = android.view.View.VISIBLE
        binding.loadingText.text = "貼り付け中: ${items.size}件"
        binding.loadingCancel.visibility = android.view.View.VISIBLE
        val cancelFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        binding.loadingCancel.setOnClickListener {
            fun doCancel() {
                cancelFlag.set(true)
                binding.loadingText.text = "キャンセル中…(作成した分を戻しています)"
                binding.loadingCancel.isEnabled = false
            }
            if (AppPreferences.confirmBeforeCancel) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("中止しますか?")
                    .setMessage("作成した分は戻されます。")
                    .setPositiveButton("中止する") { _, _ -> doCancel() }
                    .setNegativeButton("続ける", null)
                    .show()
                    .also { GlassTheme.applyToDialog(it) }
            } else {
                doCancel()
            }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val shell = ShellManager.current()
            val destFs = PrivilegedFileSystem(shell, destRunAs)
            val sourceFs = PrivilegedFileSystem(shell, sourceRunAs)
            val failed = mutableListOf<ClipboardHolder.Entry>()
            val created = mutableListOf<String>()
            val moved = mutableListOf<Pair<String, String>>()
            var okCount = 0
            var skipped = 0
            var cancelled = false
            for (item in items) {
                if (cancelFlag.get()) { cancelled = true; break }
                when (decisions[item.path]) {
                    ConflictAction.SKIP -> { skipped++; continue }
                    ConflictAction.REPLACE -> {
                        val dest = "${destDir.trimEnd('/')}/${item.name}"
                        val existingIsDir = destFs.isDirectory(dest)
                        if (destFs.delete(dest, recursive = existingIsDir).isFailure) {
                            failed += item; continue
                        }
                    }
                    else -> Unit
                }
                val result = pasteOne(
                    sourceFs, destFs, item, destDir, cutMode,
                    sameContext = sourceRunAs == destRunAs,
                    created = created, moved = moved,
                    isCancelled = { cancelFlag.get() }
                )
                if (result.isSuccess) okCount++ else {
                    if (cancelFlag.get()) { cancelled = true; break }
                    failed += item
                }
            }
            if (cancelled) {
                // ロールバック: 今回作った宛先を消し、移動済みは元の場所へ戻す。
                // 「置換」で先に消した既存ファイルは戻せない(確認済みの操作のため)。
                for (path in created.asReversed()) destFs.delete(path, recursive = true)
                for ((src, dest) in moved.asReversed()) destFs.rename(dest, src)
            }
            withContext(Dispatchers.Main) {
                binding.loadingOverlay.visibility = android.view.View.GONE
                binding.loadingCancel.visibility = android.view.View.GONE
                binding.loadingCancel.isEnabled = true
                Toast.makeText(
                    this@MainActivity,
                    if (cancelled) {
                        "貼り付けをキャンセルし、作成した分を戻しました"
                    } else {
                        "$okCount / ${items.size} 件を貼り付けました" +
                            (if (skipped > 0) "(スキップ ${skipped}件)" else "") +
                            if (failed.isNotEmpty()) "(失敗 ${failed.size}件はクリップボードに残しました)" else ""
                    },
                    Toast.LENGTH_LONG
                ).show()
                if (cutMode && !cancelled) {
                    if (failed.isEmpty()) ClipboardHolder.clear()
                    else ClipboardHolder.retainOnly(failed)
                }
                clearSearch()
                invalidateOptionsMenu()
                loadDirectory(currentPath, clearSelection = false)
            }
        }
    }

    private fun pasteOne(
        sourceFs: PrivilegedFileSystem,
        destFs: PrivilegedFileSystem,
        item: ClipboardHolder.Entry,
        destDir: String,
        cutMode: Boolean,
        sameContext: Boolean,
        created: MutableList<String> = mutableListOf(),
        moved: MutableList<Pair<String, String>> = mutableListOf(),
        isCancelled: () -> Boolean = { false }
    ): Result<Unit> {
        // フォルダを自身の子孫へ入れる操作は拒否する
        if (item.isDirectory && sameContext &&
            ShellQuote.isSameOrDescendant(item.path, destDir)
        ) {
            return Result.failure(IllegalArgumentException("フォルダを自身の中へ貼り付けできません"))
        }
        if (isCancelled()) return Result.failure(ArchiveUtil.CancelledException())
        val dest = resolveUniqueDestination(destFs, destDir, item.name)
        if (sameContext) {
            return if (cutMode) {
                destFs.rename(item.path, dest).onSuccess { moved += item.path to dest }
            } else {
                created += dest
                destFs.copy(item.path, dest)
            }
        }
        // 実行文脈が違う場合(通常領域⇔run-as等)はバイト列で転送する
        val transfer = transferEntry(sourceFs, destFs, item.path, dest, item.isDirectory, created, isCancelled)
        if (transfer.isFailure) return transfer
        return if (cutMode) sourceFs.delete(item.path, recursive = item.isDirectory)
        else Result.success(Unit)
    }

    /** 異なる実行文脈間へファイル/フォルダを再帰的に転送する */
    private fun transferEntry(
        sourceFs: PrivilegedFileSystem,
        destFs: PrivilegedFileSystem,
        srcPath: String,
        destPath: String,
        isDirectory: Boolean,
        created: MutableList<String> = mutableListOf(),
        isCancelled: () -> Boolean = { false }
    ): Result<Unit> {
        if (isCancelled()) return Result.failure(ArchiveUtil.CancelledException())
        if (!isDirectory) {
            val bytes = sourceFs.readFile(srcPath).getOrElse { return Result.failure(it) }
            if (isCancelled()) return Result.failure(ArchiveUtil.CancelledException())
            created += destPath
            return destFs.writeFile(destPath, bytes)
        }
        created += destPath
        destFs.mkdir(destPath).getOrElse { return Result.failure(it) }
        val children = sourceFs.listDirectory(srcPath).getOrElse { return Result.failure(it) }
        for (child in children) {
            val result = transferEntry(
                sourceFs, destFs, child.path,
                "${destPath.trimEnd('/')}/${child.name}", child.isDirectory, created, isCancelled
            )
            if (result.isFailure) return result
        }
        return Result.success(Unit)
    }

    /**
     * 貼り付け先に同名のエントリが既にある場合、"name (1).ext"のように
     * 末尾へ連番を振って衝突しないパスを返す(拡張子はできるだけ保持する)。
     */
    private fun resolveUniqueDestination(fs: PrivilegedFileSystem, destDir: String, originalName: String): String {
        val baseDir = destDir.trimEnd('/')
        var candidate = "$baseDir/$originalName"
        if (!fs.exists(candidate)) return candidate
        val dotIndex = originalName.lastIndexOf('.')
        val hasExt = dotIndex > 0
        val stem = if (hasExt) originalName.substring(0, dotIndex) else originalName
        val ext = if (hasExt) originalName.substring(dotIndex) else ""
        var counter = 1
        while (true) {
            candidate = "$baseDir/$stem ($counter)$ext"
            if (!fs.exists(candidate)) return candidate
            counter++
        }
    }

    private fun confirmDeleteSelected() {
        val count = selectedPaths.size
        if (count == 0) return
        val targets = currentEntries.filter { selectedPaths.contains(it.path) }
        val performDelete: () -> Unit = {
            lifecycleScope.launch(Dispatchers.IO) {
                val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
                var okCount = 0
                for (t in targets) {
                    if (fs.delete(t.path, recursive = t.isDirectory).isSuccess) okCount++
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "$okCount / ${targets.size} 件削除しました", Toast.LENGTH_SHORT).show()
                    setSelectionMode(false)
                    clearSearch()
                    loadDirectory(currentPath, clearSelection = false)
                }
            }
        }
        if (!AppPreferences.confirmBeforeDelete) { performDelete(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("削除確認")
            .setMessage("$count 件を削除しますか?")
            .setPositiveButton("削除") { _, _ -> performDelete() }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    /** 圧縮先として選べる形式(RARはライセンス上、展開専用のため含めない) */
    private val compressibleFormats = listOf(
        "ZIP (.zip)" to ArchiveUtil.Format.ZIP,
        "7z (.7z)" to ArchiveUtil.Format.SEVEN_Z,
        "TAR (.tar)" to ArchiveUtil.Format.TAR,
        "TAR.GZ (.tar.gz)" to ArchiveUtil.Format.TAR_GZ,
        "TAR.BZ2 (.tar.bz2)" to ArchiveUtil.Format.TAR_BZ2,
        "TAR.XZ (.tar.xz)" to ArchiveUtil.Format.TAR_XZ,
    )

    private fun compressSelected() {
        val targets = currentEntries.filter { selectedPaths.contains(it.path) }
        compressEntries(targets, afterStart = { setSelectionMode(false) })
    }

    /** 単一ファイル/フォルダの長押しメニューから直接圧縮する */
    private fun compressSingle(entry: FileEntry) {
        compressEntries(listOf(entry))
    }

    private fun compressEntries(targets: List<FileEntry>, afterStart: () -> Unit = {}) {
        if (targets.isEmpty()) return
        // 形式に応じてレベル等の項目を連動表示するカスケードダイアログ。
        // 形式ごとに使える項目だけを有効化する(暗号化はZIP/7z、レベルはTAR無効など)。
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        val defaultBase = if (targets.size == 1) {
            if (targets[0].isDirectory) targets[0].name
            else targets[0].name.substringBeforeLast('.', targets[0].name).ifEmpty { targets[0].name }
        } else "archive"
        val nameInput = makeInputField("$defaultBase.zip", "アーカイブ名") // 拡張子はrefreshCascadeで既定形式へ合わせる
        layout.addView(nameInput)

        var selectedFormat = ArchiveUtil.Format.entries.find {
            it.name == AppPreferences.compressDefaultFormat
        } ?: ArchiveUtil.Format.ZIP
        var selectedLevel = AppPreferences.compressDefaultLevel
        var selectedEncryption = ArchiveUtil.Encryption.entries.find {
            it.name == AppPreferences.compressDefaultEncryption
        } ?: ArchiveUtil.Encryption.NONE
        var selectedSplitBytes = AppPreferences.compressDefaultSplitBytes
        val formatLabels = compressibleFormats.map { it.first }
        val formatButton = android.widget.Button(this).apply {
            text = "形式: " + compressibleFormats.first { it.second == selectedFormat }.first
        }
        val levelButton = android.widget.Button(this)
        val encryptionButton = android.widget.Button(this)
        val passwordInput = makeInputField("", "パスワード").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            visibility = android.view.View.GONE
        }
        val splitButton = android.widget.Button(this)
        val noteView = android.widget.TextView(this).apply {
            tag = "no_glow" // 長文注記
            textSize = 12f
        }
        fun extOf(format: ArchiveUtil.Format) = when (format) {
            ArchiveUtil.Format.ZIP -> ".zip"
            ArchiveUtil.Format.SEVEN_Z -> ".7z"
            ArchiveUtil.Format.TAR -> ".tar"
            ArchiveUtil.Format.TAR_GZ -> ".tar.gz"
            ArchiveUtil.Format.TAR_BZ2 -> ".tar.bz2"
            ArchiveUtil.Format.TAR_XZ -> ".tar.xz"
            else -> ".zip"
        }
        fun refreshCascade() {
            val ext = extOf(selectedFormat)
            val current = nameInput.text.toString()
            val stem = compressibleFormats.map { extOf(it.second) }
                .firstOrNull { current.endsWith(it) }
                ?.let { current.dropLast(it.length) } ?: current
            nameInput.setText(stem + ext)
            val levelSupported = selectedFormat != ArchiveUtil.Format.TAR
            levelButton.isEnabled = levelSupported
            levelButton.text = if (!levelSupported) {
                "圧縮レベル: TARは無圧縮のため無効"
            } else {
                "圧縮レベル: " + when (selectedLevel) {
                    -1 -> "標準"; 0 -> "無圧縮(Store)"; 1 -> "最速"; 9 -> "最高"; else -> selectedLevel.toString()
                }
            }
            val encryptionSupported = selectedFormat == ArchiveUtil.Format.ZIP ||
                selectedFormat == ArchiveUtil.Format.SEVEN_Z
            if (!encryptionSupported) selectedEncryption = ArchiveUtil.Encryption.NONE
            if (selectedFormat == ArchiveUtil.Format.SEVEN_Z &&
                selectedEncryption == ArchiveUtil.Encryption.ZIP_CRYPTO
            ) {
                selectedEncryption = ArchiveUtil.Encryption.AES256
            }
            encryptionButton.isEnabled = encryptionSupported
            encryptionButton.text = "暗号化: " + when {
                !encryptionSupported -> "この形式では未対応"
                selectedEncryption == ArchiveUtil.Encryption.NONE -> "なし"
                selectedEncryption == ArchiveUtil.Encryption.AES256 -> "AES-256"
                else -> "ZipCrypto(互換性優先・弱い)"
            }
            passwordInput.visibility = if (selectedEncryption == ArchiveUtil.Encryption.NONE) {
                android.view.View.GONE
            } else {
                android.view.View.VISIBLE
            }
            splitButton.text = "分割: " + when (selectedSplitBytes) {
                0L -> "しない"
                else -> "${selectedSplitBytes / 1024 / 1024}MBごと (.001, .002…)"
            }
            noteView.text = "RAR作成はライセンス上行いません。分割片は先頭(.001)を開くと連結して展開できます"
        }
        formatButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("形式")
                .setItems(formatLabels.toTypedArray()) { _, which ->
                    selectedFormat = compressibleFormats[which].second
                    formatButton.text = "形式: ${formatLabels[which]}"
                    refreshCascade()
                }.show()
                .also { GlassTheme.applyToDialog(it) }
        }
        levelButton.setOnClickListener {
            val levels = listOf("標準" to -1, "無圧縮(Store)" to 0, "最速" to 1,
                "高速" to 3, "標準(6)" to 6, "最高" to 9)
            MaterialAlertDialogBuilder(this)
                .setTitle("圧縮レベル")
                .setItems(levels.map { it.first }.toTypedArray()) { _, which ->
                    selectedLevel = levels[which].second
                    refreshCascade()
                }.show()
                .also { GlassTheme.applyToDialog(it) }
        }
        encryptionButton.setOnClickListener {
            val options = if (selectedFormat == ArchiveUtil.Format.ZIP) {
                listOf(
                    "なし" to ArchiveUtil.Encryption.NONE,
                    "AES-256" to ArchiveUtil.Encryption.AES256,
                    "ZipCrypto(互換性優先・弱い)" to ArchiveUtil.Encryption.ZIP_CRYPTO
                )
            } else {
                listOf(
                    "なし" to ArchiveUtil.Encryption.NONE,
                    "AES-256" to ArchiveUtil.Encryption.AES256
                )
            }
            MaterialAlertDialogBuilder(this)
                .setTitle("暗号化")
                .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                    selectedEncryption = options[which].second
                    refreshCascade()
                }.show()
                .also { GlassTheme.applyToDialog(it) }
        }
        splitButton.setOnClickListener {
            val options = listOf(
                "分割しない" to 0L,
                "10MBごと" to 10L * 1024 * 1024,
                "100MBごと" to 100L * 1024 * 1024,
                "700MBごと" to 700L * 1024 * 1024
            )
            MaterialAlertDialogBuilder(this)
                .setTitle("分割サイズ")
                .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                    selectedSplitBytes = options[which].second
                    refreshCascade()
                }.show()
                .also { GlassTheme.applyToDialog(it) }
        }
        layout.addView(formatButton)
        layout.addView(levelButton)
        layout.addView(encryptionButton)
        layout.addView(passwordInput)
        layout.addView(splitButton)
        val deleteAfterCheck = android.widget.CheckBox(this).apply {
            text = "圧縮後に元ファイルを削除"
            isChecked = AppPreferences.compressDeleteAfterDefault
        }
        val individualCheck = android.widget.CheckBox(this).apply {
            text = "個別アーカイブを作成"
            isEnabled = targets.size > 1
        }
        layout.addView(deleteAfterCheck)
        layout.addView(individualCheck)
        layout.addView(noteView)
        refreshCascade()

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.action_compress))
            .setView(layout)
            .setPositiveButton("圧縮") { _, _ ->
                val ext = extOf(selectedFormat)
                val rawName = nameInput.text.toString().trim()
                val name = if (rawName.endsWith(ext)) rawName else "$rawName$ext"
                if (!ShellQuote.isValidEntryName(name) || name == ext) {
                    Toast.makeText(this, "アーカイブ名が不正です", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val password = passwordInput.text.toString()
                if (selectedEncryption != ArchiveUtil.Encryption.NONE && password.isEmpty()) {
                    Toast.makeText(this, "暗号化にはパスワードが必要です", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                if (individualCheck.isChecked && targets.size > 1) {
                    targets.forEach { target ->
                        val stem = if (target.isDirectory) target.name
                            else target.name.substringBeforeLast('.', target.name)
                        val dest = "${currentPath.trimEnd('/')}/$stem$ext"
                        startCompress(
                            listOf(target), dest, {}, selectedLevel, deleteAfterCheck.isChecked,
                            selectedFormat, selectedEncryption, password, selectedSplitBytes
                        )
                    }
                    afterStart()
                } else {
                    val destPath = "${currentPath.trimEnd('/')}/$name"
                    confirmOverwriteIfExists(destPath) {
                        startCompress(
                            targets, destPath, afterStart, selectedLevel, deleteAfterCheck.isChecked,
                            selectedFormat, selectedEncryption, password, selectedSplitBytes
                        )
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun startCompress(
        targets: List<FileEntry>,
        destPath: String,
        afterStart: () -> Unit,
        level: Int = -1,
        deleteAfter: Boolean = false,
        format: ArchiveUtil.Format = ArchiveUtil.Format.ZIP,
        encryption: ArchiveUtil.Encryption = ArchiveUtil.Encryption.NONE,
        password: String = "",
        splitBytes: Long = 0L
    ) {
        ensureNotificationPermission()
        ClipboardHolder.enqueueArchiveTargets(targets)
        val svcIntent = Intent(this, ArchiveService::class.java).apply {
            putExtra(ArchiveService.EXTRA_ACTION, ArchiveService.ACTION_COMPRESS)
            putExtra(ArchiveService.EXTRA_RUN_AS_PACKAGE, runAsPackage)
            putExtra(ArchiveService.EXTRA_DEST_PATH, destPath)
            putExtra(ArchiveService.EXTRA_REFRESH_PATH, currentPath)
            putExtra(ArchiveService.EXTRA_LEVEL, level)
            putExtra(ArchiveService.EXTRA_DELETE_AFTER, deleteAfter)
            putExtra(ArchiveService.EXTRA_FORMAT, format.name)
            putExtra(ArchiveService.EXTRA_ENCRYPTION, encryption.name)
            if (password.isNotEmpty()) putExtra(ArchiveService.EXTRA_PASSWORD, password)
            putExtra(ArchiveService.EXTRA_SPLIT_BYTES, splitBytes)
            putExtra(ArchiveService.EXTRA_SEVEN_Z_METHOD, AppPreferences.sevenZMethod.name)
            putExtra(ArchiveService.EXTRA_CHARSET, AppPreferences.compressCharset)
        }
        startForegroundServiceCompat(svcIntent)
        afterStart()
        clearSearch()
        Toast.makeText(this, "バックグラウンドで圧縮を開始しました", Toast.LENGTH_SHORT).show()
    }

    /** 出力先が既にあれば上書き確認を挟む */
    private fun confirmOverwriteIfExists(path: String, onProceed: () -> Unit) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val exists = fs.exists(path)
            withContext(Dispatchers.Main) {
                if (!exists || !AppPreferences.confirmBeforeOverwrite) {
                    onProceed()
                } else {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("上書き確認")
                        .setMessage("${path.substringAfterLast('/')} は既に存在します。上書きしますか?")
                        .setPositiveButton("上書き") { _, _ -> onProceed() }
                        .setNegativeButton("キャンセル", null)
                        .show()
                        .also { GlassTheme.applyToDialog(it) }
                }
            }
        }
    }

    /**
     * アーカイブ展開。ZIP/TAR系/7Z/RARいずれも本アプリ内蔵の純Javaライブラリで直接展開する
     * (Apache Commons Compress / junrar。ネイティブツールへの依存やShizuku越しのPATH探索は不要)。
     * RARは読み取り専用として扱う(UnRARライセンス条項に基づく)。
     */
    private fun extractArchive(entry: FileEntry) {
        val format = ArchiveUtil.detectFormat(entry.name)
        if (format == null) {
            Toast.makeText(this, "未対応の書庫形式です", Toast.LENGTH_SHORT).show()
            return
        }
        val baseName = archiveBaseName(entry.name)
        val destDir = "${currentPath.trimEnd('/')}/$baseName"
        confirmOverwriteIfExists(destDir) {
            startExtract(entry, destDir)
        }
    }

    /** foo.bar.zip -> foo.bar、archive.tar.gz -> archive、.foo.zip -> .foo */
    private fun archiveBaseName(fileName: String): String {
        val lower = fileName.lowercase()
        val knownSuffixes = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tgz", ".tbz2", ".txz")
        for (suffix in knownSuffixes) {
            if (lower.endsWith(suffix)) {
                return fileName.dropLast(suffix.length).ifEmpty { "extracted" }
            }
        }
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName.ifEmpty { "extracted" }
    }

    private fun startExtract(
        entry: FileEntry, destDir: String,
        password: String? = null, onlyEntry: String? = null
    ) {
        ensureNotificationPermission()
        val svcIntent = Intent(this, ArchiveService::class.java).apply {
            putExtra(ArchiveService.EXTRA_ACTION, ArchiveService.ACTION_EXTRACT)
            putExtra(ArchiveService.EXTRA_RUN_AS_PACKAGE, runAsPackage)
            putExtra(ArchiveService.EXTRA_SOURCE_PATH, entry.path)
            putExtra(ArchiveService.EXTRA_DEST_PATH, destDir)
            putExtra(ArchiveService.EXTRA_REFRESH_PATH, currentPath)
            if (!password.isNullOrEmpty()) putExtra(ArchiveService.EXTRA_PASSWORD, password)
            if (onlyEntry != null) putExtra(ArchiveService.EXTRA_ONLY_ENTRY, onlyEntry)
        }
        startForegroundServiceCompat(svcIntent)
        clearSearch()
        Toast.makeText(this, "バックグラウンドで展開を開始しました", Toast.LENGTH_SHORT).show()
    }

    private fun startForegroundServiceCompat(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    // ---- ファイルを開く ----

    private fun onEntryClicked(entry: FileEntry) {
        if (entry.isParentEntry) {
            if (selectionMode) setSelectionMode(false)
            loadDirectory(entry.path)
            return
        }
        if (entry.isDirectory) {
            loadDirectory(entry.path)
            return
        }
        if (entry.isSymlink) {
            // リンク先がディレクトリなら移動し、そうでなければ通常のファイルとして扱う
            lifecycleScope.launch(Dispatchers.IO) {
                val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
                val isDir = fs.isDirectory(entry.path)
                withContext(Dispatchers.Main) {
                    if (isDir) {
                        loadDirectory(entry.path)
                    } else if (isPickMode) {
                        if (allowMultiplePick) toggleSelection(entry) else pickedPath(entry)
                    } else if (!isCreateDocumentMode) {
                        openWithDefaultAction(entry)
                    }
                }
            }
            return
        }
        if (entry.isSpecialFile) {
            Toast.makeText(this, "特殊ファイル(デバイス/FIFO/ソケット)は開けません", Toast.LENGTH_SHORT).show()
            return
        }
        if (isPickMode) {
            if (allowMultiplePick) toggleSelection(entry) else pickedPath(entry)
            return
        }
        if (isCreateDocumentMode) return
        openWithDefaultAction(entry)
    }


    /**
     * 既定操作。拡張子だけでなくマジックナンバーで判定し、
     * アーカイブは専用シート、テキストはエディタ、メディアは外部アプリ、
     * バイナリはHexビューアへ直接開く。開き方の指定は長押しから。
     */
    private fun openWithDefaultAction(entry: FileEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val head = fs.peekFile(entry.path, 512).getOrNull() ?: ByteArray(0)
            val detected = FileTypeDetector.detectByMagic(head)
            val archiveFormat = FileTypeDetector.archiveFormatFor(detected, entry.name)
            withContext(Dispatchers.Main) {
                when {
                    archiveFormat != null -> when (AppPreferences.archiveOpenAction) {
                        ArchiveOpenAction.MENU -> showArchiveSheet(entry, archiveFormat)
                        ArchiveOpenAction.BROWSE -> browseArchive(entry, archiveFormat)
                        ArchiveOpenAction.EXTRACT_HERE -> startExtract(entry, currentPath)
                    }
                    detected in listOf(
                        FileTypeDetector.Detected.PNG, FileTypeDetector.Detected.JPEG,
                        FileTypeDetector.Detected.GIF, FileTypeDetector.Detected.WEBP,
                        FileTypeDetector.Detected.MP4, FileTypeDetector.Detected.MP3,
                        FileTypeDetector.Detected.OGG, FileTypeDetector.Detected.PDF
                    ) -> openWithSystemChooser(entry, runAsPackage)
                    FileTypeDetector.shouldOpenAsText(entry.name, head) ->
                        openInternalEditor(entry.path, runAsPackage)
                    FileTypeDetector.iconCategory(entry.name) in listOf(
                        FileTypeDetector.IconCategory.IMAGE, FileTypeDetector.IconCategory.VIDEO,
                        FileTypeDetector.IconCategory.AUDIO, FileTypeDetector.IconCategory.PDF
                    ) -> openWithSystemChooser(entry, runAsPackage)
                    else -> openBinaryViewer(entry.path, runAsPackage)
                }
            }
        }
    }

    private fun showArchiveSheet(entry: FileEntry, format: ArchiveUtil.Format) {
        val isApk = entry.name.lowercase().let {
            it.endsWith(".apk") || it.endsWith(".xapk") || it.endsWith(".apks")
        }
        val baseName = archiveBaseName(entry.name)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("中身を閲覧" to { browseArchive(entry, format) })
        actions.add("ここに展開" to { startExtract(entry, currentPath) })
        actions.add("./$baseName/ に展開" to { extractArchive(entry) })
        actions.add("展開先を指定…" to {
            val input = makeInputField(currentPath, "展開先ディレクトリ")
            MaterialAlertDialogBuilder(this)
                .setTitle("展開先を指定")
                .setView(input)
                .setPositiveButton("展開") { _, _ ->
                    val dest = input.text.toString().trim()
                    if (dest.isBlank() || dest == "/") {
                        Toast.makeText(this, "展開先が不正です", Toast.LENGTH_SHORT).show()
                    } else {
                        startExtract(entry, dest)
                    }
                }
                .setNegativeButton("キャンセル", null)
                .show()
                .also { GlassTheme.applyToDialog(it) }
        })
        actions.add("パスワード付きで展開…" to {
            promptArchivePassword { password -> startExtract(entry, currentPath, password) }
        })
        actions.add("テスト(破損チェック)" to { testArchive(entry, format) })
        if (isApk) {
            actions.add("インストール" to {
                openWithSystemChooser(
                    entry, runAsPackage,
                    mimeOverride = "application/vnd.android.package-archive"
                )
            })
        }
        actions.add("開き方を指定" to { showOpenWithChooser(entry) })
        showActionMenu(entry.name, actions.map { it.first }) { which -> actions[which].second() }
    }

    private fun promptArchivePassword(onPassword: (String) -> Unit) {
        val input = makeInputField("", "パスワード").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("アーカイブのパスワード")
            .setView(input)
            .setPositiveButton("OK") { _, _ -> onPassword(input.text.toString()) }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    /**
     * アーカイブ内VFS閲覧。フォルダ単位で辿り、ファイルは個別に開く/展開できる。
     * パスワード付きで一覧が取れない場合はパスワード入力へ回す。
     */
    private fun browseArchive(
        entry: FileEntry, format: ArchiveUtil.Format,
        prefix: String = "", password: String? = null
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val result = ArchiveUtil.listEntries(fs, entry.path, format, password)
            withContext(Dispatchers.Main) {
                result.onSuccess { entries ->
                    if (entries.isEmpty()) {
                        Toast.makeText(this@MainActivity, "空のアーカイブです", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    // prefix直下の子だけを集める(明示フォルダが無い形式でも階層を合成する)
                    data class Child(val name: String, val fullPath: String, val isDir: Boolean, val size: Long)
                    val children = linkedMapOf<String, Child>()
                    for (e in entries) {
                        val rel = ArchiveUtil.safeEntryPath(e.name) ?: continue
                        if (prefix.isNotEmpty() && !rel.startsWith("$prefix/")) continue
                        val rest = if (prefix.isEmpty()) rel else rel.removePrefix("$prefix/")
                        if (rest.isEmpty()) continue
                        val first = rest.substringBefore('/')
                        val isDir = rest.contains('/') || e.isDirectory
                        val full = if (prefix.isEmpty()) first else "$prefix/$first"
                        val existing = children[first]
                        if (existing == null || (isDir && !existing.isDir)) {
                            children[first] = Child(first, full, isDir, if (isDir) -1 else e.sizeBytes)
                        }
                    }
                    val sorted = children.values.sortedWith(
                        compareByDescending<Child> { it.isDir }.thenBy { it.name.lowercase() }
                    )
                    val labels = mutableListOf<String>()
                    if (prefix.isNotEmpty()) labels += ".."
                    labels += sorted.map {
                        (if (it.isDir) "[フォルダ] " else "") + it.name +
                            if (!it.isDir && it.size >= 0) "  (${formatSizeHuman(it.size)})" else ""
                    }
                    val title = if (prefix.isEmpty()) "${entry.name} (${entries.size}件)"
                        else "${entry.name} / $prefix"
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(title)
                        .setItems(labels.toTypedArray()) { _, which ->
                            val offset = if (prefix.isNotEmpty()) 1 else 0
                            if (prefix.isNotEmpty() && which == 0) {
                                val parent = prefix.substringBeforeLast('/', "")
                                browseArchive(entry, format, parent, password)
                            } else {
                                val child = sorted[which - offset]
                                if (child.isDir) {
                                    showArchiveFolderActions(entry, format, child.fullPath, password)
                                } else {
                                    showArchiveFileActions(entry, format, child.fullPath, password)
                                }
                            }
                        }
                        .setPositiveButton("閉じる", null)
                        .show()
                        .also { GlassTheme.applyToDialog(it) }
                }.onFailure { error ->
                    if (password == null &&
                        (format == ArchiveUtil.Format.ZIP || format == ArchiveUtil.Format.SEVEN_Z)
                    ) {
                        promptArchivePassword { pw -> browseArchive(entry, format, prefix, pw) }
                    } else {
                        Toast.makeText(
                            this@MainActivity, "一覧取得失敗: ${error.message}", Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun showArchiveFolderActions(
        entry: FileEntry, format: ArchiveUtil.Format, folderPath: String, password: String?
    ) {
        val actions = listOf<Pair<String, () -> Unit>>(
            "開く" to { browseArchive(entry, format, folderPath, password) },
            "このフォルダだけここに展開" to {
                startExtract(entry, currentPath, password, onlyEntry = folderPath)
            }
        )
        showActionMenu(folderPath, actions.map { it.first }) { which -> actions[which].second() }
    }

    private fun showArchiveFileActions(
        entry: FileEntry, format: ArchiveUtil.Format, filePath: String, password: String?
    ) {
        val actions = listOf<Pair<String, () -> Unit>>(
            "開く" to { openArchiveEntry(entry, format, filePath, password) },
            "このファイルだけここに展開" to {
                startExtract(entry, currentPath, password, onlyEntry = filePath)
            }
        )
        showActionMenu(filePath.substringAfterLast('/'), actions.map { it.first }) { which ->
            actions[which].second()
        }
    }

    /** VFS内の1ファイルを取り出して、種別に応じた既定操作で開く */
    private fun openArchiveEntry(
        entry: FileEntry, format: ArchiveUtil.Format, filePath: String, password: String?
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val result = ArchiveUtil.readEntry(fs, entry.path, filePath, format, password)
            withContext(Dispatchers.Main) {
                result.onSuccess { bytes ->
                    val name = filePath.substringAfterLast('/')
                    try {
                        val cacheFile = ExternalOpener.cacheFile(this@MainActivity, bytes, name)
                        val head = bytes.copyOfRange(0, minOf(bytes.size, 512))
                        when {
                            FileTypeDetector.shouldOpenAsText(name, head) ->
                                openInternalEditor(cacheFile.absolutePath, null)
                            FileTypeDetector.iconCategory(name) in listOf(
                                FileTypeDetector.IconCategory.IMAGE,
                                FileTypeDetector.IconCategory.VIDEO,
                                FileTypeDetector.IconCategory.AUDIO,
                                FileTypeDetector.IconCategory.PDF
                            ) -> {
                                val uri = ExternalOpener.uriForCacheFile(this@MainActivity, cacheFile)
                                val mime = ExternalOpener.mimeTypeFor(name)
                                if (ExternalOpener.canResolve(this@MainActivity, uri, mime)) {
                                    startActivity(
                                        ExternalOpener.buildChooserIntent(
                                            this@MainActivity, uri, mime, "$name を開く"
                                        )
                                    )
                                } else {
                                    openBinaryViewer(cacheFile.absolutePath, null)
                                }
                            }
                            else -> openBinaryViewer(cacheFile.absolutePath, null)
                        }
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "開けませんでした: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }.onFailure { error ->
                    if (password == null &&
                        (format == ArchiveUtil.Format.ZIP || format == ArchiveUtil.Format.SEVEN_Z)
                    ) {
                        promptArchivePassword { pw -> openArchiveEntry(entry, format, filePath, pw) }
                    } else {
                        Toast.makeText(
                            this@MainActivity, "取り出し失敗: ${error.message}", Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun testArchive(entry: FileEntry, format: ArchiveUtil.Format, password: String? = null) {
        Toast.makeText(this, "テスト中…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val result = ArchiveUtil.testArchive(fs, entry.path, format, password)
            withContext(Dispatchers.Main) {
                result.onSuccess { count ->
                    Toast.makeText(this@MainActivity, "正常です(${count}件)", Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    if (password == null &&
                        (format == ArchiveUtil.Format.ZIP || format == ArchiveUtil.Format.SEVEN_Z)
                    ) {
                        promptArchivePassword { pw -> testArchive(entry, format, pw) }
                    } else {
                        Toast.makeText(
                            this@MainActivity, "破損の可能性: ${error.message}", Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun openInternalEditor(path: String, runAsPkg: String?) {
        val intent = Intent(this, TextEditorActivity::class.java).apply {
            putExtra(TextEditorActivity.EXTRA_PATH, path)
            putExtra(TextEditorActivity.EXTRA_RUN_AS_PACKAGE, runAsPkg)
        }
        startActivity(intent)
    }

    private fun openBinaryViewer(path: String, runAsPkg: String?) {
        val intent = Intent(this, BinaryViewerActivity::class.java).apply {
            putExtra(TextEditorActivity.EXTRA_PATH, path)
            putExtra(TextEditorActivity.EXTRA_RUN_AS_PACKAGE, runAsPkg)
        }
        startActivity(intent)
    }

    /**
     * privileged経路で読んだファイルをアプリキャッシュへコピーし、
     * FileProvider経由でAndroid標準のACTION_VIEWチューザーに渡す(読み書き両方の権限を付与)。
     * 戻ってきたとき(onResume)にキャッシュファイルのmtimeが変化していれば、
     * 「特権パスへ書き戻すか」を確認する(debuggableアプリのデータを外部エディタで
     * 編集できない問題への対応)。
     */
    private fun openWithSystemChooser(entry: FileEntry, runAsPkg: String?, mimeOverride: String? = null) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPkg)

            // 特権経路(Shizuku/Root/run-as)で読んだファイルは、シェル側でbase64化してから
            // このアプリのプロセスメモリを経由してデコードする方式のため、あまりに巨大な
            // ファイルだとメモリ不足でアプリごと落ちてしまっていた。事前にサイズを確認し、
            // 安全に扱える範囲を超える場合は無理に読み込まず、理由を添えて中止する。
            val size = fs.fileSize(entry.path).getOrNull()
            if (size != null && size > MAX_EXTERNAL_OPEN_BYTES) {
                withContext(Dispatchers.Main) { showFileTooLargeDialog(entry.name, size) }
                return@launch
            }

            val mime = mimeOverride ?: ExternalOpener.mimeTypeFor(entry.name)
            val result = fs.readFile(entry.path)
            withContext(Dispatchers.Main) {
                result.onSuccess { bytes ->
                    try {
                        val cacheFile = ExternalOpener.cacheFile(this@MainActivity, bytes, entry.name)
                        val uri = ExternalOpener.uriForCacheFile(this@MainActivity, cacheFile)
                        if (ExternalOpener.canResolve(this@MainActivity, uri, mime)) {
                            pendingEdit = PendingEdit(cacheFile, entry.path, runAsPkg, cacheFile.lastModified())
                            startActivity(ExternalOpener.buildChooserIntent(this@MainActivity, uri, mime, "${entry.name} を開く"))
                        } else {
                            Toast.makeText(this@MainActivity, "対応する外部アプリが見つかりません。内部ビューアで開きます", Toast.LENGTH_SHORT).show()
                            openBinaryViewer(entry.path, runAsPkg)
                        }
                    } catch (e: OutOfMemoryError) {
                        Toast.makeText(this@MainActivity, "メモリ不足のため開けませんでした(ファイルが大きすぎます)", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "開けませんでした: ${e.message}", Toast.LENGTH_LONG).show()
                        openBinaryViewer(entry.path, runAsPkg)
                    }
                }.onFailure {
                    Toast.makeText(this@MainActivity, "読み込み失敗: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * GET_CONTENT/PICKで呼び出された場合の「ファイルを選択した」処理。
     * Fossify File Manager等と同じ方式で、選択したファイルを直接開かず、
     * content:// URIを結果として呼び出し元アプリへ返す。
     * 特権経路(Shizuku/Root/run-as)配下のファイルは、呼び出し元アプリから
     * 直接アクセスできないため、一旦アプリのキャッシュへコピーしてから共有する
     * (「外部アプリで開く」と同じ仕組みを再利用)。
     */
    /** 複数選択ピッカーの確定。選択した全ファイルをキャッシュ経由で返す */
    private fun confirmMultiplePick() {
        val targets = currentEntries.filter { selectedPaths.contains(it.path) && !it.isDirectory }
        if (targets.isEmpty()) {
            Toast.makeText(this, "ファイルを選択してください", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val uris = mutableListOf<android.net.Uri>()
            var failure: String? = null
            for (entry in targets) {
                val size = fs.fileSize(entry.path).getOrNull()
                if (size != null && size > MAX_EXTERNAL_OPEN_BYTES) {
                    failure = "${entry.name} が大きすぎます"
                    break
                }
                val bytes = fs.readFile(entry.path).getOrElse {
                    failure = "${entry.name}: ${it.message}"
                    null
                } ?: break
                val cacheFile = ExternalOpener.cacheFile(this@MainActivity, bytes, entry.name)
                uris += ExternalOpener.uriForCacheFile(this@MainActivity, cacheFile)
            }
            withContext(Dispatchers.Main) {
                if (failure != null || uris.isEmpty()) {
                    Toast.makeText(this@MainActivity, "選択に失敗しました: $failure", Toast.LENGTH_LONG).show()
                    return@withContext
                }
                val clip = android.content.ClipData.newRawUri("", uris.first())
                uris.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
                val resultIntent = Intent().apply {
                    data = uris.first()
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                setResult(RESULT_OK, resultIntent)
                finish()
            }
        }
    }

    private fun pickedPath(entry: FileEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val size = fs.fileSize(entry.path).getOrNull()
            if (size != null && size > MAX_EXTERNAL_OPEN_BYTES) {
                withContext(Dispatchers.Main) { showFileTooLargeDialog(entry.name, size) }
                return@launch
            }
            val result = fs.readFile(entry.path)
            withContext(Dispatchers.Main) {
                result.onSuccess { bytes ->
                    try {
                        val cacheFile = ExternalOpener.cacheFile(this@MainActivity, bytes, entry.name)
                        val uri = ExternalOpener.uriForCacheFile(this@MainActivity, cacheFile)
                        val resultIntent = Intent().apply {
                            data = uri
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            clipData = android.content.ClipData.newRawUri("", uri)
                        }
                        setResult(RESULT_OK, resultIntent)
                        finish()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "選択に失敗しました: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }.onFailure {
                    Toast.makeText(this@MainActivity, "読み込み失敗: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * CREATE_DOCUMENTで呼び出された場合の「名前を付けて保存」処理。
     * 呼び出し元アプリが以後この場所へ直接書き込めるよう、キャッシュ経由ではなく
     * 実ファイルへ直接のcontent:// URIを発行する(file_paths.xmlのroot-path設定により可能)。
     * このため、privileged専用領域(Shizuku/Root配下のみアクセス可能な場所)では
     * 通常のFileオブジェクトから直接アクセスできず失敗するため、
     * 通常アクセス可能な保存先(外部ストレージ等)でのみ機能する。
     */
    private fun createDocumentAndReturn() {
        val suggested = intent.getStringExtra(Intent.EXTRA_TITLE) ?: "new_file.txt"
        val input = makeInputField(suggested, "ファイル名")
        MaterialAlertDialogBuilder(this)
            .setTitle("保存するファイル名")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (!ShellQuote.isValidEntryName(name)) {
                    Toast.makeText(this, "ファイル名が不正です(/ や . .. は使えません)", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val targetPath = "${currentPath.trimEnd('/')}/$name"
                lifecycleScope.launch(Dispatchers.IO) {
                    val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
                    val exists = fs.exists(targetPath)
                    withContext(Dispatchers.Main) {
                        if (exists) {
                            // 既存ファイルを無言で空にしない
                            MaterialAlertDialogBuilder(this@MainActivity)
                                .setTitle("上書き確認")
                                .setMessage("$name は既に存在します。上書きしますか?")
                                .setPositiveButton("上書き") { _, _ ->
                                    finishCreateDocument(targetPath, truncate = true)
                                }
                                .setNegativeButton("キャンセル", null)
                                .show()
                                .also { GlassTheme.applyToDialog(it) }
                        } else {
                            finishCreateDocument(targetPath, truncate = false)
                        }
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun finishCreateDocument(targetPath: String, truncate: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            // 新規の場合は空ファイルを作るだけ。既存の上書き確認済みの場合のみ切り詰める。
            // URI発行に失敗したら、作った空ファイルは残さない
            val created = if (truncate) {
                fs.writeFile(targetPath, ByteArray(0))
            } else {
                fs.createEmptyFile(targetPath)
            }
            withContext(Dispatchers.Main) {
                created.onSuccess {
                    try {
                        val file = java.io.File(targetPath)
                        val uri = ExternalOpener.uriForCacheFile(this@MainActivity, file)
                        val resultIntent = Intent().apply {
                            data = uri
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                            clipData = android.content.ClipData.newRawUri("", uri)
                        }
                        setResult(RESULT_OK, resultIntent)
                        finish()
                    } catch (e: Exception) {
                        if (!truncate) {
                            lifecycleScope.launch(Dispatchers.IO) { fs.delete(targetPath) }
                        }
                        Toast.makeText(
                            this@MainActivity,
                            "この場所には保存できません(特権専用領域の可能性があります): ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.onFailure {
                    Toast.makeText(this@MainActivity, "保存に失敗しました: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showFileTooLargeDialog(name: String, size: Long) {
        val sizeLabel = formatSizeHuman(size)
        MaterialAlertDialogBuilder(this)
            .setTitle("ファイルが大きすぎます")
            .setMessage(
                "$name は $sizeLabel あります。このアプリは特権アクセス(Shizuku/Root/run-as)経由の" +
                    "ファイルを、一旦アプリのメモリを通してから外部アプリへ渡す方式のため、" +
                    "あまりに大きなファイルは安全に開けません。\n\n" +
                    "Hexビューア(先頭のみ)での確認は可能です。"
            )
            .setPositiveButton("Hexビューアで確認") { _, _ -> openBinaryViewer(currentEntries.firstOrNull { it.name == name }?.path ?: return@setPositiveButton, runAsPackage) }
            .setNegativeButton("閉じる", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun formatSizeHuman(bytes: Long): String {
        if (bytes < 1024) return "${bytes}B"
        val units = arrayOf("KB", "MB", "GB")
        var value = bytes.toDouble()
        var i = -1
        while (value >= 1024 && i < units.size - 1) { value /= 1024; i++ }
        return if (i < 0) "${bytes}B" else String.format(java.util.Locale.ROOT, "%.1f%s", value, units[i])
    }

    private fun checkPendingEditWriteBack() {
        val pending = pendingEdit ?: return
        if (pendingEditDialogShowing) return
        if (!pending.cacheFile.exists()) { pendingEdit = null; return }
        val currentMtime = pending.cacheFile.lastModified()
        // 未変更のまま戻ってきても保留は保持する(外部アプリで編集中の可能性がある)
        if (currentMtime == pending.originalMtime) return
        pendingEditDialogShowing = true

        MaterialAlertDialogBuilder(this)
            .setTitle("変更を書き戻しますか?")
            .setMessage("外部アプリでの編集を検出しました。\n${pending.originalPath}\nへ書き戻しますか?")
            .setCancelable(false)
            .setPositiveButton("書き戻す") { _, _ ->
                pendingEditDialogShowing = false
                lifecycleScope.launch(Dispatchers.IO) {
                    val fs = PrivilegedFileSystem(ShellManager.current(), pending.runAsPackage)
                    val bytes = pending.cacheFile.readBytes()
                    val result = fs.writeFile(pending.originalPath, bytes)
                    withContext(Dispatchers.Main) {
                        result.onSuccess { Toast.makeText(this@MainActivity, "書き戻しました", Toast.LENGTH_SHORT).show() }
                            .onFailure { Toast.makeText(this@MainActivity, "書き戻し失敗: ${it.message}", Toast.LENGTH_LONG).show() }
                        pendingEdit = null
                        loadDirectory(currentPath, clearSelection = false)
                    }
                }
            }
            .setNegativeButton("破棄") { _, _ ->
                pendingEditDialogShowing = false
                pendingEdit = null
            }
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    // ---- 長押しメニュー ----

    private fun onEntryLongClicked(entry: FileEntry): Boolean {
        if (entry.isParentEntry) return false
        // ピッカー経由では削除・リネーム等の破壊的操作を出さない
        if (isPickMode || isCreateDocumentMode) return true
        if (selectionMode) { toggleSelection(entry); return true }
        // 「開き方」はタップ側のメニューに一本化したため、長押しメニューは
        // 削除・リネーム・圧縮・展開・パーミッション変更・コピー/切り取りといった、
        // より詳しい操作専用にする。
        // (以前は選択モードにしてからでないとコピー/切り取りができず、単一ファイルへの
        // よく行う操作としては手数が多かったため、長押しからも直接行えるようにした)
        //
        // ラベルと処理をペアの配列で管理し、以前あったような「オプションの並びを
        // 変えたら分岐のインデックスがずれる」事故を防ぐ。
        val isArchive = !entry.isDirectory && ArchiveUtil.detectFormat(entry.name) != null
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (!entry.isDirectory) actions.add("開き方を指定" to { showOpenWithChooser(entry) })
        if (isArchive) actions.add(getString(R.string.action_extract) to { extractArchive(entry) })
        actions.add(getString(R.string.action_compress) to { compressSingle(entry) })
        actions.add(getString(R.string.action_copy) to { copySingleToClipboard(entry, ClipboardHolder.Mode.COPY) })
        actions.add(getString(R.string.action_cut) to { copySingleToClipboard(entry, ClipboardHolder.Mode.CUT) })
        if (entry.isDirectory) actions.add("Termuxで開く" to { openInTermux(entry.path) })
        actions.add("削除" to { confirmDelete(entry) })
        actions.add("リネーム" to { renameEntry(entry) })
        actions.add("パーミッションを変更" to { showChmodDialog(entry) })

        showActionMenu(entry.name, actions.map { it.first }) { which ->
            actions[which].second.invoke()
        }
        return true
    }

    /** 単一ファイル/フォルダを直接クリップボードへコピー/切り取りする(長押しメニューから) */
    private fun copySingleToClipboard(entry: FileEntry, mode: ClipboardHolder.Mode) {
        ClipboardHolder.set(
            listOf(ClipboardHolder.Entry(entry.path, entry.name, entry.isDirectory)),
            mode,
            sourceRunAsPackage = runAsPackage
        )
        invalidateOptionsMenu()
        showClipboardReadySnackbar(1, mode)
    }

    /**
     * 現在のディレクトリ、または長押ししたフォルダをTermuxのターミナルで開く。
     * Termuxが入っていなければ公式配布ページへ誘導し、権限が無ければ設定を促す。
     */
    private fun openInTermux(path: String) {
        if (!TermuxIntegration.isTermuxInstalled(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Termuxが見つかりません")
                .setMessage("Termuxをインストールすると、このフォルダをターミナルで直接開けます。")
                .setPositiveButton("ダウンロードページを開く") { _, _ -> TermuxIntegration.openTermuxDownloadPage(this) }
                .setNegativeButton("キャンセル", null)
                .show()
                .also { GlassTheme.applyToDialog(it) }
            return
        }
        if (!TermuxIntegration.hasRunCommandPermission(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("権限が必要です")
                .setMessage(
                    "Termux連携には com.termux.permission.RUN_COMMAND 権限が必要です。" +
                        "端末の設定アプリからこのアプリの権限一覧を開き、許可してください。\n\n" +
                        "また、Termux側で ~/.termux/termux.properties に " +
                        "allow-external-apps=true を追記し、termux-reload-settings を" +
                        "実行しておく必要があります。"
                )
                .setPositiveButton("設定を開く") { _, _ ->
                    startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = android.net.Uri.parse("package:$packageName")
                        }
                    )
                }
                .setNegativeButton("キャンセル", null)
                .show()
                .also { GlassTheme.applyToDialog(it) }
            return
        }
        try {
            TermuxIntegration.openTermuxHere(this, path)
        } catch (e: Exception) {
            Toast.makeText(this, "Termuxの起動に失敗しました: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 「〇〇を開く」メニュー。以前はタップ時に拡張子から自動判定して問答無用で
     * (テキストエディタ or 外部アプリへ)強制的に開いていたが、判定が外れた場合に
     * 意図しないアプリが開いて違和感があるため、常にこのメニューで確認する方式に変更した。
     */
    private fun showOpenWithChooser(entry: FileEntry) {
        val options = listOf(
            "テキストとして開く",
            "Hexビューアで開く",
            "外部アプリで開く(標準機能)",
            "ファイル形式を指定して開く…"
        )
        showActionMenu(entry.name, options) { which ->
            when (which) {
                0 -> openInternalEditor(entry.path, runAsPackage)
                1 -> openBinaryViewer(entry.path, runAsPackage)
                2 -> openWithSystemChooser(entry, runAsPackage)
                3 -> showOpenAsMenu(entry)
            }
        }
    }

    /**
     * Fossify File Managerの「開き方を指定」機能を参考に、拡張子による自動判定を
     * 無視して「このファイルは実際には画像/動画/音声/PDF/APKのはずだ」と
     * ユーザー自身がMIMEタイプを明示的に選べるようにする。
     * (ファイル名に拡張子が無い、または実態と異なる拡張子がついている場合に有用)
     */
    private fun showOpenAsMenu(entry: FileEntry) {
        val categories = listOf(
            "テキスト" to "text/plain",
            "画像" to "image/*",
            "動画" to "video/*",
            "音声" to "audio/*",
            "PDF" to "application/pdf",
            "APK(パッケージ)" to "application/vnd.android.package-archive",
            "汎用(すべてのアプリから選択)" to "*/*"
        )
        showActionMenu("形式を指定して開く", categories.map { it.first }) { which ->
            val (label, mime) = categories[which]
            if (label == "テキスト") openInternalEditor(entry.path, runAsPackage)
            else openWithSystemChooser(entry, runAsPackage, mimeOverride = mime)
        }
    }

    private fun confirmDelete(entry: FileEntry) {
        val performDelete: () -> Unit = {
            lifecycleScope.launch(Dispatchers.IO) {
                val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
                val result = fs.delete(entry.path, recursive = entry.isDirectory)
                withContext(Dispatchers.Main) {
                    result.onSuccess {
                        clearSearch()
                        loadDirectory(currentPath, clearSelection = false)
                    }.onFailure { Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show() }
                }
            }
        }
        if (!AppPreferences.confirmBeforeDelete) { performDelete(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("削除確認")
            .setMessage("${entry.name} を削除しますか?")
            .setPositiveButton("削除") { _, _ -> performDelete() }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun renameEntry(entry: FileEntry) {
        val input = makeInputField(entry.name, "新しい名前")
        MaterialAlertDialogBuilder(this)
            .setTitle("リネーム")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val newName = input.text.toString().trim()
                if (!ShellQuote.isValidEntryName(newName)) {
                    Toast.makeText(this, "名前が不正です(/ や . .. は使えません)", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                if (newName == entry.name) return@setPositiveButton
                val parent = entry.path.substringBeforeLast('/', "")
                val newPath = if (parent.isEmpty()) "/$newName" else "$parent/$newName"
                lifecycleScope.launch(Dispatchers.IO) {
                    val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
                    val destExists = fs.exists(newPath)
                    val destIsDir = destExists && fs.isDirectory(newPath)
                    withContext(Dispatchers.Main) {
                        when {
                            destIsDir -> Toast.makeText(
                                this@MainActivity,
                                "同名のフォルダが既に存在します",
                                Toast.LENGTH_LONG
                            ).show()
                            destExists && !AppPreferences.confirmBeforeOverwrite ->
                                performRename(entry, newPath, overwrite = true)
                            destExists -> MaterialAlertDialogBuilder(this@MainActivity)
                                .setTitle("上書き確認")
                                .setMessage("$newName は既に存在します。上書きしますか?")
                                .setPositiveButton("上書き") { _, _ ->
                                    performRename(entry, newPath, overwrite = true)
                                }
                                .setNegativeButton("キャンセル", null)
                                .show()
                                .also { GlassTheme.applyToDialog(it) }
                            else -> performRename(entry, newPath, overwrite = false)
                        }
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { GlassTheme.applyToDialog(it) }
    }

    private fun performRename(entry: FileEntry, newPath: String, overwrite: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
            val result = if (overwrite) {
                fs.delete(newPath).fold(
                    onSuccess = { fs.rename(entry.path, newPath) },
                    onFailure = { Result.failure(it) }
                )
            } else {
                fs.rename(entry.path, newPath)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    clearSearch()
                    loadDirectory(currentPath, clearSelection = false)
                }.onFailure {
                    Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * 戻るキーの優先順位は、AOSP DocumentsUIの実際のソースコード
     * (`SharedInputHandler.onBack()`)で確認した順序に合わせている:
     * ドロワーが開いていれば閉じる → 検索中なら検索をキャンセル →
     * 選択中なら選択解除 → それ以外はディレクトリを1つ上へ(ルートならアプリを抜ける)。
     * 以前は「検索をキャンセルする」段階が抜けており、検索中に選択モードへ入って
     * しまうと検索状態が宙に浮いたまま残ってしまう不具合の一因になっていた。
     */
    /** 戻る優先度: ドロワー → 検索 → 選択 → クリップボード破棄 → 親階層 → 終了 */
    private fun handleBack() {
        if (binding.drawerLayout.isDrawerOpen(binding.navigationView)) {
            binding.drawerLayout.closeDrawers()
            return
        }
        if (searchMenuItem?.isActionViewExpanded == true) {
            searchMenuItem?.collapseActionView()
            return
        }
        if (selectionMode) { setSelectionMode(false); return }
        if (!ClipboardHolder.isEmpty()) {
            ClipboardHolder.clear()
            invalidateOptionsMenu()
                Toast.makeText(this, "クリップボードを破棄しました", Toast.LENGTH_SHORT).show()
            return
        }
        if (parentDirectoryPath() == null) {
            finish()
            return
        }
        navigateUp()
    }

    /** 現在地の1つ上のディレクトリパスを求める(ルート未満には行かない)。ルートなら null */
    private fun parentDirectoryPath(): String? {
        val current = ShellQuote.normalizePath(currentPath)
        val root = ShellQuote.normalizePath(rootPath)
        if (current == root) return null
        if (current == "/") return null
        val parent = current.substringBeforeLast('/', "").ifEmpty { "/" }
        // セッションルート配下ではルートより上へ行かない。
        // ルート外へ出ている場合は実パスの親を辿る
        val underRoot = root == "/" || current.startsWith("$root/")
        return if (underRoot && root != "/" && !ShellQuote.isSameOrDescendant(root, parent)) {
            root
        } else {
            parent
        }
    }

    /**
     * 現在地の1つ上のディレクトリへ移動する(ツールバー左上のUpボタン、
     * および一覧先頭の".."行から共通で呼ばれる)。
     * ルート([rootPath])では、それより上へは行けない
     * (debuggableアプリのデータブラウズ時は特にアプリのデータ領域より上を見せる意味がない)ため、
     * 物理・ジェスチャーの「戻る」と同じ挙動(呼び出し元のアプリ一覧などへ戻る)に統一する。
     * 以前はルートで何も起きない「死んだボタン」になっていた。
     *
     * 選択中にこのボタンを押した場合、選択内容と移動先のディレクトリが食い違ったまま
     * 残ってしまう事故を防ぐため、選択を解除した上で移動を続行する
     * (選択解除だけでその場に留まる仕様だと、もう一度押さないと移動できず不便なため)。
     */
    private fun navigateUp() {
        if (selectionMode) setSelectionMode(false)
        val parent = parentDirectoryPath()
        if (parent != null) loadDirectory(parent) else handleBack()
    }

    companion object {
        private const val REQ_SHIZUKU = 1001

        /**
         * 特権経路でファイルを読む際、shell側でbase64化した文字列をアプリの
         * プロセスメモリに丸ごと保持してからデコードする都合上、あまりに大きい
         * ファイルはメモリ不足でアプリごと落ちる原因になっていた。
         * 安全マージンを見て80MBを上限とする(base64化で約1.33倍、デコード後の
         * バイト配列と合わせて瞬間的に元サイズの2倍以上のメモリを使うため)。
         */
        private const val MAX_EXTERNAL_OPEN_BYTES = 80L * 1024 * 1024

        const val EXTRA_ROOT_PATH = "extra_root_path"
        const val EXTRA_RUN_AS_PACKAGE = "extra_run_as_package"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_START_PATH = "extra_start_path"

        private const val STATE_CURRENT_PATH = "state_current_path"
        private const val STATE_SEARCH_QUERY = "state_search_query"
        private const val STATE_SELECTION_MODE = "state_selection_mode"
        private const val STATE_SELECTED_PATHS = "state_selected_paths"
        private const val STATE_PENDING_CACHE = "state_pending_cache"
        private const val STATE_PENDING_ORIGINAL = "state_pending_original"
        private const val STATE_PENDING_RUN_AS = "state_pending_run_as"
        private const val STATE_PENDING_MTIME = "state_pending_mtime"

        // ナビゲーションドロワーのメニューID(動的に組み立てるため、
        // menu XMLではなくここで採番する)
        private const val NAV_ID_ADD_SAF = 9001
        private const val NAV_ID_GO_TO_PATH = 9002
        private const val NAV_ID_JUMP_FOREGROUND = 9003
        private const val NAV_ID_TERMUX = 9004
        private const val NAV_ID_APP_DATA = 9005
        private const val NAV_ID_SETTINGS = 9006
        private const val NAV_ID_NEW_FOLDER = 9011
        private const val NAV_ID_NEW_FILE = 9012
        private const val NAV_ID_PASTE = 9013
        private const val NAV_ID_SELECTION_MODE = 9014
        private const val NAV_ID_REQUEST_SHIZUKU = 9015
        private const val NAV_ID_ROOT_CHECK = 9016
        private const val NAV_ID_SELECT_ALL = 9021
        private const val NAV_ID_INVERT = 9022
        private const val NAV_ID_COPY = 9023
        private const val NAV_ID_CUT = 9024
        private const val NAV_ID_COMPRESS = 9025
        private const val NAV_ID_DELETE_SELECTED = 9026
        private const val NAV_ID_PLACES_BASE = 9100
        private const val NAV_ID_BOOKMARKS_BASE = 9200
    }
}
