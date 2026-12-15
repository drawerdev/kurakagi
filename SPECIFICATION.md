# Kurakagi 詳細仕様書

**バージョン**: 1.1.2 (`versionCode: 5`)  
**パッケージ名**: `io.github.drawerdev.kurakagi`  
**対応 OS**: Android 2.1 (API 7) 〜 Android 14 (API 34)  

---

## 1. 概要・設計コンセプト

**Kurakagi** は、ネットワークに接続されていない古い Android 端末（Android 2.1 Eclair 以降）でもモダンな UI で運用できる、**完全オフライン対応の二要素認証（TOTP）アプリケーション**です。

### 主要コンセプト
1. **超広範囲な互換性（API 7 〜 API 34）**:
   - Kotlin や AndroidX などの外部フレームワークを一切使用せず、Pure Java と標準 Android SDK のみで構築。
   - `d8 --min-api 7` による単一 DEX (`classes.dex`) 変換と `v1 + v2 + v3` 多重署名により、Android 2.1 の Dalvik VM から Android 10〜14 の最新 ART 環境まで同一の APK（約 490 KB）で動作。
2. **完全オフライン運用**:
   - トークンの生成・アカウント管理・QRコードの読み取り／生成のすべてを端末ローカルで完結（外部 API コールや CDN 通信は一切なし）。
   - 通信は一切しない（INTERNET の権限なし）。
3. **時計ズレ（RTC ドリフト）への耐性**:
   - 古いオフライン端末特有の時刻ズレに対処するため、**「過去・現在・未来の3連コード同時表示」**、**「手動秒数オフセット設定」** の2つの対策を搭載。
4. **端末破損・移行への耐性**:
   - 登録済みアカウントを**パスワードで暗号化したファイル（形式 v2、§3.3）** としてエクスポート／インポート可能。
   - 個別アカウント画面でシークレット文字列および標準 `otpauth://` QR コードをいつでも再表示可能。

---

## 2. プロジェクト構造とモジュール構成

### 2.1 Java ソースコード (`app/src/main/java/io/github/drawerdev/kurakagi/`)

| パッケージ | クラス名 | 役割・責務 |
|---|---|---|
| `core` | `TotpCore` | RFC 6238 / RFC 4226 準拠の TOTP / HOTP 算出エンジン（64bit 整数対応、ゼロ埋め保証） |
| `core` | `Base32` | RFC 4648 準拠 Base32 エンコーダー／デコーダー（小文字・スペース・ハイフン自動サニタイズ） |
| `core` | `OtpUriParser` | `otpauth://totp/...` URI の双方向パーサーおよびシリアライザー（回数式の `otpauth://hotp/...` は受け付けない） |
| `core` | `TimeSyncManager` | 端末時刻に対する手動秒数オフセットおよび基準時刻計算の管理 |
| `qr` | `QrEncoder` | ZXing `QRCodeWriter` を用いた ISO/IEC 18004 準拠 QR マトリックス生成エンジン |
| `qr` | `QrMatrix` | QR モジュールの2次元ビット配列保持および Android 用ピクセル配列変換 |
| `qr` | `QrYuvDecoder` | ZXing `QRCodeReader` + `PlanarYUVLuminanceSource` による高速 QR デコーダー |
| `storage` | `Account` | アカウントエンティティ（ID, Label, Issuer, Secret, Algorithm, Digits, Period） |
| `storage` | `AccountStore` | 保存したアカウントの読み書きの判断（Android に依存しない Java）。正本・控え・壊れた物を扱い、読める物を 1 件ずつ救い、保存に失敗したら失敗を返す（§3.3） |
| `storage` | `TokenStorage` | JSON シリアライズ／デシリアライズ、形式 v2 の暗号化バックアップの作成と読み込み、古い形式 v1 の読み込み |
| `ui` | `MainActivity` | メイン画面（トークン一覧、全体カウントダウンプログレス） |
| `ui` | `ScanActivity` | QR スキャン画面（縦画面カメラ制御、照準 HUD、オートフォーカス、エラーデバウンス） |
| `ui` | `ManualAddActivity` | 手動登録画面（シークレット・発行元・桁数・アルゴリズム・周期入力） |
| `ui` | `TokenDetailActivity` | トークン詳細画面（シークレット確認／コピー、QR コード再生成表示、削除） |
| `ui` | `SettingsActivity` | 設定画面（手動オフセット設定、暗号化バックアップの書き出し／読み込み、テーマ・言語、一番下に「情報」） |
| `ui` | `TokenAdapter` | トークンカード用リストアダプター（タップコピー、展開式3連コード切替、プログレス更新） |
| `ui` | `TokenStorageHelper` | `AccountStore` の Android 側（`SharedPreferences` とアプリ専用のファイルの置き場）。壊れたデータの知らせを 1 回だけ渡す。**暗号化はしない** |
| `ui` | `ViewFinderView` | カスタム照準枠ビュー（角丸コーナー、レーザーライン、半透明マスク描画） |
| `ui` | `PermissionHelper` | リフレクションによる API 23+ ランタイム権限要求と API 7 互換維持ヘルパー |
| `ui` | `ClipboardCompat` | コピーの版ごとの分岐 |
| `ui` | `LocaleHelper` | 表示の言語 |
| `ui` | `ThemeManager` | 暗い・明るいテーマ |
| `compat` | `Api33Clipboard` | Android 13 以降で、コピーした中身に「秘密」の印を付ける |

