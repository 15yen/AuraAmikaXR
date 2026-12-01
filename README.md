# AuraAmikaXR

XREAL AURA / Android XR 向けのローカル AI コンパニオンクライアントです。Android 側が表示・録音・再生・撮影を担当し、会話・記憶・音声認識・音声合成・画像の解釈は利用者が用意する OpenAmika 互換サーバーが担当します。公開物はソースコードです。

Full Space の生活モードでは Live2D キャラクター、吹き出し字幕、操作 HUD を視界に配置します。管理モードでは会話、Vision、設定・診断を操作できます。両モードは同じ WebView を共有し、キャラクターの下端は透過フェードします。自動ビジョンは会話中のカメラ画像を継続共有します。既定の再生中マイク遮断では、TTS 再生中も送信周期を保ち、録音サンプルをゼロ PCM に置き換えます。

## ビルドとテスト

検証済みの実機は XREAL AURA（Android XR、Android 14 / API 34）。ビルドには JDK 25、Android SDK Platform 37、同梱の Gradle Wrapper 9.8.2 を使用します。`compileSdk` / `targetSdk` は 37、`minSdk` は 34 です。

1. JDK 25 と Android SDK をインストールし、SDK Manager で Platform 37 と対応する Build Tools を用意します。SDK の場所は `ANDROID_HOME` または未追跡の `local.properties` の `sdk.dir` に指定します。
2. OS・CPU に合う JDK を `JAVA_HOME` に指定します。`gradle/gradle-daemon-jvm.properties` の自動取得が環境に合わない場合は、インストール済みの JDK 25 を使ってください。必要に応じてユーザー用 `gradle.properties` に `org.gradle.java.installations.paths=<JDK 25 の絶対パス>` を指定すると Gradle が検出できます。初回の依存解決にはネットワーク接続が必要です。
3. リポジトリのルートで次を実行します。

**Windows（PowerShell）**

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
```

**macOS / Linux**

```sh
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

実行属性が保持されていないアーカイブから使う場合は `sh gradlew testDebugUnitTest`、`sh gradlew assembleDebug` でも実行できます。生成先は `app/build/outputs/apk/debug/app-debug.apk` です。実機へは Android SDK Platform Tools の `adb install -r app/build/outputs/apk/debug/app-debug.apk` でインストールできます。

バックエンドなしでもビルド、JVM テスト、起動、設定画面、対応実機での HUD／管理モードの切替を確認できます。会話、STT/TTS、Vision の描写、モデル表示にはサーバーが必要です。

## 最初の接続

初回起動時の接続先は空です。生活モードの操作から「管理パネル」→「設定」を開き、「サーバー」の Base URL に自分のサーバーのオリジン（例 `https://amika.example:8443`）を入力して「保存」を押します。保存後に「接続確認」で `GET /health` を確認できます。次回起動時は保存済みの接続先を復元します。Full Space で表示条件がそろうとアバターを読み込みます。会話とマイクは明示操作で開始します。

| ビルド | 接続条件 |
|---|---|
| Release | HTTPS/WSS 必須。システム CA と端末のユーザー追加 CA を信頼します。接続名と証明書を一致させてください。 |
| Debug | HTTPS/WSS に加え、プライベート IPv4 のポート `8080` に限り HTTP/WS のテストができます。平文区間では画像・音声・テキストが暗号化されないため、管理するテスト LAN で使用してください。 |

Base URL にはパス、クエリ、認証情報を含めません。サービスの準備、対話ソケットの占有、フレーム形式は[通信仕様](docs/OPENAMIKA_PROTOCOL.md)に記載しています。

## Live2D と描画資産をサーバーに配置する

リポジトリに含まれるアバターステージは `app/src/main/assets/avatar/stage.html` と `stage.js` です。Live2D Cubism Core とモデル本体は同梱していません。接続先は WebView が実行する JavaScript の供給元にもなるため、自分が管理するか信頼できる HTTPS サーバーを指定してください。

1. Cubism SDK for Web、互換の PixiJS と pixi-live2d-display、OpenAmika 対応描画エンジンを用意します。Core の利用条件、各ライブラリのライセンス、モデル・テクスチャ・モーションの利用権とサーバー配信条件を個別に確認してください。[Cubism SDK for Web](https://www.live2d.com/sdk/download/web/)・[Live2D 出版許諾](https://www.live2d.com/sdk/license/)
2. 次のパスを **Base URL と同一オリジン**で提供します。表のパスはサーバーの公開 URL です。Android プロジェクトへのコピーは不要です。

| サーバーパス | 配置するもの・返すもの |
|---|---|
| `/ui/vendor/live2dcubismcore.min.js` | 利用条件を確認して取得した Cubism Core for Web |
| `/ui/vendor/pixi-legacy.min.js` | 描画エンジンと互換性のある PixiJS legacy ビルド |
| `/ui/vendor/cubism4.min.js` | 同じ版の組み合わせに対応する pixi-live2d-display の Cubism 4 ビルド |
| `/ui/live2d-engine.js` | `window.OpenAmikaAvatar` を提供する互換エンジン。初期化、感情・モーション、リサイズ、モデル参照をステージが使用します。 |
| `/api/avatar/models` | モデル登録情報の JSON。`models` に `role` が `agent` 以外のモデルを少なくとも1つ登録し、利用できる `emotions` を返します。 |
| `/api/avatar/models/<id>/motions`、`/api/avatar/models/<id>/banks` | エンジンが参照するモーションと感情バンクのメタデータ |
| `/avatar_models/<model>/…` | 権利を確認した `.model3.json`、`.moc3`、テクスチャ、表情、モーション、物理設定など。モデル定義からの相対パスを維持します。 |

3. 登録情報が返すモデル URL と各ファイルを同一オリジンから取得できることを確認してから、アプリで接続先を保存します。モデル ID は英数字・アンダースコア・ハイフンの1〜64文字です。描画には WebGL 対応 WebView が必要です。

## プライバシーと録画

アプリのネイティブ通信は、カメラの JPEG、マイク音声、会話テキストを利用者が設定した接続先にのみ送信します。自動ビジョンは既定 OFF で、有効にすると権限・接続などの条件を満たした間、撮影を繰り返します。サーバーでの保存や推論事業者への転送は、そのサーバーの構成に従います。

`allowAudioPlaybackCapture="true"` を使用しています。「録画向け音声モード」は既定 OFF です。ON にすると録音・再生の終了後にメディア経路へ切り替わり、対応するシステム録画に TTS の会話音声が入ります。実際の録画結果は端末と録画機能に依存します。スクリーンショット・録画・診断を共有する前に、会話、撮影背景、識別情報を確認してください。

## ライセンスと配布範囲

自作コードは [Apache License 2.0](LICENSE) で公開します。ビルド済み APK は配布しません。直接依存の Jetpack XR・Compose・OkHttp 等は Apache-2.0、テスト用 JUnit 4 は EPL-1.0 です。外部の描画コード・モデルには各権利者の条件が適用されます。

推移依存の `com.google.ar:core` には ARCore Additional Terms of Service が適用されます。APK を独自に再配布する場合は、推移依存を含めたライセンス通知と、ARCore の規約・利用者向けプライバシー表示を別途確認してください。[ARCore 追加規約](https://developers.google.com/ar/develop/terms)・[プライバシー表示要件](https://developers.google.com/ar/develop/privacy-requirements)

検証範囲は上記の環境です。端末の XR 機能、WebView、カメラ、サーバー実装によって利用できる機能は異なります。保証条件は LICENSE を参照してください。
