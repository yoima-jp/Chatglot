# ボイス字幕の実機確認

2026-11-06 に Fabric / Minecraft 26.3 の専用サーバーと、別プロセスの Speaker・Listener クライアントで確認した。画像、実行ログ、音声はリポジトリ外の `C:\lw\_artifacts\chatglot-voice\multiplayer\` に保存している。

## 実行環境

- 専用サーバー: Fabric、`online-mode=false`、`server-ip=127.0.0.1`、SVC `2.6.27+26.3`。
- Speaker: SVC クライアント。Listener: SVC と Chatglot を入れた Fabric クライアント。
- CPU: Intel Core i5-13400F (10 コア / 16 論理プロセッサ)。GPU: NVIDIA GeForce RTX 3060。
- Listener: 描画距離 16、シミュレーション距離 12、Fancy、VSync 有効、上限 120 FPS。測定中は平均 29–30 FPS、最低 29 FPS（1 FPS 換算で約 33.3–34.5 ms）。
- Listener の字幕設定: 有効、ローカル `whisper-base`、表示 `above_head`、発話言語自動判定、翻訳有効、翻訳先 JA、原文表示有効。字幕表示時間はハーネスが 30 秒に設定。
- Gradle の準備タスクが両クライアントの SVC を VOICE・有効・非ミュートに設定し、Listener の話者音量は各ケースの `volume` 値に合わせる。
- SAPI 3 種と FLEURS 4 種を使い、英語・日本語を再生。すべて 48 kHz、モノラル、16-bit PCM。

## 実行方法

必要なものは Java 25、Gradle の通常要件、Windows SAPI の英語音声（日本語音声があれば日本語も生成）、Python 3、ネットワーク接続、外部ディレクトリに置いた `whisper-base` である。SVC jar は Gradle の既存タスクが取得し、SHA-512 を検証する。

リポジトリルートで、モデルと音声を外部に用意する。

```powershell
$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
python tools/voice-bench/fetch_models.py "$env:TEMP\chatglot-whisper"
.\tools\voice-multiplayer\generate_sapi_fixtures.ps1
python tools/voice-bench/prepare_fleurs.py "$env:TEMP\chatglot-voice-bench-fleurs" --samples 2

$audio = 'C:\lw\_artifacts\chatglot-voice\multiplayer\audio'
Copy-Item "$env:TEMP\chatglot-voice-bench-fleurs\audio\en\01.wav" "$audio\fleurs-en-01.wav"
Copy-Item "$env:TEMP\chatglot-voice-bench-fleurs\audio\en\02.wav" "$audio\fleurs-en-02.wav"
Copy-Item "$env:TEMP\chatglot-voice-bench-fleurs\audio\ja\01.wav" "$audio\fleurs-ja-01.wav"
Copy-Item "$env:TEMP\chatglot-voice-bench-fleurs\audio\ja\02.wav" "$audio\fleurs-ja-02.wav"
```

FLEURS の参照文と出典は、取得スクリプトが作る `manifest.tsv` と `source.json` にある。確認時はデータセット revision `70bb2e84b976b7e960aa89f1c648e09c59f894dd` の CC-BY-4.0 音声を使用した。

制御ファイルは過去の実行内容を保持するため、毎回クライアント起動前に初期化する。専用サーバー、Speaker、Listener はそれぞれ別の PowerShell ウィンドウで起動する。次の例ではモデルの出力先を `$env:TEMP\chatglot-whisper\whisper-base` とする。

```powershell
$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
.\gradlew.bat :fabric:resetVoiceMultiplayerControl --no-daemon `
  -Pvoice_multiplayer_artifact_dir='C:/lw/_artifacts/chatglot-voice/multiplayer'
```

サーバーを起動する。

```powershell
$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
.\gradlew.bat :fabric:runVoiceMultiplayerServer --no-daemon `
  -Pvoice_multiplayer_artifact_dir='C:/lw/_artifacts/chatglot-voice/multiplayer'