### 2.2 外部ライブラリ
- Maven Central の `com.google.zxing:core:2.3.0`: ZXing (Zebra Crossing) 2.3.0 Core ライブラリ（Java 7 互換・純粋 Java QR エンコード／デコードエンジン）

### 2.3 リソース構成 (`app/src/main/res/`)
- **レイアウト (`layout/`)**: `activity_main.xml`, `activity_scan.xml`, `activity_manual_add.xml`, `activity_token_detail.xml`, `activity_settings.xml`, `item_token.xml`
- **ドローアブル (`drawable/`)**: カード背景 (`bg_card.xml`, `bg_card_highlight.xml`)、ボタン背景 (`bg_btn_primary.xml`, `bg_btn_secondary.xml`, `bg_btn_compact.xml`, `bg_btn_accent.xml`, `bg_btn_danger.xml`)、スロット枠 (`bg_slot_box.xml`, `bg_slot_box_active.xml`)、プログレスバー (`progress_bar_custom.xml`)
- **テーマ・カラー (`values/`)**: 暗いテーマ（既定、背景 `#111827`、アクセント `#60A5FA`）と明るいテーマ（背景 `#EEF2F6`、アクセント `#1D4ED8`）のモダン UI 定義 (`colors.xml`, `styles.xml`, `strings.xml`)

---

## 3. コア仕様・暗号／計算エンジン

### 3.1 TOTP 算出 (`TotpCore`)
- **標準規格**: RFC 6238 (TOTP) / RFC 4226 (HOTP)
- **対応アルゴリズム**: `HmacSHA1`（デフォルト）, `HmacSHA256`, `HmacSHA512`
- **対応桁数**: 6桁（デフォルト）, 8桁
- **タイムステップ**: デフォルト 30秒（任意の正の整数秒に対応）
- **64bit タイムスタンプ対応**: カウンタ計算に `long`（64bit 符号付き整数）を使用し、2038年問題以降のタイムスタンプ（例: $T = 20000000000$ 秒）でもオーバーフローせずに正確なトークンを算出。
- **ゼロパディング**: 先頭が `0` で始まるコード（例: `081804`, `005924`）も文字列フォーマットで桁落ちせず厳密に保証。

### 3.2 Base32 デコード耐性 (`Base32`)
- **入力サニタイズ**: 小文字の自動大文字変換、空白・タブ・改行・ハイフン（`-`）の自動除去。
- **パディング処理**: 末尾の `=` パディングの有無や、8文字の倍数に満たない不完全長でも正常にデコード。
- **不正文字防御**: Base32 アルファベット（`A-Z`, `2-7`）以外の文字（`0`, `1`, `8`, `9`, 記号等）が含まれる場合は `IllegalArgumentException` をスローし、UI・パーサー側でクラッシュせず安全にエラー処理。

