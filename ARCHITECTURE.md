# ARCHITECTURE.md — 架構與演算法

Android App（Kotlin、無 Compose、純 Activity/View），套件 `com.tim.karaoke`，minSdk 29、target/compileSdk 35。
用途：使用者在**自己的串流播放器**（酷狗、YT Music、Spotify、KKBOX…）播歌，本 App 顯示逐字歌詞／懸浮歌詞，有音準線的歌可即時評分。
擁有者／管理員另外用「學旋律」錄下播放器的人聲產生音準線，上傳到共享歌庫（Firebase）給大家下載。

## 1. 檔案地圖（`app/src/main/java/com/tim/karaoke/`）

### 偵測播放與歌詞
| 檔案 | 用途 |
|---|---|
| `LyricListenerService.kt` | **核心**。通知存取權服務：讀其他 App 的 MediaSession（歌名/歌手/長度/位置）、抓歌詞、驅動懸浮窗、seek、每 50 ms tick |
| `MediaState.kt` | 輪詢目前播放中的 App（播放中優先，其次酷狗），安全 seek |
| `Config.kt` | `Prefs`/`Config` 所有設定（SharedPreferences，服務監聽變化即時套用）；`MusicApps` 預設偵測清單 |
| `LyricsFetcher.kt` | 酷狗／LRCLIB 歌詞搜尋候選；**跨播放器歌曲識別碼**（去括號/MV、轉簡體、去標點、歌手取第一位） |
| `Lrc.kt` | LRC / KRC（酷狗逐字）/ QRC 解析 |
| `ChineseConverter.kt` | OpenCC s2twp 簡轉台繁（字典在 `assets/opencc/`） |
| `SharedLyrics.kt` | 懸浮與跟唱共用歌詞快取 `companion/<id>/lyrics.txt` |
| `OverlayController.kt` | 懸浮歌詞視窗（雙行、控制列、鎖定穿透、「換詞」歌詞版本選單、「願」小圓鈕第二視窗、選單開著再點歌詞→開播放 App） |
| `KaraokeTextView.kt` | 卡拉 OK 歌詞元件（懸浮＋跟唱共用）：逐字填色、唱到的字跳起放大。排版用 TextView，只自己畫字，不每幀重新排版；時間計算在 `WordPop`（純邏輯，有單元測試） |
| `ActionReceiver.kt` | 通知列按鈕（顯示/隱藏、鎖定/解鎖） |

### 練唱與評分
| 檔案 | 用途 |
|---|---|
| `CoverArt.kt` | 找目前歌曲封面：媒體資訊圖→圖片網址→播放通知大圖→酷狗曲庫（歌名＋歌手都相符才用，圖片走 https）；換歌後 10 秒內每秒看、之後每 5 秒 |
| `CoverColors.kt` | 封面取色與配色 `CoverTheme`（純邏輯，有單元測試）：依彩度加權挑主色相→六個固定強調色之一；依封面最亮處決定底色要蓋多深（強調色對比 ≥ 4.5、上區白字 ≥ 7）；軟體模糊 |
| `ImmersiveViews.kt` | `BackdropView`（封面分三區壓暗、換圖淡入）、`PlayButtonCell`（漸層圓鈕、呼吸光暈、按壓回彈）、`GlowSeekBar`（柔光、圓點縮小但觸控範圍不變）、`LineIcon`（細線圖示）、`Glow`（三處柔光強度比例） |
| `CompanionActivity.kt` | **最大檔（~2400 行）**。跟唱畫面＋擁有者工具：音準線、評分、偏移、學旋律、自動學旋律、排隊錄歌、歌單轉排隊、願望待命、比對測試 |
| `PitchView.kt` | 捲動音準條（灰＝要唱、綠黃紅＝命中、青線＝你的音高） |
| `Pitch.kt` | YIN 基頻偵測、MIDI 換算、八度折疊 |
| `Scorer.kt` | 逐音框評分＋分段曲線 |
| `UltraStar.kt` | 音準線格式（Note/Phrase/SongData） |
| `FloatPitch.kt` | 懸浮迷你音準線＋`FloatMicService`（麥克風前景服務）；本機沒線時自己查共享歌庫 |
| `FloatActivity.kt` | 動態歌詞設定頁（分頁、權限） |
| `MainActivity.kt` / `Guide.kt` | 首頁（練歌／動態歌詞）、首次引導、App 內更新入口 |