```

別々のウィンドウで Speaker、Listener の順に起動する。Listener には外部モデルのパスを渡す。

```powershell
$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
.\gradlew.bat :fabric:runVoiceMultiplayerSpeaker --no-daemon `
  -Pvoice_multiplayer_artifact_dir='C:/lw/_artifacts/chatglot-voice/multiplayer'
```

```powershell
$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
.\gradlew.bat :fabric:runVoiceMultiplayerListener --no-daemon `
  -Pvoice_multiplayer_artifact_dir='C:/lw/_artifacts/chatglot-voice/multiplayer' `
  -Pvoice_gametest_model_dir="$env:TEMP/chatglot-whisper/whisper-base"
```

両者が接続したら、サーバーコンソールで Listener を Speaker の 4.5 ブロック前に固定する。

```text
execute in minecraft:overworld run tp Listener 0.5 -60 0.5 180 0
execute in minecraft:overworld run tp Speaker 0.5 -60 -4.5 0 0
```

Speaker は SVC の VOICE モードを使い、ハーネスの無音合成マイクに 20 ms ごとのサンプル枠を供給する。`control\cases.tsv` に次の 8 列をタブ区切りで書くと、Listener の準備完了後に Speaker が自動送信する: `id`, `display`, `volume`, `camera`, `reference text`, `WAV path`, `gap ms`, `clear captions`。例:

```text
en-01	above_head	1.0	speaker	Hello, this is a live voice caption test.	C:\lw\_artifacts\chatglot-voice\multiplayer\audio\sapi-en-01.wav	0	true
```

`camera` は `speaker` または `away`、`display` は `above_head` または `hud_only`。同じ `cases.tsv` 内では ID を一意にし、`display`・`volume`・`camera`・`clear captions` の値を全行同じにする。ハーネスは混在や重複 ID を拒否して両クライアントのキューを空にし、設定はバッチ開始時に一度適用する。字幕クリアもバッチ開始時に一度だけ行うため、連続発話では次のように全行で `true` を指定する。設定を変えるときは現在のバッチが終わってから、`cases.tsv` を新しい均一設定で置き換える。

```text
seq-01	above_head	1.0	speaker	Hello, this is a live voice caption test.	C:\lw\_artifacts\chatglot-voice\multiplayer\audio\sapi-en-01.wav	250	true
seq-02	above_head	1.0	speaker	The green train arrives at the station just before noon.	C:\lw\_artifacts\chatglot-voice\multiplayer\audio\sapi-en-02.wav	0	true
```

HUD 表示の `/chatglot voice status` を撮るときは `control\command.txt` に同じコマンドを書く。スクリーンショット依頼は `control\screenshot.tsv` に `依頼 ID<TAB>保存先の絶対パス` を書く。サーバーの無人時自動停止を避ける `pause-when-empty-seconds=0` も開発用サーバー設定に含めている。

SAPI と FLEURS の WAV、モデル、スクリーンショット、ログはすべてリポジトリ外に置く。追加ソースは `voiceMultiplayer` の開発用ソースセットだけで、通常の Fabric jar には含めない。

## 音声経路

Speaker の PCM は SVC クライアントの `MergeClientSoundEvent` に注入した。実行時ログには 179–391 個の `ClientSoundEvent` が記録され、Listener 側では対応する UUID の `ClientReceiveSoundEvent.EntitySound` が到着した。経路は `MicThread` → `MergeClientSoundEvent` → SVC 音声処理・Opus 送信 → 専用サーバー → Listener のエンティティ音声イベントである。専用サーバーから直接音を流すフォールバックは使っていない。