### 3.3 データ永続化とバックアップ暗号化 (`TokenStorage`)
- **端末の中の保存**: アカウントを UTF-8 の JSON 配列にして、アプリ専用の `SharedPreferences`（`kurakagi_tokens_pref`、`MODE_PRIVATE`）に置く。**暗号化はしない。** root 化した端末、ロックを解除した端末、端末を手にした人からは読める。`allowBackup="false"` で OS の自動バックアップには入れない。
- **控え**: `getFilesDir()/accounts_copy.json`。正本と同じ中身（1 つ前の版ではない。消したアカウントが残らない）。正本を書いたあとに、一時ファイルへ書いて `sync` し、名前を変えて置き換える。暗号化はしない（正本と同じ専用の領域）。
- **壊れた物**: 読めなかった中身をそのまま写した `getFilesDir()/accounts_damaged_<時刻>.bin`（正本の XML 全体、無ければ JSON の文字列、読めない控え）。同じ中身は 2 つ作らない。自動では消さず、アプリのデータを消すまで残る。暗号化はしない。
- **読むときの見分け**: 正本を「正常」「一部（JSON の配列だが読めない要素がある）」「不能（配列として読めない、またはキーが無いのにファイルがある）」に分ける。キーもファイルも無い（空の `<map />` だけの場合を含む）初回は正常・0 件。正本が正常なら控えを必要なら書き直すだけ。そうでないときは、先に壊れた物を残し、控えが正常なら控え＋正本で読めて控えに無い物（ID で照合）を返して正本を書き直し「控えから戻した」と知らせる。控えも正常でなければ読める物だけを返し、「一部が読めない」または「読めない」と知らせ、正本にも控えにも書かない。
- **書く順番**: 読めない中身があるのに壊れた物を残せていなければ、保存を断る。次に正本を `commit()` し、失敗したらメモリの値を前に戻して失敗を返す（控えには触らない）。成功したら控えを書く（控えの失敗は全体の失敗にしない。次に読むときに書き直す）。
- **バックアップの書き出し（形式 v2）**: 必ずパスワードで暗号化する。画面では 8 文字以上を求める。平文では書き出さない。
  - 並び: 識別子 `KURAKAGI__ENC2` ｜ 反復回数（4 バイト、ビッグエンディアン）｜ ソルト（16 バイト）｜ IV（16 バイト）｜ 暗号文 ｜ MAC（32 バイト）
  - 鍵の導出: Pure Java の PBKDF2-HMAC-SHA256。既定 60,000 回（読み込みで受け付けるのは 10,000〜5,000,000 回）。32 バイトの元の鍵から、HMAC-SHA256 で暗号化用と MAC 用の 2 つの鍵を分ける。
  - 暗号化: AES-256-CBC / PKCS5Padding。ソルトと IV は書き出すたびに `SecureRandom` で作る。
  - 改ざんの検出: MAC より前の全部に HMAC-SHA256（encrypt-then-MAC）。読み込みでは、復号の前に MAC を確かめる。パスワード違いと改ざんは、どちらも `GeneralSecurityException` で断る。
- **古い形式の読み込みだけ**:
  - 形式 v1（識別子 `RETROAUTH_ENC1`、1.0.0 が書いた物）: PBKDF2-HMAC-SHA1 10,000 回、AES-128-CBC、MAC なし（改ざんは検出できない）。
  - 平文の JSON（初期の試験版の物）: 読み込んだあと、元のファイルを消すよう促す。

---

## 4. UI / UX 仕様

### 4.1 メイン画面 (`MainActivity` / `TokenAdapter`)
- **ヘッダー**: アプリアイコン、現在の時刻補正状態表示（例: `補正: ±0s (正確)`）、`設定` ボタン。
- **グローバルカウントダウン**: 30秒周期の残り秒数とプログレスバーをリアルタイム更新。
- **トークンカード (`item_token.xml`)**:
  - 発行元・アカウント名、6桁または8桁のワンタイムコード（視認性向上のため3桁区切りスペース表示）。
  - カードタップでワンタイムコードをクリップボードへ即座にコピー（Android 13 以降は `android.content.ClipboardManager` で秘密の印を付ける。12 以前は `android.text.ClipboardManager`）。
  - **`▼ 3連コード` トグルボタン**: 押下するとカード下部に「過去（-30s）」「現在」「未来（+30s）」の3つのトークンを横並び表示し、端末の時計が前後1ステップ分ズレていてもログイン可能。
  - **`詳細/鍵` ボタン**: `TokenDetailActivity` へ遷移。

### 4.2 QR スキャン画面 (`ScanActivity`)
- **画面向きとカメラ正立**:
  - `screenOrientation="portrait"`（縦画面固定）。
  - `setCameraDisplayOrientation()` により背面カメラ映像を 90度 正立表示（API 8+ リフレクション呼出で API 7 互換維持）。
  - `SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS` の明示により Android 2.1〜2.3 端末でも正常描画。
- **3段分離レイアウト (`activity_scan.xml`)**:
  - 上部ヘッダー、中央カメラプレビュー＆照準 HUD（`ViewFinderView`）、下部ボタンドック（`手動入力に切り替え` / `キャンセル`）を独立配置し、照準枠とボタンの干渉を完全に排除。
- **ZXing 多重フォールバックデコード (`DecodeTask` / `QrYuvDecoder`)**:
  1. 縦画面回転済み Y プレーンの照準枠領域（クワイエットゾーン欠け防止のため上下左右 +15% 余白拡張）でデコード試行。
  2. 未検出時は縦画面全体でフォールバックデコード。
  3. 特殊なセンサー向きの端末救済として、回転前の原画像全体でもフォールバックデコード。
  4. 各段階で通常読み取り失敗時は白黒反転（ネガコード）での読み取りも試行。
