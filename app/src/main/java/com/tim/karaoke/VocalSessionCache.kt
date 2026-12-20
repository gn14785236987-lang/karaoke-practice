package com.tim.karaoke

/** 只快取本次執行期間明確驗證的純人聲狀態；不寫入永久設定。 */
internal class VocalSessionCache<T> {
    private var confirmed: T? = null
    fun remember(token: T?) { confirmed = token }
    fun canReuse(token: T?, active: Boolean): Boolean = token != null && token == confirmed && active
    fun clear() { confirmed = null }
}