確認した SVC ソースは [MergeClientSoundEvent](https://raw.githubusercontent.com/henkelmax/simple-voice-chat/26.3/api/src/main/java/de/maxhenkel/voicechat/api/events/MergeClientSoundEvent.java)、[ClientSoundEvent](https://raw.githubusercontent.com/henkelmax/simple-voice-chat/26.3/api/src/main/java/de/maxhenkel/voicechat/api/events/ClientSoundEvent.java)、[MicThread](https://raw.githubusercontent.com/henkelmax/simple-voice-chat/26.3/common-client/src/main/java/de/maxhenkel/voicechat/voice/client/MicThread.java)、[VoiceMicrophoneProcessor](https://raw.githubusercontent.com/henkelmax/simple-voice-chat/26.3/common-client/src/main/java/de/maxhenkel/voicechat/voice/client/VoiceMicrophoneProcessor.java) である。SVC のこの経路は、マイク処理から音声フレームが供給されない PTT 待機中には発火しない。そこで開発用の無音マイクを VOICE モードで動作させ、Merge イベントで素材 PCM を合成した。物理マイク、仮想オーディオドライバ、Windows のサウンド設定は使っていない。

## 確認結果

「描画遅延」は最後の受信フレームから、既存の HUD 描画処理または上頭テキストの `SubmitNodeCollector` に初回送出されるまでの実測時間。画面合成後のピクセル時刻ではなく、次の描画フレームで表示される。FPS 30 の区間では垂直同期による追加待ちは最大約 33.3 ms。描画フックは開発用ソースセットだけに置いた。

| 項目 | 結果 | 根拠 |
| --- | --- | --- |
| Speaker の頭上に英語原文と日本語訳 | 合格。画面で Speaker の名札より上に両方表示された。 | `01-above-head-en.png` |
| Speaker が画面外のときの HUD フォールバック | 合格。カメラを反対向きにしても Speaker 名付きで表示された。 | `02-hud-fallback.png` |
| `hud_only` 表示 | 合格。HUD に表示され、エンティティ頭上には字幕が出なかった。 | `03-hud-only.png` |
| Speaker の音量 0 | 合格。SVC 受信 180 フレーム、字幕なし。判定は `rxFrames > 0` かつ `caption=none` の場合だけ合格。0 フレーム受信または字幕生成は不合格として記録する。検証後は音量 1.0 に復帰。 | `04-volume-zero.png`, `07-measurement-evidence.log` |
| 短い間隔の連続発話 | 合格。250 ms 間隔の 2 発話の認識・翻訳が 1→2 の順で記録され、古い結果の後着はなかった。画像は新しい 2 件目を表示。 | `05-sequence-order.png`, `07-measurement-evidence.log` |
| `/chatglot voice status` | 合格。字幕と SVC 接続、モデル準備、カウンターが表示された。 | `06-voice-status.png`, `logs/06-voice-status.txt` |
| 遅延・FPS | 計測完了。各発話の描画送出、翻訳送出、認識時間を下表に記録。FPS は平均 29–30、最低 29。 | `07-measurement-evidence.log` |
| 参照文との一致 | 部分合格。SAPI 英語 3/3 と連続発話 2/2 は一致。SAPI 日本語 0/2、FLEURS 英語 0/2、日本語 0/2 は不一致。大小文字・句読点を無視して比較。 | `07-measurement-evidence.log` |

「初回画面」は最初に画面へ出た面（HUD / 頭上）。`above_head` 設定でも、字幕ストア更新とエンティティ描画の位相によって最初の一回が HUD になる場合があった。`01-above-head-en.png` では最終表示が頭上であることを目視確認した。認識・翻訳が同じ描画フレームに間に合った場合、両方の表示遅延は同じ値になる。FPS は発話前 3 秒 / 認識中 / 翻訳データ更新後 3 秒の平均 FPS（括弧内は最低 FPS）。

| 素材 | 参照文 | 認識結果 | 翻訳 | 初回画面 | 音声末→表示 ms | 認識 ms | 音声末→訳表示 ms | FPS 前 / 認識中 / 後 (平均/最低) |
| --- | --- | --- | --- | --- | ---: | ---: | ---: | --- |
| SAPI EN 01 | Hello, this is a live voice caption test. | Hello, this is a live voice caption test. | こんにちは、生音声字幕テストです。 | HUD | 353.47 | 329.80 | 353.47 | 30/30 · 30/30 · 30/30 |
| SAPI EN 02 | The green train arrives at the station just before noon. | The green train arrives at the station just before noon. | 緑色の電車は正午前に駅に到着します。 | HUD | 411.85 | 395.84 | 411.85 | 30/29 · 29/29 · 30/29 |
| SAPI EN 03 | Please leave the silver lantern beside the old stone bridge. | Please leave the silver lantern beside the old stone bridge. | 古い石橋の横にある銀の灯籠を残してください。 | HUD | 448.29 | 433.77 | 448.29 | 30/30 · 30/30 · 30/30 |
| SAPI JA 01 | 今日は空がよく晴れていて、遠くの山まできれいに見えます。 | 床空がよく晴れていて、遠くの山まで綺麗に見 | 同言語のため翻訳なし | HUD | 685.02 | 676.93 | — | 30/29 · 30/30 · 30/30 |
| SAPI JA 02 | 明日の午後、駅前の小さなカフェで会いましょう。 | 明日の午後、駅前の小さなカフェで会い | 同言語のため翻訳なし | HUD | 708.52 | 697.53 | — | 30/30 · 30/30 · 30/29 |
| FLEURS EN 01 | He did not set a figure for the cuts, saying they will be made based on China's economic output. | He did not set a figure for the cut saying they will be made based on China's economic output. | 同氏は、中国の経済生産高に基づいて削減額が決定されると述べ、削減額については明らかにしなかった。 | HUD | 714.60 | 702.68 | 714.60 | 30/30 · 30/30 · 30/29 |
| FLEURS EN 02 | The hot chocolate is up to Belgian standards. Fruit juices are pricey but excellent. | The hot chocolate is up to Belgian standards. Freefuses are pricey but excellent. | ホットチョコレートはベルギーの基準に達しています。フリーヒューズは高価ですが優れています。 | HUD | 588.61 | 580.12 | 588.61 | 30/30 · 30/30 · 30/30 |
| FLEURS JA 01 | 現在、翅を折り返すことができない昆虫はトンボとカゲロウのみです。 | 現在、羽を折り返すことができない勘労は、とんもと羽べるのみです。 | 同言語のため翻訳なし | HUD | 1019.81 | 982.99 | — | 30/30 · 30/30 · 30/29 |
| FLEURS JA 02 | 群島や湖では、必ずしもヨットは必要ありません。 | 軍統や水浴びでは必ずしもよっとは必要ありません。 | 同言語のため翻訳なし | HUD | 587.62 | 569.88 | — | 30/30 · 30/30 · 30/29 |
| 連続 SAPI EN 01 | Hello, this is a live voice caption test. | Hello, this is a live voice caption test. | こんにちは、生音声字幕テストです。 | HUD | 364.56 | 357.44 | 364.56 | 30/29 · 29/29 · 30/29 |
| 連続 SAPI EN 02 | The green train arrives at the station just before noon. | The green train arrives at the station just before noon. | 緑色の電車は正午前に駅に到着します。 | 頭上 | 455.07 | 423.05 | 455.07 | 30/30 · 30/30 · 30/30 |

ステータス画面の撮影時点では `gate accepted 11 / rejected 0 · muted frames 180 · out-of-range frames 0`、`recognized 11 · translated 7 · queue drops 0`。FPS の計測ウィンドウ外では起動直後に 113–118 FPS の読み値もあったが、ケース計測中の表の値は安定していた。

## 問題・修正

- SAPI 日本語と FLEURS の認識精度は不十分だった。日本語 4 件と FLEURS 英語 2 件が参照文に一致しなかった。ローカル Whisper 認識の精度問題で、字幕表示・SVC 接続の不具合ではないため本番コードは変更していない。
- 実行中に専用サーバーが無人 60 秒で停止し、クライアント接続待ちが進まない事象があった。開発用 `server.properties` を `pause-when-empty-seconds=0` に変更し、新設定で再起動後、無人のまま 60 秒を超えても停止しないことを確認した。
- 制御ファイルは外部 run ディレクトリに残るため、以前の `cases.tsv` を Speaker が再送することがあった。起動前に `resetVoiceMultiplayerControl` を実行する手順を追加した。
- 実測中に本番コードの修正は不要だった。描画・認識・SVC の計測フック、無音マイク、制御ファイル操作はすべて開発用ソースセット。
- 既存の `docs/voice-gametest.md` はシングルプレイのエンティティ音声チャネル確認を説明しており、今回の専用サーバー・別プレイヤー確認と矛盾しない。