- **ピント制御（オートフォーカス）**:
  - 優先順は `FOCUS_MODE_AUTO` → `FOCUS_MODE_MACRO` → `FOCUS_MODE_CONTINUOUS_PICTURE`。
  - **タップフォーカス**: プレビュー画面または照準枠をタップすると即座に `camera.autoFocus()` をトリガー。
  - **定期リフレッシュ**: 2 秒ごとの `autoFocus()` は `AUTO` と `MACRO` のときだけ。
- **不正 QR コード連続読み込み時のエラー制御**:
  - **単一トースト管理 (`showSingleToast`)**: 新規表示前に既存の Toast を `cancel()` してキューへの蓄積を防止。
  - **デバウンス（クールダウン）**: 同一の不正 QR コードに対しては **2.5秒間** エラー再表示とバイブレーションを抑制。
  - **即時消去**: 画面離脱（`onPause` / `onDestroy`）および正常 TOTP QR 検出時にエラー表示を即座に破棄。
  - **回数式（HOTP）の QR**: 登録せず、対応していないことをトーストで知らせてスキャンを続ける。
  - **成功時のみ振動**: 正しい `otpauth://totp/` QR コードを認識した瞬間のみ 80ms バイブレーションを作動。

---

## 5. Android 互換性・権限設計

- **API 7 互換コーディング規約**:
  - `String.isEmpty()`（API 9+）、`StandardCharsets`（API 19+）、`Objects.requireNonNull`（API 19+）等の非互換 API を一切使用しない。
  - `Camera.setDisplayOrientation`（API 8+）は `Method.invoke` によるリフレクション経由で呼び出し。
- **ランタイム権限 (`PermissionHelper`)**:
  - `targetSdkVersion="34"` 環境において Android 6.0 (API 23) 以降の端末で発生する権限エラーを防ぐため、リフレクションにより `checkSelfPermission` / `requestPermissions` を実装。
  - 実行時に求めるのは `CAMERA` だけ。外部ストレージの 2 つは `maxSdkVersion="18"` なので、Android 6.0 以降では宣言されず、求めない。4.4 以降はシステムのファイル選択画面を使う。
- **マニフェスト互換設定 (`AndroidManifest.xml`)**:
  - `android.hardware.camera` および `autofocus` を `required="false"` とし、カメラ非搭載端末でもインストール・手動運用が可能。
  - `allowBackup="false"` により OS 自動クラウドバックアップからの秘密鍵漏洩を防止。

---

## 6. ビルド・テスト・実機検証結果

### 6.1 ビルド (Gradle)
- Gradle 8.13（Wrapper を同梱）＋ Android Gradle Plugin 8.13.2。`compileSdk 34`・`minSdk 7`・`targetSdk 34`・`versionCode 5`・`versionName 1.1.2`
- Java 8 のソース・バイトコードで書き、D8 が `min-api 7` で 1 つの `classes.dex` にする（コードの縮小・難読化はしない）
- ZXing は Maven Central の `com.google.zxing:core:2.3.0`（1.0.1 まで同梱していた jar と同じ物。SHA-256 で確認）
- リリース版の署名: v1 (JAR) + v2 + v3。鍵とパスワードは `~/.gradle/gradle.properties` の `KURAKAGI_*` から読み、無ければ署名なしの APK を作る
- 単体テスト: `gradlew test` が `HandWrittenTests`（JUnit 4）から `CoreTestRunner` と `ComprehensiveVerificationTest` を走らせる
- **生成物**: `app/build/outputs/apk/release/app-release.apk`（署名後 約 488 KB（1.1.2））

### 6.2 自動テスト
`gradlew test` が `HandWrittenTests`（`CoreTestRunner`・`ComprehensiveVerificationTest` を呼ぶ）・`AccountQrTest`・`OfficialQrTest`・`AccountStoreTest` を走らせる。確かめる内容:
- RFC 6238 公式テストベクター（6桁 / 8桁、2038年問題超え 64bit、ゼロパディング）
- Base32 エッジケース（小文字、ハイフン・空白混在、パディング欠如、不正文字防御）
- 30秒境界値（29.999s → 30.000s）および 3連コード・秒数オフセット検証
- 多言語 JSON 入出力、形式 v2 の暗号化バックアップと改ざんの検出
- 保存データの破損（`AccountStoreTest`）: 読み書きの偽物で、正本が壊れた・一部が読めない・保存に失敗した場合に、控えからの復元、壊れた物の保全、保存の失敗の通知を確かめる。控えと壊れた物のファイルは一時フォルダで確かめる
- QR の生成（`QrEncoder` で作った QR を ZXing で読み戻す）と、プレビュー画像の切り出し・2 値化（`QrYuvDecoder`）。カメラの画像からの読み取りと回転の救済は、自動テストでは確かめていない

### 6.3 実機動作確認済み端末
確かめた端末は README の「作者が確かめた範囲」にまとめてある。
