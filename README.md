# 練歌（Karaoke Practice）— Android

類似全民K歌的練歌 App：伴奏播放 + 即時音準線 + 評分，另有動態歌詞懸浮窗、自動學旋律與共享歌庫（Firebase）。

> **自行編譯前請看 [docs/SETUP.md](docs/SETUP.md)**：本 repo 不含任何 Firebase 設定檔與簽章金鑰，共享歌庫要連你自己建立的 Firebase 專案。

## 功能（v0.1）
| 功能 | 說明 |
|---|---|
| 歌曲庫 | 每首歌 = 伴奏 + 音準線 + 歌詞，存在 App 內部 |
| 伴奏 | 選手機檔案，或貼「下載連結」直接下載（伴奏之聲等網站提供的連結） |
| 音準線 | 匯入 UltraStar `.txt`；或用原唱 + 歌詞**自動產生（實驗）** |
| 歌詞 | 線上搜尋酷狗逐字 KRC / LRCLIB（沿用 LyricFloat），或匯入 LRC/KRC；簡轉繁 |
| 唱歌畫面 | 捲動音準條、即時人聲音高軌跡、逐字歌詞、每句 Perfect/Great/Good/Miss |
| 評分 | 逐音框比對，容許八度差、±1 半音；金色音符加倍；結束顯示總分、等級、每句分數、最佳紀錄 |
| 升降調 | ±6 半音，伴奏變調、音準線同步平移 |
| 延遲補償 | 可調 ms（藍牙耳機延遲大，要調高） |

## 共享歌庫（選用）
- Google 登入 + Firestore；角色存在 `roles/{uid}`（`owner`／`admin`，沒有文件＝一般使用者）。
- 擁有者／管理員可上傳音準線、處理願望清單與問題回報；一般使用者只能單首下載。
- 安全規則在 [`firestore.rules`](firestore.rules)。Firebase 的 Android API key 會被打包進 APK，本身不是機密，**資料安全完全靠這份規則**。

## 架構
```
app/src/main/java/com/tim/karaoke/
  Pitch.kt          YIN 音高偵測、MIDI 換算、八度折疊
  UltraStar.kt      UltraStar TXT 讀寫（Note / Phrase / SongData）
  Scorer.kt         評分引擎
  NoteGenerator.kt  從原唱音高軌跡 + 歌詞時間產生音符（實驗）
  AudioDecoder.kt   MediaCodec 解碼成單聲道 ~11 kHz
  Lrc.kt            LRC / KRC 解析（沿用 LyricFloat）
  LyricsFetcher.kt  酷狗 / LRCLIB 歌詞搜尋（沿用 LyricFloat）
  ChineseConverter  OpenCC 簡繁轉換（沿用 LyricFloat）
  SongStore.kt      歌曲資料夾、匯入、下載
  PitchView.kt      音準條畫面
  MainActivity / ImportActivity / SingActivity
app/src/test/       JVM 單元測試（音高偵測、評分、檔案解析、音符產生）
```

## 關鍵設計與參數
- **音高偵測**：YIN，44.1 kHz、窗 2048、hop 1024（約 23 ms 一筆），門檻 0.15，信心 < 0.5 或 RMS < 0.01 視為無聲。
  Python 原型以合成人聲（含強二次諧波、雜訊、顫音）驗證 E2~A#5：無顫音誤差 ≈ 0，顫音/低音高雜訊下最差 ≈ 48 cents（評分容差 100 cents）。
- **時間對齊**：音框時間 = 播放位置 − 分析窗延遲(23 ms) − 使用者延遲設定。
- **UltraStar**：時間 = GAP + beat × 60000 / (BPM × 4)；音高 0 = C4 = MIDI 60。輸出固定 BPM 1500（1 beat = 10 ms）。

## 可用資源
- UltraStar 格式規格：https://usdx.eu/format
- 開源 K 歌遊戲（同格式）：UltraStar Deluxe、Performous、Vocaluxe
- **UltraSinger**（https://github.com/rakuri255/UltraSinger）：電腦上從原曲自動產生 UltraStar 檔（人聲分離 + AI 音高 + 對時）。要準確音準線建議用它，再匯入 App
- TarsosDSP（Java 音訊處理，含 YIN/MPM）：本專案自寫 YIN，未引用
- 全民K歌的 `.note`（曲譜）/ `.qrc`（逐字歌詞）為私有格式，不支援
- 伴奏：伴奏之聲（51sing.tw，官方提供下載連結匯入）。伴奏版權屬原權利人，僅供個人練唱

## 路線圖
- [x] v0.1 核心：匯入、音準線、即時評分、升降調、延遲補償
- [ ] 延遲自動校正（播放節拍聲、量測麥克風收到的時間差）
- [ ] 錄音 + 人聲/伴奏混音匯出、回放
- [ ] 原唱/伴奏切換（有原唱檔時）
- [ ] 音準線編輯（拖曳修正自動產生的音符）
- [ ] 人聲分離提升自動產生準確度（原唱 − 伴奏 相位抵消，僅同一母帶有效；或裝置端 AI 模型）
- [ ] 重唱單句、AB 段落循環練習

## 授權與聲明
- 程式碼授權：**GPL-3.0**（見 [`LICENSE`](LICENSE)）。修改後再散布（含發布 APK）必須以同樣授權公開原始碼。
- `app/src/main/assets/opencc/` 來自 [OpenCC](https://github.com/BYVoid/OpenCC)（Apache-2.0）。
- 歌詞、伴奏、音樂的版權屬原權利人。本專案不提供任何歌曲內容，線上歌詞搜尋與播放器偵測僅供個人練唱使用。
- 本專案與酷狗音樂、全民K歌等任何服務無關。
