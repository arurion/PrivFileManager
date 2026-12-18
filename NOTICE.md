# サードパーティ由来の設計・ライセンスに関する注記 (NOTICE)

## このプロジェクトのライセンス

本プロジェクトは **GPL-3.0-or-later** です。全文は同梱の `LICENSE` を参照してください。

## 参考にした設計パターン

- **App Manager** (MuntashirAkon, GPL-3.0-or-later, https://github.com/MuntashirAkon/AppManager)
  - Shizukuアプリ不要でADB(ワイヤレスデバッグ)権限を得る仕組みについて、実際の
    `AdbConnectionManager.java`のソースコードを確認した上で採用した。App Manager自身が
    使っている[libadb-android](https://github.com/MuntashirAkon/libadb-android)
    (同じくMuntashirAkon作、GPL-3.0-or-later/Apache-2.0のデュアルライセンス)を
    本プロジェクトでも直接利用している(依存ライブラリとして。ソースコードの
    移植ではない)。証明書生成部分のみ、App Manager独自の`sun.security.x509`
    ベースのユーティリティではなく、Android標準の`AndroidKeyStore`を使う
    独自実装に置き換えた
  - dadb(mobile-dev-inc)も検討したが、Android 11+のペアリングコードによる
    TLSペアリングを実装していないことが分かり(dadb本体のIssue #25で
    議論中・未解決)、ペアリングまで実装されているlibadb-androidを採用した

- **Termux** (https://github.com/termux/termux-app, GPL-3.0-or-later)
  - 公式Wiki記載の`RUN_COMMAND` Intent方式(`com.termux.app.RunCommandService`への
    `com.termux.RUN_COMMAND` Intent送信)をそのまま利用している。ソースコードの
    参照・移植は行っていない(公開APIの利用のみ)

- **AOSP DocumentsUI** (Apache License 2.0, Android Open Source Project)
  - パンくずナビゲーション(タップで任意の親ディレクトリへ直接移動)
  - ソートメニューの構成(名前/サイズ/種類、昇順・降順の切り替え)
  - mimeタイプに応じたアイコン表示の考え方(絵文字ではなくベクター画像で種別を示す)
  - 戻るキーの優先順位(`SharedInputHandler.onBack()`を実際に確認):
    ドロワーを閉じる → 検索をキャンセル → 選択解除 → ディレクトリを1つ上へ、
    の順序をそのまま採用した
  - 検索の展開状態復元(`SearchViewManager.restoreSearch()`を実際に確認):
    UIが作り直される場面で、検索語が残っていれば検索バーを展開し直した上で
    クエリを復元する、という設計を採用した(以前は検索語が残ったまま
    検索バーだけ閉じた見た目になり、閉じる手段を失うバグの原因だった)

- **Fossify File Manager** (FossifyOrg, GPL-3.0-or-later, https://github.com/FossifyOrg/File-Manager)
  - 「アプリを選択」チューザーに本アプリを表示する方式について、実際のソースコード
    (`AndroidManifest.xml`のintent-filter、`MainActivity.kt`の`pickedPath`/
    `createDocumentConfirmed`関数)を確認した上で採用した。以前の版では
    独自に`android.content.DocumentsProvider`を実装し、システムのDocumentsUI(SAFの
    「内部ストレージ」等と並ぶ左メニュー)に登録する方式を取っていたが、これは
    既にシステム標準で表示されている「内部ストレージ」の中身をただ複製して
    表示するだけの、実用性の低い実装だった。Fossifyの実装を確認した結果、
    主要なOSSファイルマネージャーは代わりに**アプリ自身を`ACTION_GET_CONTENT` /
    `ACTION_PICK` / `ACTION_CREATE_DOCUMENT`のハンドラとしてIntentシステムに
    登録する**方式を採っており(独自のDocumentsProviderではない)、これにより
    アプリ自身の(Shizuku/Root/run-as対応の)通常のブラウザ画面がそのまま
    「選択モード」として機能する。この設計方針を採用し、実装コード自体は
    本プロジェクトのアーキテクチャ(特権シェル経由のファイルアクセス)に
    合わせて独自に書き下ろした(Fossifyのソースコードを逐語的にコピー・移植した
    ものではない)。

- **Amaze File Manager** (TeamAmaze, GPL-3.0-or-later)
  - Copyright (C) 2014- Arpit Khurana, Vishal Nehra, Emmanuel Messulam, Raymond Lai, Vishnu Sanal T and Contributors
  - https://github.com/TeamAmaze/AmazeFileManager
  - 参考にした点: 複数選択モード(チェックボックス・全選択・まとめて削除/コピー/切り取り)、
    内部クリップボードによるコピー&ペースト操作フロー、ファイル一覧のソートUI構成、
    アイコンタップによる選択トグルのタップ領域設計(`rowlayout.xml`/`dimens.xml`を実際に
    確認: アイコン画像自体は40dpだが、タップ領域はそれを囲む56dp幅×行の全高の
    コンテナ全体になっており、単純にアイコン画像サイズをそのままタップ領域にすると
    Material Designの推奨最小タッチターゲットを満たしていても実用上まだ狭い、という
    実例として採用した)
  - テキストエディタの大容量ファイル対策(`ReadTextFileCallable.java`の
    `MAX_FILE_SIZE_CHARS = 50 * 1024`を実際に確認して採用): 閾値を超える分は
    最初から読み込まず、超過を検知した場合は保存不可ではなく編集そのものを
    読み取り専用化する設計。過去の実際のOOMクラッシュ報告(Issue #2461)を
    踏まえた対応であることも確認した上で参考にした
  - **本プロジェクトのコードは、Amaze File Managerのソースコードを逐語的にコピー・移植した
    ものではありません。** 実装は独自に(Kotlin/Shizuku/run-as前提のアーキテクチャに合わせて)
    行っています。あくまで「一般的なAndroidファイルマネージャーとして期待される機能・UI構成」
    としての参考です。
  - もし今後、Amaze File Manager (またはその他のGPLプロジェクト) の具体的なソースコードを
    本プロジェクトに直接組み込む場合は、当該ファイルの元の著作権表示・GPLヘッダーを保持し、
    変更箇所を明記した上で、GPL-3.0の条件に従ってください。

## ランタイム依存ライブラリのライセンス

| ライブラリ | ライセンス |
|---|---|
| AndroidX (core-ktx, appcompat, recyclerview, constraintlayout, documentfile, lifecycle) | Apache License 2.0 |
| Material Components for Android | Apache License 2.0 |
| Kotlin標準ライブラリ / kotlinx.coroutines | Apache License 2.0 |
| Shizuku API (`dev.rikka.shizuku:api`, `:provider`) | Apache License 2.0 |
| Apache Commons Compress (`org.apache.commons:commons-compress`) | Apache License 2.0 |
| XZ for Java (`org.tukaani:xz`, commons-compressのtar.xz対応に使用) | パブリックドメイン |
| junrar (`com.github.junrar:junrar`) | UnRARライセンス(下記参照) |
| libadb-android (`com.github.MuntashirAkon:libadb-android`) | GPL-3.0-or-later(デュアルライセンスのうちこちらを採用) |

GPL-3.0の下で本プロジェクト全体を配布する場合、これらApache-2.0/パブリックドメインの
ライブラリとの組み合わせは問題ありません(Apache-2.0はGPL-3.0とのリンクが許容されています)。
junrarについては下記の個別条項を参照してください。

## アーカイブ機能について

ZIP / TAR / TAR.GZ / TAR.BZ2 / TAR.XZ は **Apache Commons Compress**(Apache License 2.0)、
7Z(展開のみ)も同じくApache Commons Compressで対応しています。いずれも純Java実装のため、
Android NDKによるネイティブ(.so)クロスコンパイルは不要です。

RARについては **junrar**(RAR展開に特化した純Java実装、NDK不要)を組み込み、
**展開(読み取り)専用**として対応しています。

### junrar / UnRARライセンスについて(重要な制限)

junrarが依拠するUnRARライセンスは以下を許可・禁止しています:

- 許可: RAR書庫を読み取る(展開する)機能をソフトウェアに組み込むことは、
  無償・無制限に許可されている
- 禁止: UnRARのソースコードを使って **RAR互換の圧縮アーカイバを作成すること**

このため本プロジェクトは、RAR形式について**展開機能のみ**を実装しており、
「フォルダをRAR形式で圧縮する」機能は意図的に実装していません(圧縮形式の
選択肢にはRARを含めていません)。この制限は7-Zip/UnRAR/UnEgg検討時に
参照したライセンス一覧に基づく判断です。

以前の版では「NDKでのクロスコンパイルが必要なため組み込めない」としていましたが、
これはUnRARの**ネイティブC実装**についての記述であり、junrar(Javaへの移植版)には
該当しません。訂正の上、実際に組み込みました。

EGG形式(UnEgg / ESTsoft独自ライセンス)については、標準的なOSSライセンスではなく
個別の利用制限付きライセンスであり、上記のような純Java実装のOSSポートも
確認できなかったため、引き続き非対応としています。


## 依存ライブラリ

- **zip4j** (https://github.com/srikanth-lingala/zip4j, Apache License 2.0)
  ZIPのAES-256/ZipCrypto暗号化の作成と、暗号化ZIPの展開に使用。
- **Apache Commons Compress** (Apache License 2.0)
  TAR系と7z(作成・展開・AES暗号化)に使用。
