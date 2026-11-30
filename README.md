# RedirectOnly Browser

Android 用の「リンクを表示するだけ」のブラウザ。検索エンジンとおすすめフィードをブロックし、**ランチャーからタップ起動できない**（アイコンから開けない）のが特徴です。他アプリがブラウザを必要としたときにだけ起動します。

Chromium ベース（端末の Android System WebView を利用）／Kotlin。

## 設計方針

| 要件 | 実装 |
| --- | --- |
| タップして起動できない | `AndroidManifest.xml` に `MAIN` + `LAUNCHER` の intent-filter を **一切書かない**。ランチャーに項目が出ないので、アイコンからは起動できません |
| 他アプリからは使える | `ACTION_VIEW`（http/https/ftp/data/about/…）+ `CATEGORY_BROWSABLE` と `ACTION_SEND`(text/plain) を公開。OS の「デフォルトのブラウザアプリ」としても選択可能 |
| 検索エンジンをブロック | URL 全体に対するルールマッチ。Google/Bing/Yahoo/DuckDuckGo/Baidu/Yandex/Brave Search、YouTube の `results`、X の `search` などを既定でブロック |
| おすすめをブロック | YouTube ホーム・Shorts・`feed/*`、TikTok、Instagram explore/reels、X `home`/`explore`、Reddit の `r/all`・`r/popular`、各種ニュースフィードを既定でブロック |
| 検索の導線を作らない | アドレスバーが無い。ツールバーは現在のホスト/パスを表示するだけの読み取り専用 |
| https 以外も処理 | http（平文）、ftp、data、about も表示。`tel:` `mailto:` `geo:` `market:` `intent://` などは対応アプリへ Intent で受け渡し。`file://` `content://` は既定で拒否（設定で許可可能） |

ブロックされたページは、ブロック理由となったルールを表示する専用ページに差し替えられます。ブロックは画面遷移だけでなくサブリソース（`shouldInterceptRequest`）にも適用されます。

## ブロック強度プリセット

設定画面で3段階から選べます（既定は「標準」）。

| プリセット | 内容 | 定義ファイル |
| --- | --- | --- |
| ゆるい | 検索エンジンと検索ページのみブロック。YouTube ホームなどのフィードは開ける | [`rules_loose.txt`](app/src/main/res/raw/rules_loose.txt) |
| **標準（既定）** | 検索エンジン＋おすすめフィード（YouTube ホーム/Shorts、X home、TikTok、ニュース系）をブロック。`watch?v=` などの単体コンテンツは開ける | [`default_block_rules.txt`](app/src/main/res/raw/default_block_rules.txt) |
| 厳しい | YouTube・X・Instagram・TikTok・Reddit などをサイト丸ごとブロック（単体コンテンツの例外なし） | [`rules_strict.txt`](app/src/main/res/raw/rules_strict.txt) |

プリセットを切り替えるとルール欄がそのプリセットの内容に置き換わります。手で編集して保存するとカスタム扱いになり、プリセットの更新には追従しません（「Reset to defaults」で戻せます）。

外部のルールリストも取り込めます。設定画面の「Import rules」で https の URL を入力して「Import from URL」、端末内のテキストファイルを「Import from file」で選ぶか、本文を貼り付けて「Convert & append」を押します。形式は自動判別され、プリセットと同じ RedirectOnly 形式の行はそのまま、Adblock Plus / uBlock 形式（EasyList・AdGuard・hosts ファイルなど）は [`AbpConverter`](app/src/main/java/com/ymtezo/redirectonly/AbpConverter.kt) で変換してから入ります（判別・取り込みは [`RuleImporter`](app/src/main/java/com/ymtezo/redirectonly/RuleImporter.kt)）。取り込んだルールはルール欄の `# --- imported: <取得元> ---` 区間に入り、同じ URL・同じファイル名を再インポートするとその区間だけが置き換わり（ルールが無くなった区分の区間は消えます。貼り付けは毎回別区間）、手で書いたルールは消えません。保存すると手編集と同じくカスタム扱いになります。http の URL と 4 MB を超えるリストは受け付けません。

## ルール構文

設定画面で編集できます。既定値は [`app/src/main/res/raw/default_block_rules.txt`](app/src/main/res/raw/default_block_rules.txt)。

