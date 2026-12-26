# HANDOFF.md — 接手狀態

> **每次暫停開發前更新本檔。** 最後更新：2026-12-26（台灣時間），Claude：懸浮換詞選單＋逐字跳動放大，待維護者實測。

## 0a. 進行中：跟唱畫面配色跟隨封面
- 分支 `claude/project-thread-zi63w3`，**疊在 `claude/project-thread-7g4ui0`（PR #8）之上**，因為兩者都改跟唱畫面；先合併 PR #8 再合併這個。維護者實測 OK 才合併。
- 改動：`CoverArt.kt`、`CoverColors.kt`、`ImmersiveViews.kt`（新）、`CompanionActivity.kt`、`PitchView.kt`、`LyricListenerService.kt`（`playerNotificationArt`）、`CoverColorsTest.kt`、`PRIVACY.md`。設定 key（settings prefs）：`followCover`、`hlFollowCover`，皆預設 true。
- 未實測：酷狗實際由哪個來源給封面（設定頁與事件記錄會顯示來源）、畫面觀感。雲端已驗證：曲庫搜尋回傳封面網址、圖床 https 可下載（8 首熱門歌 8/8），取色結果合理；低彩度封面會被當黑白、主色用薄荷綠。PR #9。維護者看過 v0.1.37-dev（〈演員〉有抓到封面）後要求第二版，規格見 DECISIONS；第二版 v0.1.38-dev 維護者已在模擬器錄影回饋，第三版 v0.1.39-dev 已回饋；第四版（最小高度裁切、倒數填滿、歌名置中並轉繁）以下一個 dev 測試版交付。

## 0. 進行中：懸浮換詞選單、逐字跳動放大
- 分支 `claude/project-thread-7g4ui0`（從 main `06a9721` 開出），以 dev 測試版交付，**維護者實測 OK 並同意後才能合併 main**。
- 改動：`KaraokeTextView.kt`（新，取代 `KaraokeSpan.kt`）、`OverlayController.kt`（「換詞」選單）、`LyricListenerService.kt`（`findCandidates`／`useCandidate`，移除 `nextCandidate`）、`CompanionActivity.kt`、`FloatActivity.kt`、`Config.kt`（`word_pop`，0～3 預設 2）、`WordPopTest.kt`。
- 測試：單元測試通過。**畫面、觸控、流暢度、耗電皆未實測**（雲端無法算圖）。
- 實測重點：①懸浮窗點「換詞」→清單可捲動、點了立即換、✓ 標示、點歌詞或 ✕ 收起 ②逐字歌詞在懸浮／跟唱（整首與雙行模式）跳動，不被裁切、不與鄰字嚴重重疊 ③換行的長句 ④暫停時停住、拖進度正常。

## 1. 本次完成

### 酷狗歌單連結讀完整歌單
- 測試分支：`claude/project-thread-oqer71`，測試 commit `56a7dbb`，標籤 `karaoke-dev-30` 對應同一提交。
- 改動：`PlaylistImport.kt`（短網址轉址、collection id、歌單分頁、手機 UA、提示、上限 1000）、`CompanionActivity.kt`、`app/build.gradle.kts`、`PlaylistImportTest.kt`。
- 2026-12-20 維護者確認 v0.1.30-dev 實測通過，要求正式發布；測試 CI 成功。
- PR #2 已合併 main（`b031373`）；正式版 CI run #31 成功，正式標籤 `karaoke-build-31` 已核對，版本 v0.1.31。
- 手機分享 `gcid` 連結仍只讀前 10 首，完整歌單請用電腦版分享連結。解碼未做，需維護者允許才測。
- 接手 AI 未另行實機安裝正式 APK、未動模擬器。

### 跨 AI 交接文件
- 公開 repo PR #1 已合併（`c9c73f3`），保留 `[skip ci]`，確認沒有另外觸發 CI。
- GitHub 最新交接文件為唯一正式開發紀錄，與實際程式碼核對；聊天記憶不當作正式紀錄。
- 本次只處理 Android 公開 repo，私人 repo 未改動。

## 本次開發（2026-12-20）— 手機 UI、待辦②③