### 學旋律（產生音準線）
| 檔案 | 用途 |
|---|---|
| `CaptureService.kt` | MediaProjection 錄播放聲音 → 11025 Hz → 每 10 ms YIN → `Learner.track`／RawTrack（含每格局部谷 `hasValleys`，v3 需要） |
| `LearnV3.kt` | **目前錄歌用的演算法 v3.1**（見 §4） |
| `NoteGenerator.kt` | v1、v2 演算法、cleanup、raw.bin 編解碼 |
| `LearnedActivity.kt` | 學過的歌清單、刪除、重新產生、學旋律紀錄 |
| `AudioDecoder.kt` | 音檔解碼（舊匯入模式用） |

### 共享歌庫、錄歌自動化
| 檔案 | 用途 |
|---|---|
| `Cloud.kt` | Firebase：Google 登入（Credential Manager）、songs/versions、wishes、claims、reports、roles、users |
| `CloudActivity.kt` | 共享歌庫頁（搜尋、下載、上傳、長按用酷狗播、擁有者刪歌、管理員設定、問題回報清單） |
| `WishActivity.kt` / `QuickWish.kt` | 願望清單頁／懸浮「願」鈕（本機→共享歌庫→都沒有才許願） |
| `KugouPlayer.kt` | 叫酷狗播指定歌：搜尋拿目前版本 hash → `kugou://start.weixin?{"cmd":212,...}` |
| `KugouAccessService.kt` | 選用無障礙服務：只看酷狗，打開「伴唱」、把「声伴比例」拉到最左（純人聲） |
| `VocalSessionCache.kt` | dev33：確認純人聲後依 MediaSession token 快取，仍需畫面伴唱啟用證據；失敗/重啟重驗（實機待驗） |
| `PlaylistImport.kt` | 歌單連結 → 「歌名 - 歌手」清單（KKBOX 風雲榜、Spotify、YT Music、Apple Music、酷狗） |
| `Updater.kt` | App 內更新（讀 `BuildConfig.UPDATE_REPO` 的 Releases；dev 版只看 `karaoke-dev-`） |

### 舊功能（程式保留、**沒有 UI 入口**，不要當現有功能）
`ImportActivity`、`SingActivity`、`SongStore`、`SongImporter`、`Midi`：伴奏匯入＋UltraStar/MIDI/LRC 練唱模式。

### 其他
`KaraokeApp.kt`（未捕捉例外寫 `files/crash.txt`）、`Insets.kt`（edge-to-edge）、`PlaybackIcons.kt`（自畫圖示，避免三星 emoji）。
測試：`app/src/test/`（CoreTest、LearnV2Test、LearnV3Test、MidiTest…）。

## 2. 資料流

### 練唱（所有使用者）
```
播放器 MediaSession ──通知存取權──> LyricListenerService / MediaState
   └─ 歌名+歌手 → 識別碼 → 本機 companion/<id>/ 有歌詞/音準線？
        ├─ 歌詞：LyricsFetcher 搜尋 → Lrc 解析 → 簡轉繁 → SharedLyrics 快取
        └─ 音準線：本機沒有 → Cloud.versionsAny（單首 get，≤5 筆）下載 → notes.txt
麥克風 → YIN（~23 ms 一框）→ 時間＝播放位置 − 分析窗延遲 − 收音延遲(預設150ms) − 偏移
       → Scorer 比對音準線 → PitchView / FloatPitch 顯示
```

### 學旋律／排隊錄歌（擁有者／管理員，通常在模擬器）
```
排隊清單（手貼或 PlaylistImport）／願望清單／自動學（跟著酷狗歌單）
 → KugouPlayer 叫歌 → (KugouAccessService 切純人聲) → 確認播的是目標歌（不是試聽片段、付費、無伴唱）
 → 已學過（本機或雲端有 v3）？→ 跳過
 → Cloud.claim 交易認領（他台 15 分鐘內遇到就切歌）
 → CaptureService 錄整首 → LearnV3.track → LearnV3.generate(歌詞時間) → notes.txt + algo.txt("v3")
 → Cloud.upload（versions/{uid}，algo:"v3"）→ 釋放認領 → 下一首
 失敗記錄：companion/no_accomp.txt（無伴唱，本輪跳過）、skipped.txt（付費等）
 願望待命：錄完無願望→暫停酷狗待命，監看新願望＋每 10 分鐘輪詢，時段外暫停
```

### dev33 沉浸式練唱介面
`CompanionActivity` 讀 SharedPreferences 的 `immersiveLook`（預設 true），經典模式可切回；`PitchView.immersiveStyle` 僅繪圖。背景使用 MediaMetadata 封面（可用時；API31+ 模糊）及深藍漸層，保留原歌詞、時間軸、音準線與評分資料流。無音準線卡片為 ScrollView；舊自動學旋律的說明/勾選項同一 ScrollView，對話按鈕固定。

