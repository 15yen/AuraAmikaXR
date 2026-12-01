# OpenAmika 互換サーバーのクライアント通信仕様

Android クライアントが接続するのは、設定画面で保存した単一のオリジンです。例の `<server>` は利用者自身のホスト名と任意のポートに置き換えます。URL にユーザー情報、パス、クエリ、フラグメントを指定できません。Release は HTTPS/WSS を使用し、システム CA と端末のユーザー追加 CA で証明書とホスト名を検証します。Debug のみプライベート IPv4 の `8080` で HTTP/WS を許可します。接続先には、クライアントからアクセスでき、利用者が信頼するサービスを用意してください。

## エンドポイント

| メソッド・パス | 必須の動作 |
|---|---|
| `GET /health` | 明示的な接続確認。HTTP 200 と `{"app":"OpenAmika","status":"ok"}` を返す。応答の上限は 4,096 バイト。 |
| `WS /ws/dialog` | テキスト JSON で設定・ターン・音声イベント、バイナリでマイク PCM を交換する。 |
| `WS /ws/camera` | 正規化済み JPEG をバイナリメッセージ単位で受信する。 |
| `GET /api/vision` | `enabled`（真偽値）、`camera_clients`（数値）、必要に応じて `service.feed_connected`、`description`、`description_age_s` を返す。 |
| `GET /static/sfx/<file>` | `tts_sfx` の WAV 効果音を返す。ファイル名は1パス要素に限定する。 |
| `GET /api/avatar/models`、`GET /api/avatar/models/<id>/motions`、`GET /api/avatar/models/<id>/banks` | モデル登録情報・モーション・感情バンクを返す。描画 JS とモデルは同一オリジンで供給する。 |
| `GET /use` | Debug の手動 WebView 検証用。通常のアバター表示はアプリ内ステージを使う。 |

`/__aura_amika_xr__/stage` は WebView のインターセプターがアプリ内で返します。登録情報が指すファイルと描画エンジンの配置は [README](../README.md) を参照してください。

## 対話と再接続

1. 保存した HTTPS オリジンから `wss://<server>/ws/dialog` を組み立てる。対話スロットは同時に1つ。別のクライアントが占有しているときは、先にそのセッションを終了する。
2. サーバーは `{"type":"ready","brain":true,"tts":true}` などの準備状態を通知する。クライアントは `{"type":"settings","voice_output":true}` で現在の音声設定を送る。
3. テキスト入力は `{"type":"text","text":"こんにちは"}`。クライアントは前後空白を除き、1〜12,000文字を受け付ける。サーバーは `commit` と `turn_id` で発話を確定する。
4. `ai_begin`、`ai_surface_chunk` / `ai_deep_chunk`、`ai_surface_done` / `ai_deep_done`、`ai_end` で応答を構成する。表層・深層の表示は同じターンの中で分ける。エラーは `ai_error`。占有による切断では手動再接続を案内する。
5. 再接続では新たな `ready` を待ち、現在の設定を再送する。完了していない入力を自動再送すると重複するため、利用者が確認する。

## マイクと TTS

- マイクは 16 kHz、mono、signed PCM16 little-endian。1フレームは512サンプル、1,024バイト。`speech_start`、`partial`、`commit`、`cancel` で認識状態が変わる。手動の発話終了では末尾をゼロで埋めて送り、`{"type":"stop"}` を送る。
- 再生中マイク遮断が有効な間は、マイクからの各フレームを同サイズのゼロ PCM に置き換える。キュー排出後400 ms、手動停止後150 ms の残響時間を経て実音声へ戻す。
- `tts_audio` は `turn_id`、`idx`、`audio_b64` と `audio_format:"wav"` を使う。`tts_sfx` は `file` を使う。再生キューは `pause_after`、`surface_last`、`emotion` 等のメタデータを処理する。
- 実際の再生開始・終了に対し `tts_playing`、`tts_finished` を同じ `turn_id`・`idx` で返す。`stop_audio`、割り込み、切断で破棄した古いキューの完了を後続ターンに送らない。

## Vision

JPEG 1枚を `/ws/camera` の1バイナリメッセージとして送ります。クライアントは JPEG 終端を検査し、必要に応じて縮小・再圧縮して 2 MiB 未満に収めます。映像の自動共有は明示的に有効化し、カメラ権限、アクティブな画面、準備済みの対話接続がそろうと開始します。描写は `/api/vision` から取得します。応答はサーバーの共有状態であり、個々の JPEG に対する受領確認や質問との一対一対応はありません。

## 接続確認

信頼するシステム CA で署名されたサーバーは `curl --fail "https://<server>/health"` で確認できます。独自の公開 CA を検証する場合は `curl --fail --cacert "<ca-cert-path>" "https://<server>/health"` を使います。Android 端末には対応する CA を登録し、証明書に記載されたホスト名で接続します。ヘルス確認だけでは推論・会話・モデル表示の動作までは確認できません。
