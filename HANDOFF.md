# HANDOFF.md — 接手狀態

> **每次暫停開發前更新本檔。** 最後更新：2026-12-20 16:50（台灣時間），酷狗歌單連結任務合併後更新。

## 1. 目前正在執行的任務
- 無。

### 最近結束
- A. 酷狗歌單連結讀完整歌單：`claude/project-thread-oqer71` 已由維護者 squash 合併 main（`b031373`），正式版 v0.1.31（`karaoke-build-31`）。手機 `gcid` 連結解碼仍未做（需維護者允許才測），見 `PROGRESS.md` 待辦。
- B. 跨 AI 交接文件：PR #1 已合併（`c9c73f3`）。

## 2. Git 狀態
| 項目 | 值 |
|---|---|
| 正式分支 | `main`，最新 `b031373`（v0.1.31 酷狗歌單連結支援完整匯入） |
| 進行中分支 | 無 |
| 已合併/舊分支 | `claude/kugou-queue`、`claude/learn-v3`、`claude/v3-rerecord`、`claude/project-thread-h1itzp`、`claude/project-thread-oqer71`、`claude/project-thread-lkrv1k`（內容都已在 main） |
| 未提交變更 | 無（雲端容器每次重新 clone，未 push 的東西會消失） |

## 3. 接手注意
1. **合併 main 會直接發正式版給所有使用者**。只合併維護者實測過的；純文件用 `[skip ci]`。
2. 發正式版後請更新：`PROGRESS.md`（正式版號、已完成/待辦）、`DECISIONS.md`（若有新發現）、本檔。
3. 模擬器在錄歌時不要去動（見 AGENTS.md §3）。
4. 維護者 12/19 交代的三項修改與「開設定停錄」問題還沒做，見 `PROGRESS.md` 待辦。
5. Windows 桌面版在維護者私人 repo，有自己的交接文件；改音準線/歌詞格式前要考慮相容。