## 3. 儲存

**本機** `files/companion/<歌曲ID>/`：`notes.txt`（UltraStar）、`lyrics.txt`、`algo.txt`（有＝v3）、比對測試時另有 `raw.bin`、`notes_v1/v2/v3/prev.txt`、`compare.txt`（複製到 `Android/data/<pkg>/files/learn_test/`）。清除本機音準線＝`notes.txt`→`notes_old.txt`。

**Firestore**（規則見 `firestore.rules`）
| 路徑 | 內容 / 權限摘要 |
|---|---|
| `users/{uid}` | email、name、lastLogin；本人寫、擁有者讀 |
| `roles/{uid}` | `role`: owner/admin；無文件＝一般使用者；擁有者只能從主控台建 |
| `songs/{songId}` | title、artist、updatedAt；songId＝「歌名\|歌手」MD5；一般使用者只能 get |
| `songs/{id}/versions/{uploaderUid}` | notes、lyrics、role、uploaderUid、durMs、algo；每上傳者一版 |
| `wishes/{songId}` | 許願（requesters、count、status） |
| `claims/{id}` | 認領防撞歌，擁有者/管理員 |
| `reports/{id}` | 問題回報 |

## 4. 演算法

### 即時音高（練唱）
YIN，44.1 kHz、窗 2048、hop 1024（~23 ms），門檻 0.15，信心 < 0.5 或 RMS < 0.01 視為無聲；評分容差 100 cents、可差八度。Python 原型以合成人聲（強二次諧波、雜訊、顫音）驗證 E2～A#5：無顫音誤差≈0，最差≈48 cents。
時間對齊：音框時間＝播放位置 − 分析窗延遲（23 ms）− 使用者延遲設定。

### 學旋律輸入
播放聲音 44.1 kHz → 降 4 倍 11025 Hz，每 10 ms 一格、窗 512，YIN fmin 80 / fmax 1000 Hz，有效範圍 MIDI 40～84。

### v2（`NoteGenerator.gateV2/generateV2`，舊歌與一般使用者的線）
嚴格門檻 CMND<0.2 進入、寬鬆 0.45 延續（音量≥近 3 秒峰值 3%、音差≤1 半音、前後雙向掃）→ 逐格八度修正（±0.3 s 中位數，差 12±1.5 半音移回）→ ≤0.2 s 同音補洞 → 0.11 s 滑動平均 → 7 點中值、半音量化、±0.75 遲滯 → 依逐字/逐行歌詞切音符 → cleanup（前後 4 s 加權中位數差 ≥9 半音：移八度或改不計分）。

### v3.1（`LearnV3`，錄歌模式正式用）
由外部 Python（numpy）原型 `pitch_algo.py` 移植：
- 每格保留 YIN 3 個候選週期，整首動態規劃找最平順路徑（少單格誤判、少八度跳）。
- 以附近 1.8 s 嚴格音高為參考，壓低「比附近低 ≥8 半音」的倍週期候選；偏離音域時要有對應八度候選才換，否則刪短離群點。
- 切音用動態規劃（音高平方誤差＋換音代價），再以前後 4 s 鄰音修八度；逐字歌詞同字同音不切碎，音符接到字頭字尾。
- 需要錄音時存的局部谷（`RawTrack.hasValleys`），舊錄音無法用 v3 重算，要重錄。
- 參數常數在 `LearnV3.kt` 開頭；調參請回到 Python 原型（見 DECISIONS）。

### 評分（`Scorer`）
音符分數＝命中框/音符框數；總分＝Σ(分數×長度×權重)/Σ(長度×權重)；饒舌音符有聲即命中；最後套分段曲線（0～60→0～80、60～100→80～100）。

### UltraStar 時間
時間＝GAP + beat×60000/(BPM×4)；輸出固定 BPM 1500（1 beat = 10 ms），音高 0 = C4 = MIDI 60。

## 5. 建置與發佈
`.github/workflows/build.yml`：push `main` 或 `workflow_dispatch`（可選 `dev`）→ JDK 17 → 單元測試 → assembleRelease → 建置證明（attestation）→ 有簽章 secrets 才發 Release（`karaoke-build-N` / `karaoke-dev-N` pre-release）。版本號＝run_number。

## 6. 相關專案
Windows 桌面版（C# .NET 8 WPF，只有練唱模式，讀同一個共享歌庫）放在維護者的私人 repo，不在本 repo。它翻寫了 Lrc、LyricsFetcher、ChineseConverter、YIN、Scorer、UltraStar，**改這些格式時要考慮桌面版相容**。
