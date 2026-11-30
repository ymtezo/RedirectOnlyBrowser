# リリース手順

現在の配布チャンネルは **GitHub Releases のみ**です。F-Droid 用のメタデータと recipe も同梱していますが、申請は保留中です（[F-Droid（保留）](#f-droid保留)）。

## 0. 一度だけやること: 署名鍵

リポジトリの外の作業フォルダで作ります（`keytool` は Android Studio 同梱の JBR に入っています）。

Windows PowerShell:

```powershell
mkdir $HOME\keys; cd $HOME\keys
& "$env:LOCALAPPDATA\Programs\Android Studio\jbr\bin\keytool.exe" -genkeypair -v `
  -keystore redirectonly-release.jks -alias redirectonly -keyalg RSA -keysize 4096 -validity 10000
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\keys\redirectonly-release.jks")) |
  Set-Content -NoNewline $HOME\keys\keystore.b64
```

mac / Linux:

```bash
mkdir -p ~/keys && cd ~/keys
keytool -genkeypair -v -keystore redirectonly-release.jks -alias redirectonly \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 redirectonly-release.jks > keystore.b64   # macOS: base64 -i redirectonly-release.jks -o keystore.b64
```

リポジトリの Settings → Secrets and variables → Actions に4つ登録します。

| Secret | 内容 |
| --- | --- |
| `KEYSTORE_BASE64` | `keystore.b64` の中身 |
| `KEYSTORE_PASSWORD` | keystore のパスワード |
| `KEY_ALIAS` | `redirectonly` |
| `KEY_PASSWORD` | 鍵のパスワード |

gh CLI なら:

```bash
gh secret set KEYSTORE_BASE64   --repo ymtezo/focus-detox-suite < ~/keys/keystore.b64
gh secret set KEYSTORE_PASSWORD --repo ymtezo/focus-detox-suite
gh secret set KEY_ALIAS         --repo ymtezo/focus-detox-suite --body redirectonly
gh secret set KEY_PASSWORD      --repo ymtezo/focus-detox-suite
```

> monorepo（focus-detox-suite）では 2026-10-26 に **新しい署名鍵**（`C:\Users\ymtno\keys\redirectonly-release.jks`）を作って secrets を登録済み。アーカイブ済みの旧 `ymtezo/RedirectOnlyBrowser` repo の鍵は recov 側のみにあり別物のため、旧版をインストール済みの端末はアンインストールしてから入れ直すこと。

`.jks` 自体は絶対にコミットせず、手元とパスワードマネージャに保管します。**鍵を失うと、既存ユーザーへの更新配信ができなくなります。**

## 1. 毎回のリリース

1. `app/build.gradle.kts` の `versionCode`（+1）と `versionName` を更新
2. `CHANGELOG.md` に今回分を追記
3. コミットしてタグを push

```bash
git commit -am "Release redirectonly 0.1.0"
git tag redirectonly-v0.1.0
git push origin main redirectonly-v0.1.0
```

タグ push でリポジトリルートの [`redirectonly-release.yml`](../../.github/workflows/redirectonly-release.yml) が動き、ユニットテスト → `assembleRelease` →署名 → GitHub Release 作成 → `RedirectOnly-v0.1.0.apk` の添付、までを自動で行います。monorepo ではタグに `redirectonly-` プレフィックスを付けて他パッケージのリリースと衝突しないようにしています。Secrets を入れていない場合は unsigned APK になり、端末にインストールできません。

インストールは Release ページの APK を端末でダウンロードして開くか、`adb install -r RedirectOnly-v0.1.0.apk`。RedirectOnly はランチャーアイコンが出ないので、インストール後は他アプリのリンクを開くか、既定のブラウザに設定して使います。

## 2. F-Droid（保留）

将来 F-Droid に出す場合の手順です。F-Droid は APK を受け取らず、**ソースからビルドして F-Droid 自身の鍵で署名**します。そのため GitHub Releases 版と F-Droid 版は相互に上書き更新できません。初回だけ申請が必要で、その後はタグを打てば自動で追随します（`UpdateCheckMode: Tags` / `AutoUpdateMode: Version`）。

出す場合は、リリースのたびに次も更新します。

- `fastlane/metadata/android/*/changelogs/<versionCode>.txt` を追加
- `fdroid/com.ymtezo.redirectonly.yml` の `Builds` に新エントリと `CurrentVersion` / `CurrentVersionCode`

初回申請:

1. https://gitlab.com/fdroid/fdroiddata をフォーク
2. `fdroid/com.ymtezo.redirectonly.yml` を、フォークの `metadata/com.ymtezo.redirectonly.yml` にコピー
3. ローカル検証（Docker があれば）

```bash
fdroid readmeta
fdroid lint com.ymtezo.redirectonly
fdroid build -v -l com.ymtezo.redirectonly
```

4. マージリクエストを作成。レビューで指摘が入ったら recipe を直し、このリポジトリの `fdroid/com.ymtezo.redirectonly.yml` にも同じ修正を反映します。

F-Droid の掲載要件と、このアプリの現状:

| 要件 | 状態 |
| --- | --- |
| OSS ライセンス | MIT（`LICENSE`） |
| プロプライエタリな依存が無い | AndroidX / Material のみ。Google Play Services 等は不使用 |
| ソースからビルドできる | `./gradlew assembleRelease` で完結（署名変数が無ければ unsigned） |
| バージョンタグ | `redirectonly-v<versionName>` |
| アプリ説明・更新履歴 | `fastlane/metadata/android/{en-US,ja-JP}` |
| アイコン | APK 内の adaptive icon から取得される |
| スクリーンショット | 未追加（任意）。`fastlane/metadata/android/<locale>/images/phoneScreenshots/*.png` に置けば掲載される |

補足: F-Droid のビルドサーバーは端末を持たないため、掲載審査で UI テストは行われません。表示上の「Anti-Features」は該当なしです（トラッキングも広告も無く、ネットワークはユーザーが開いたページのみ）。

## 3. 自前 F-Droid リポジトリ（任意）

公式 F-Droid の審査を待たずに「ストアとして更新通知が来る」形にしたい場合は、`fdroid update` で作った自前リポジトリを GitHub Pages に置く方法もあります。この場合の署名鍵は 0. の keystore を流用できます。必要なら CI に追加します。

## 4. リリース先の記録

このアプリを含む各アプリの配布先は、Devin のナレッジノート「App release channels」に一覧で記録しています。新しいチャンネルに出したときはそこも更新してください。