```
# コメント
*://*.google.*/search*      # URL 全体に対するグロブ（* = 任意の文字列）
example.com                 # ホストのみ → *://*.example.com/* に展開
@@*://*.youtube.com/watch*  # 例外（許可）。ブロックルールより優先
/^https?://blocked\.test/.*$/   # 生の正規表現
```

スキームに依存しないので、`http://` でも `https://` でも `ftp://` でも同じルールが効きます。

「おすすめ」ウィジェットの非表示ルール（CSS）も別枠で持っています。既定値は [`app/src/main/res/raw/default_cosmetic_rules.txt`](app/src/main/res/raw/default_cosmetic_rules.txt)。

```
*.youtube.com##ytd-watch-next-secondary-results-renderer, #related
```

こちらは「ブロックしていないページ（例: YouTube の watch ページ）に出てくる関連動画欄」を隠すためのものです。

## トラッカー・広告ネットワーク

標準・厳格プリセットにはネットワーク層で効くトラッカー/広告ドメイン群も入っています
（Meta pixel `connect.facebook.net`・`graph.facebook.com`・`facebook.com/tr`、
Google `doubleclick.net`・`googlesyndication.com`・`googletagmanager.com`、
TikTok・X・Snap・Pinterest・LinkedIn・Reddit の計測系、各社アドネットワーク、
モバイル計測 `appsflyer`/`adjust`/`branch` など）。
`shouldInterceptRequest` 経由でサブリソースにも効くため、許可済みページに埋め込まれた
ピクセルや SDK の通信も遮断します — Meta 社などへの行動データ送信をここで断ちます。

## フィルタリストのインポート（ABP/uBlock 構文）

設定画面下部の「Import rules」にフィルタリストの URL・ファイル・本文を渡すと、
[`AbpConverter`](app/src/main/java/com/ymtezo/redirectonly/AbpConverter.kt) が
RedirectOnly 構文へ変換してルール欄に追記します。EasyList / EasyPrivacy /
AdGuard / hagezi / uAssets などのテキストがそのまま使えます。

対応: `||domain^` `||domain/path*` `|url` `@@`例外 `##css` / `host##css` `/regex/` hosts形式
近似: `$script` 等のリソース種別修飾子は「全リクエスト種別でブロック」に拡大、`$domain=` はサイト限定を外して適用、`^` は `*` に近似（いずれも警告として集計）
非対応（スキップ）: `$redirect` `$csp` `$removeparam` `$replace` `$header` `$badfilter`、修飾子付き例外、cosmetic例外 `#@#`、手続き型セレクタ（`:has-text` `:xpath` `#?#` `#$#`）、除外ホスト `~host`

## ビルド

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # ルールのユニットテスト
```

GitHub Actions（`.github/workflows/android.yml`）でも push ごとにテスト＋debug APK をビルドし、`redirectonly-debug-apk` としてアーティファクトに上げます。

## インストールと使い方

```bash
adb install -r app-debug.apk

# ランチャーに出ないことの確認（何も表示されない = 期待どおり）
adb shell cmd package resolve-activity -c android.intent.category.LAUNCHER com.ymtezo.redirectonly

# 他アプリからのリンク表示と同じ経路で開いてみる
adb shell am start -a android.intent.action.VIEW -d "https://ja.wikipedia.org/wiki/Android"
adb shell am start -a android.intent.action.VIEW -d "https://www.google.com/search?q=test"   # ブロックページになる