- 工作分支 `codex/mobile-ui-v31-preflight`，PR #6 已合併 main；正式版 v0.1.34 已發布。
- `65779b4`：② 舊自動學旋律說明改為可垂直捲動、勾選內容同區，開始/取消固定底部。
- `7fe5d1c`：③ 新增 VocalSessionCache 與單元測試；只在確認酷狗聲伴比例最左且伴唱已啟用後快取，同 MediaSession token 且畫面存在「关闭伴唱」才沿用；關閉服務、切換自動切人聲、session 改變、辨識失敗時重驗。保留無伴唱及付費跳過。若酷狗 UI 不暴露標記或比例資訊，可能每次重驗；待實機驗證首次/換歌/重啟。
- `2e5e038`：沉浸式練唱（預設開，可切經典）、深藍漸層與播放器提供封面、歌手獨立、薄荷綠播放器與音準圖、字級/時間對齊/收音快捷。既有音高算法、歌曲資料、設定保留；未加入無確認的升降調/混音/原唱伴奏控制。
- `70ad623`：小螢幕無音準線卡片捲動與收音權限提示修正，dev 專用舊自動學旋律入口。
- CI #32、#33 均成功（單元測試、APK、發佈）；測試版 `karaoke-dev-32`、`karaoke-dev-33`，最新 dev 程式 commit `70ad623`，run 50609259123。
- 維護者允許 BS 第 4 台測試版權限與實測，未碰其他模擬器或正式版。先安裝 v0.1.32-dev，實測酷狗歌名/歌手/逐字歌詞/進度、暫停、經典切換；維護者錄製〈心酸〉林宥嘉，看到音準線、進度跳轉 2:42 後逐字歌詞與音準顯示更新。使用內建更新覆蓋安裝 v0.1.33-dev，首頁版本已驗證，原歌曲音準線保留；收音關閉設定保留，未登入共享歌庫或上傳。維護者於新版確認舊模式說明可捲動、目前測試 OK（②）；AI 未單獨走完整說明視窗。
- UI 實際測試未取得封面圖（酷狗媒體資訊未顯示封面），本次僅看到漸層；未實測真人收音命中、無音準線卡片在 #33 的完整捲動。
- ③ 單元測試成功；維護者實測「歌單連結轉排隊錄歌」換歌仍會切人聲，未證實可省略面板操作。此快取只適用排隊、歌單轉排隊及願望排程，不適用舊自動學旋律/單首手動錄歌。維護者明確決定先保留現狀、不再修改，直接發布；①、④ 暫緩。
- 維護者要求減少例行測試確認：僅第 4 台測試版可自行進行一般更新及測試操作；其他模擬器、雲端資料不動；本次正式發布不另行操作裝置。

## 本次正式發布（2026-12-20）
- 維護者明確要求直接將 v0.1.33-dev 推公開版。核對 `karaoke-dev-33` 與 PR #6 head 只有文件差異，程式碼完全一致。
- PR #6 merge commit `51db3f0`；GitHub Actions run #34（50612110915）完成且成功，單元測試、簽章 APK、建置證明及 Release 發布均成功。標籤 `karaoke-build-34` 已核對指向該提交；正式版 v0.1.34，測試分支保留。
- 正式 APK 未另行在模擬器安裝實測。依流水號建置，dev33 → 正式34，而非重用 33。這次沒有改寫人聲流程。

## 2. Git 狀態
| 項目 | 值 |
|---|---|
| 正式分支 | `main`，最新正式程式提交 `51db3f0`（v0.1.34），其後僅本次交接文件更新 |
| 進行中分支 | `claude/project-thread-7g4ui0`（見 §0）；`codex/mobile-ui-v31-preflight`（PR #6 已合併） |
| 已合併/舊分支 | `claude/project-thread-oqer71`、`claude/project-thread-lkrv1k`、`claude/kugou-queue`、`claude/learn-v3`、`claude/v3-rerecord`、`claude/project-thread-h1itzp` |
| 未提交變更 | 本次無 |

## 3. 接手注意
1. **合併 main 會直接發正式版給所有使用者**。只合併維護者實測過的；純文件用 `[skip ci]`。
2. 模擬器在錄歌時不要去動（見 AGENTS.md §3）。
3. ② 已發布，③ 保守快取已發布但維護者先保留現狀、不再調整；①、④ 暫緩。
4. Windows 桌面版在維護者私人 repo，有自己的交接文件；改音準線/歌詞格式前要考慮相容。
