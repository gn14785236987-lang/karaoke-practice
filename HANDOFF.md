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

## 2. Git 狀態
| 項目 | 值 |
|---|---|
| 正式分支 | `main`，最新正式程式提交 `b031373`（v0.1.31），其後僅本次交接文件更新 |
| 進行中分支 | 無本次未完成程式分支；其他對話需另行核對 |
| 已合併/舊分支 | `claude/project-thread-oqer71`、`claude/project-thread-lkrv1k`、`claude/kugou-queue`、`claude/learn-v3`、`claude/v3-rerecord`、`claude/project-thread-h1itzp` |
| 未提交變更 | 本次無 |

## 3. 接手注意
1. **合併 main 會直接發正式版給所有使用者**。只合併維護者實測過的；純文件用 `[skip ci]`。
2. 模擬器在錄歌時不要去動（見 AGENTS.md §3）。
3. 維護者 12/19 交代的三項修改與「開設定停錄」問題還沒做，見 `PROGRESS.md` 待辦。
4. Windows 桌面版在維護者私人 repo，有自己的交接文件；改音準線/歌詞格式前要考慮相容。
