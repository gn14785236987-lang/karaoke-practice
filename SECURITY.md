# 安全性政策

## 回報漏洞

發現安全問題時，請**不要**開公開的 Issue。請使用 GitHub 的私下回報：
本 repo →「Security」分頁 →「Report a vulnerability」。

請盡量附上：影響的版本（App 首頁左上的 v0.1.N）、重現步驟、可能的影響。這是個人維護的專案，會盡力回覆，但無法保證回應時間。

## 支援的版本

只支援 [Releases](https://github.com/gn14785236987-lang/karaoke-practice/releases) 上最新的版本。

## 驗證你下載的 APK

每個 Release 的 APK 都由 GitHub Actions 從本 repo 的原始碼自動編譯，並附上 GitHub 的建置證明（artifact attestation）。
安裝 [GitHub CLI](https://cli.github.com) 後，可以驗證 APK 確實是這個 repo 的 workflow 編出來的：

```bash
gh attestation verify Karaoke-v0.1.N.apk -R gn14785236987-lang/karaoke-practice
```

驗證成功會顯示對應的 commit 與 workflow。驗證失敗代表檔案不是從這裡編譯的，請不要安裝。

## 權限說明

| 權限 | 用途 |
|---|---|
| 通知存取權 | 讀取正在播放的歌曲與進度（只讀媒體播放資訊） |
| 顯示在其他應用程式上層 | 懸浮歌詞 |
| 麥克風 | 練唱時即時分析音高（不錄音、不上傳） |
| 錄製畫面／播放中的聲音 | 「自己學這首」時分析旋律；每次都會跳出系統同意畫面 |
| 前景服務（麥克風、媒體投影） | 讓上面兩項在背景持續運作 |
| 安裝 App | App 內更新：下載新版 APK 後交給系統安裝程式，需你按確認；Android 會檢查簽章，簽章不同的 APK 無法覆蓋安裝 |
| 忽略電池最佳化 | 避免懸浮歌詞在背景被系統關掉（可不允許） |

資料處理方式見 [PRIVACY.md](PRIVACY.md)。
