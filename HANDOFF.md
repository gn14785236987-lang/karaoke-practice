# HANDOFF.md — 接手狀態

> **每次暫停開發前更新本檔。** 最後更新：2026-12-20（台灣時間），ChatGPT 接手發布正式版。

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

## 下一批開發範圍（2026-12-20 維護者確認）
- 只處理兩項既有待辦：② 自動學旋律說明過長、下方內容看不到；③ 酷狗未重開時記住人聲設定，僅首次確認切人聲，重新啟動後再確認。
- ① 舊自動學旋律模擬器分工及 ④ 開設定畫面造成停錄，暫緩，不納入本次修改。
- 維護者希望與另一對話的手機版 UI 優化協調整合在同一測試版。需與該對話確認分支及實際需求，避免重複修改；本次尚未改程式。

## 前置準備（2026-12-20）
- 維護者要求待錄歌結束才執行開發／測試；目前只讀程式、準備分支與交接文件，不操作模擬器、不觸發 CI、不發版。
- 本次工作分支：`codex/mobile-ui-v31-preflight`（從 main 的 74c8eda 建立）。其他對話的 scope 分支有分歧，勿直接在其上開發。
- ② `CompanionActivity.autoLearnDialog()`：目前 setMessage 與 setView 分開；規劃改成可捲動的單一內容區，完整保留說明及勾選項，「開始／取消」固定可操作。
- ③ `CompanionActivity.callKugou()`、`KugouAccessService.ensureSingAlong()`：目標是在同一次酷狗執行期間，第一次成功確認純人聲後不再反覆拉滑桿；酷狗重啟、狀態不明或確認失敗時重新確認。播放工作階段變動只作為候選訊號，需實測確認可否可靠辨認重啟；不可把每首歌的切換誤認為重啟。保留無伴唱／付費跳過及事件記錄，未確認前不得標記已驗證。
- 手機跟唱 UI：先確認沉浸式設計（音準條、逐字歌詞、播放控制、背景、工具列），沿用 MediaSession、PitchView、既有歌詞和評分，保留經典模式的構想；原唱／伴奏、升降調、混音與其他新功能未確認不直接納入。
- 待維護者通知錄歌結束後，確認第 4 台模擬器可用，再開始實作與實測。②、③及 UI 一起進同一 dev 測試版，維護者確認後才可合併 main。
- 目前前置分析完成，沒有程式變更；未實測。

## 2. Git 狀態
| 項目 | 值 |
|---|---|
| 正式分支 | `main`，最新正式程式提交 `b031373`（v0.1.31），其後僅本次交接文件更新 |
| 進行中分支 | `codex/mobile-ui-v31-preflight`（僅前置交接文件） |
| 已合併/舊分支 | `claude/project-thread-oqer71`、`claude/project-thread-lkrv1k`、`claude/kugou-queue`、`claude/learn-v3`、`claude/v3-rerecord`、`claude/project-thread-h1itzp` |
| 未提交變更 | 本次無 |

## 3. 接手注意
1. **合併 main 會直接發正式版給所有使用者**。只合併維護者實測過的；純文件用 `[skip ci]`。
2. 模擬器在錄歌時不要去動（見 AGENTS.md §3）。
3. 依上方下一批範圍及 `PROGRESS.md` 待辦，只做 ②、③；①、④暫緩。
4. Windows 桌面版在維護者私人 repo，有自己的交接文件；改音準線/歌詞格式前要考慮相容。