# 設定画面（ランチャーから開けないため）
adb shell am start -a android.intent.action.VIEW -d "redirectonly://settings"
```

デフォルトブラウザにする場合は、端末の設定 →「アプリ」→「デフォルトのアプリ」→「ブラウザアプリ」で RedirectOnly を選択します。設定画面はブラウザ画面のオーバーフローメニュー（︙）からも開けます。

## 配布

| チャンネル | 状態 | メモ |
| --- | --- | --- |
| **GitHub Releases**（現行・配布中） | 最新: [`redirectonly-v0.2.0`](../../releases/tag/redirectonly-v0.2.0)（2026-11-07） | `redirectonly-v*` タグを push すると [`redirectonly-release.yml`](../../.github/workflows/redirectonly-release.yml) が署名 APK と sha256 を Release に添付。APK のインストール手順は [RELEASING.md](RELEASING.md) |
| F-Droid | 保留（recipe とメタデータは同梱済み） | [`fdroid/com.ymtezo.redirectonly.yml`](fdroid/com.ymtezo.redirectonly.yml) と [`fastlane/metadata`](fastlane/metadata/android)。出す場合は F-Droid 側の鍵で署名されるため、GitHub Releases 版とは相互に更新不可 |
| Google Play | 予定なし | 出す場合はプライバシーポリシーと `targetSdk` 最新要件が別途必要 |

手順の詳細は [RELEASING.md](RELEASING.md)。

## リリースまでのチェックリスト

**必須**

- [x] 署名鍵を作って GitHub Secrets を4つ登録（`ymtezo/focus-detox-suite` 側・2026-10-26 新規鍵。旧 RedirectOnlyBrowser repo の鍵とは別物のため、旧版が入っている端末はアンインストール後に入れ直し）
- [ ] 実機での動作確認（下記「実機確認の手順」）。R8/リソース圧縮を有効にしているので **release ビルドでも**確認すること
- [x] `redirectonly-v*` タグを push して GitHub Release を作る（`redirectonly-v0.1.0`・`redirectonly-v0.2.0` 公開済み）

**リリース前に埋めたい機能の穴**（2026-10-26 全て実装済み）

- [x] ファイル選択（`<input type="file">`）: `onShowFileChooser` → システムピッカー
- [x] `target="_blank"` / `window.open`: `setSupportMultipleWindows` + `onCreateWindow` で単一画面へルーティング
- [x] 権限ダイアログ: 位置情報・カメラ・マイク（アプリ内確認 → ランタイム権限 → grant/deny）
- [x] 動画のフルスクリーン再生（`onShowCustomView` + 没入モード、戻るキーで解除）
- [x] Cookie / キャッシュ / 履歴の削除 UI（設定画面「Clear browsing data」）
- [x] ダークモード（API 33+ は algorithmic darkening、それ以下は force-dark。設定で切替）
- [x] Android Custom Tabs (`CustomTabsService`) 対応

**あると良い**

- [x] CI でのエミュレータ E2E テスト（`reactivecircus/android-emulator-runner`）: `RedirectOnlyIntentTest` がランチャー非表示・VIEW解決・CustomTabs bindable を検証
- [x] `targetSdk` を 35 に更新（predictive back / edge-to-edge の実機目視は未実施）

## 実機確認の手順

```bash
adb install -r app-release.apk
adb shell cmd package resolve-activity -c android.intent.category.LAUNCHER com.ymtezo.redirectonly   # 何も出ない = OK
adb shell am start -a android.intent.action.VIEW -d "https://ja.wikipedia.org/wiki/Android"       # 表示される
adb shell am start -a android.intent.action.VIEW -d "https://www.google.com/search?q=test"        # ブロックページ
adb shell am start -a android.intent.action.VIEW -d "http://neverssl.com/"                        # http も表示
adb shell am start -a android.intent.action.VIEW -d "mailto:test@example.com"                     # 他アプリへ委譲
adb shell am start -a android.intent.action.VIEW -d "redirectonly://settings"                         # 設定画面
```

あわせて、他アプリ（LINE / X / メールなど）内のリンクをタップして RedirectOnly が候補に出るか、端末設定でデフォルトブラウザに選べるかを確認します。

## 既知の制約

- ページ内の「関連コンテンツ」を消すのは CSS ベースなので、サイト側の DOM 変更で効かなくなることがあります（ルールを編集して追随できます）。
- 端末の WebView（Chromium）に依存するため、拡張機能や独自のトラッキング防止機能はありません。
- 検索エンジンの新しいドメインは自動追随しません。必要に応じてルールを追加してください（ブラウザのメニュー「Block this site」でその場で追加できます）。

## 関連

既存の [ymtezo/NoBrowser](https://github.com/ymtezo/NoBrowser) は「他アプリのリンクを開くだけ」という発想は同じですが、ランチャーアイコンからタップ起動でき、ブロック機構もありません。本リポジトリはそれを別リポジトリとして作り直したものです。

## ライセンス

MIT
