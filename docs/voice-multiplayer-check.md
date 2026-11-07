# ボイス字幕の実機確認

2026-11-06 に Fabric / Minecraft 26.3 の専用サーバーと、別プロセスの Speaker・Listener クライアントで確認した。画像、実行ログ、音声はリポジトリ外の `C:\lw\_artifacts\chatglot-voice\multiplayer\` に保存している。

## 実行環境

- 専用サーバー: Fabric、`online-mode=false`、`server-ip=127.0.0.1`、SVC `2.6.27+26.3`。
- Speaker: SVC クライアント。Listener: SVC と Chatglot を入れた Fabric クライアント。
- CPU: Intel Core i5-13400F (10 コア / 16 論理プロセッサ)。GPU: NVIDIA GeForce RTX 3060。
- Speaker、Listener、専用サーバーは同じ PC で動かした。Listener の `options.txt` は `inactivityFpsLimit:"minimized"`、`enableVsync:false`、`maxFps:260`。測定中は 30 FPS への張り付きはなく、平均は測定区間により約 777–1,205 FPS。
- Listener の字幕設定: 有効、ローカル `whisper-base`（認識スレッド 2）、表示 `above_head`、発話言語自動判定、翻訳有効、翻訳先 JA、原文表示有効。字幕表示時間はハーネスが 30 秒に設定。
- Gradle の準備タスクが両クライアントの SVC を VOICE・有効・非ミュートに設定し、Listener の話者音量は各ケースの `volume` 値に合わせる。
- SAPI 3 種、日本語 2 種、FLEURS 4 種に加え、14.7 秒の英語 SAPI 発話を使った。すべて 48 kHz、モノラル、16-bit PCM。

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

今回は項目 1〜8 を再確認した。字幕の描画時刻は、受信終了から HUD または頭上描画フックへの初回送出まで。フレーム計測は Listener の GameRenderer 呼び出し間隔から算出した。発話前区間は最初の受信フレームの 3 秒前から、受信区間は最初から最後の受信フレームまで、認識区間は認識処理の開始から完了まで、終了後区間は認識完了後 3 秒間。フレーム時間は平均・中央値・p99・最大を記録した。描画フックは開発用ソースセットだけにある。

| 項目 | 結果 | 根拠 |
| --- | --- | --- |
| 1. Speaker の頭上に英語字幕と訳文 | 合格。Speaker 向きの公式 10 ケース（9 素材と約 15 秒の発話）はすべて最初の surface が above_head。HUD の初回表示は 0 件。 | recheck/screenshots/01-above-head-en.png、05-sequence-order.png、09-long-speech.png、recheck/logs/07-measurement-evidence.log |
| 2. Speaker が画面外の場合 | 合格。カメラを反対向きにすると HUD にフォールバック。エンティティ字幕の HUD フォールバック待ち時間は 250 ms。 | recheck/screenshots/02-hud-fallback.png |
| 3. hud_only | 合格。HUD に表示され、頭上には出ない。 | recheck/screenshots/03-hud-only.png |
| 4. Speaker 音量 0 | 合格。SVC 受信 180 フレーム、字幕なし。 | recheck/screenshots/04-volume-zero.png、recheck/logs/07-measurement-evidence.log |
| 5. 250 ms 間隔の連続発話 | 合格。受信と認識結果は 1→2 の順で、画面には新しい 2 件目だけが表示された。各行を参照文と照合した。 | recheck/screenshots/05-sequence-order.png |
| 6. voice status | 合格。字幕、SVC 接続、Whisper Base 準備完了、カウンターを確認。撮影時点で recognized 14、translated 7、queue drops 0。 | recheck/screenshots/06-voice-status.png |
| 7. FPS と遅延 | 再測定済み。AFK 30 FPS 制限や VSync に張り付かず、フレーム時間分布と各処理時間を記録した。 | 下表、recheck/logs/07-measurement-evidence.log |
| 8. 音声認識精度 | 再測定済み。完全一致だけでなくクリップ平均 WER / CER を記録。 | 下表、recheck/asr/asr-comparison.tsv |

頭上字幕は entity 付きの間、作成直後から HUD に流さず、250 ms 経過後も頭上に一度も送出されなかった場合に限り HUD にフォールバックする。画面外の話者では従来どおり HUD に出て、hud_only と entity なしの字幕も従来どおり HUD に出る。

### 長文と日本語の画面照合

2026-11-07 に、Listener を話者の正面に配置して `above_head` 表示を確認した。画像、拡大画像、確認ログは `C:\lw\_artifacts\chatglot-voice\multiplayer\wrap\` に保存した。

約 14.7 秒の英語長文は `wrap5-long.png` と `wrap5-long-zoom.png` を開き、全行を参照文と照合した。訳文は「最初の旅客列車は静かな駅を 6 時に出発します。古い石橋を渡り、緑の谷を抜け、店が開く前に海岸に到着します。チケットを準備して、青い看板の下でお待ちください。」まで 4 行で全文が表示され、続く原文は「The first passenger train leaves the」／「quiet station at 6. It crosses the old」／「stone bridge, passes through the…」の 3 行だった。各行とも単語の途中で切れておらず、最後の `…` は単語 `the` の後に付く。句読点だけの行、句読点で始まる行もない。素材の参照文は `six` だが認識結果は `6` で、ほかの箇所は一致した。

日本語は `wrap5-ja.png` と `wrap5-ja-zoom.png` で確認した。「明日の午後、駅前の小さなカフェで会いましょう」と表示され、参照文末尾の「。」だけがない。短い英語は `wrap5-en-short.png` と `wrap5-en-short-zoom.png` で確認した。原文は「The green train arrives at the station」／「just before noon.」の 2 行で、単語の途中で切れていない。

確認ログは `logs/wrap-final-listener.log` と `logs/wrap-final-speaker.log`。

### 遅延とフレーム時間

測定時の Listener は inactivityFpsLimit=minimized、enableVsync=false、maxFps=260。発話中の平均 FPS は 777〜1088、発話前 3 秒は 1045、認識完了後 3 秒は 1037 で、30 FPS 制限には張り付かなかった。フレーム時間はレンダーフック間の実測値。下表は SAPI 英語 03 の各区間。

| 区間 | FPS 平均 / 最低 | フレーム時間 平均 / 中央値 / p99 / 最大 (ms) |
| --- | ---: | --- |
| 発話前 3 秒 | 1044.8 / 112.2 | 0.96 / 0.71 / 4.16 / 8.91 |
| 受信中 | 1088.4 / 92.6 | 0.92 / 0.69 / 4.05 / 10.79 |
| 認識中 | 777.1 / 90.7 | 1.29 / 0.93 / 4.74 / 11.03 |
| 認識完了後 3 秒 | 1037.1 / 112.3 | 0.96 / 0.70 / 4.12 / 8.90 |

長文の受信中には最大 154.37 ms のフレーム間隔があり、ヒッチも最大値に残る。認識スレッド数は 2。CPU は Intel Core i5-13400F、GPU は RTX 3060。Speaker、Listener、専用サーバーは同じ PC 上で動作した。

翻訳は Listener 専用の翻訳キャッシュを resetVoiceMultiplayerControl で空にして測定した。SAPI 英語 03 は cache MISS。受信終了から認識表示まで 506.35 ms、翻訳表示まで 877.55 ms、翻訳は認識表示より 371.21 ms 遅れた。認識処理自体は 501.37 ms。比較用の先行ケース 01、02 と長文再撮影は cache HIT だったため、ネットワーク遅延の代表値には使っていない。

### 実機認識精度

WER / CER は各クリップ単位で算出し、ここではクリップ間の単純平均。日本語など空白区切りのない言語では WER の意味が限られるため、CER も併記した。完全一致は大小文字と句読点を無視する。

| 素材 | 完全一致 | 平均 WER | 平均 CER |
| --- | ---: | ---: | ---: |
| SAPI 英語 3 件 | 3/3 | 0.0000 | 0.0000 |
| SAPI 日本語 2 件 | 1/2 | 0.5000 | 0.1154 |
| FLEURS 英語 2 件 | 0/2 | 0.0964 | 0.0501 |
| FLEURS 日本語 2 件 | 0/2 | 1.0000 | 0.3571 |
| 全 9 件 | 4/9 | 0.3548 | 0.1161 |

### 日本語の語尾欠けの切り分け

原因は SpeechAudioProcessor の発話末尾トリムだった。活動検出の終端は音声レベルが下がった最後の母音・摩擦音より手前になり、以前の 18% 相対しきい値が語尾の弱い音を切り落としていた。SAPI 日本語 01 の raw WAV は 4.88 秒、処理後は 3.70 秒から 4.22 秒へ、02 は 4.30 秒、処理後は 3.32 秒から 3.66 秒へ延びた。WAV 末尾には 760 ms 以上の無音があった。実際に SVC で受け取ったのは 01 が約 4.9 秒（245 フレーム）、02 が約 4.34 秒（217 フレーム）で、入力全体が欠けていたわけではない。

Chatglot の音声処理後と SVC 受信 PCM を whisper-base に渡すと、両方とも語尾を復元した。01 は「見えます」まで、02 は「会いましょう」まで出た。一方、01 の先頭「今日は空が」は「床空が」と誤認され、モデルの認識誤りは残る。処理は検出終端後 500 ms の 20 ms 枠を走査し、活動検出で得た有声音 RMS の 7% と、発話前の静かな枠から推定した雑音 RMS の 1.3 倍のうち大きい方以上の最後の枠から 300 ms を残す。発話前の静かな枠がない場合、少なくとも100 ms分の走査枠があり、p10が有声音 RMS の 7%を超え、p90/p10 が 1.3 以下なら、走査枠RMSの下位25%を雑音床として推定する。それ以外は7%以下の走査枠から下位25%を雑音として見積もる。無音末尾の長さでは説明できず、原因は本番のトリム処理と確認できた。

同じ日本語 WAV を 16 kHz 変換のみの raw 入力、本番の AudioSegmenter / PcmResampler / SpeechAudioProcessor / SpeechLevelNormalizer 後の入力で比較し、自動言語判定と ja 指定、whisper-base / whisper-small、tailPaddings 0 / 300 / 1000 ms も試した。実際の受信 PCM では tailPaddings によらず同じ語尾が得られ、LocalSpeechEngine の設定は変更していない。全比較結果と音声はリポジトリ外の recheck/asr と recheck/rx-probe に保存した。

docs/voice-bench-results.md の手順に沿った FLEURS 72 クリップの whisper-base / 自動判定 / 2 スレッド / 3 回デコード比較では、英語 WER は変更前後とも 12.58%、日本語 CER は 33.02% から 31.16% へ改善し、72 件中のゲート誤拒否は前後とも 0 件だった。SAPI 英語も 3/3 一致を維持した。ベンチマーク TSV は recheck/asr/voice-bench-before.tsv と recheck/asr/voice-bench-after.tsv。

実機受信 PCM での whisper-base は 4/9 一致、平均 WER 0.3468 / CER 0.1431。whisper-small は 5/9 一致、平均 WER 0.2857 / CER 0.0658。モデル差も測定したが、語尾欠けの主因は Chatglot のトリムにあった。

## 再測定ファイル

スクリーンショット、Listener / Speaker / server のログ、ケース別結果、フレーム統計、ASR 比較、受信音声は C:/lw/_artifacts/chatglot-voice/multiplayer/recheck/ に保存した。ログ要約は recheck/logs/07-measurement-evidence.log。素材音声、Whisper モデル、画像、ログはリポジトリに含めない。

## 問題・修正

- entity 付き字幕の HUD 一瞬表示は、初回頭上描画前に HUD 判定が走るフレーム順序が原因だった。作成後 250 ms の猶予を設け、期限後も頭上に描画されなかった字幕だけを HUD に出す。
- 頭上の 3 行 / 160 px 上限では長い訳文が切れていたため、7 行 / 200 px に広げ、訳文を優先し、原文は残りの行に配置する。切れた行には … を付け、句読点だけの行や句読点始まりを作らず、新しい字幕を優先する。
- 語尾欠けは本番の音声トリムが原因だった。quiet tail の保持を加え、FLEURS ベンチマークで英語の悪化がなく、日本語 CER は改善した。
- FPS / 翻訳遅延の旧値は破棄した。FPS 制限設定を更新し、冷えた翻訳キャッシュで測り直した。
- dev ハーネスとフックは voiceMultiplayer ソースセットに限定した。通常 jar の内容をビルド後に実際に検査する。

既存の docs/voice-gametest.md はシングルプレイのエンティティ音声チャネル確認を扱い、今回の専用サーバーでの別プレイヤー確認とは範囲が異なる。