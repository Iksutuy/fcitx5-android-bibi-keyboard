/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

/**
 * 编辑页等待解锁期间的临时草稿（仅进程内存，不持久化、不进入 Intent/日志）。
 *
 * [PhraseEditActivity] 在保存前拉起 `PhraseUnlockActivity` 时把标题/内容暂存于此并立即清空
 * 输入框，避免 Activity 停止/后台时仍持有明文；解锁成功由编辑页取回，取消/离开/锁屏/销毁由
 * 解锁页与编辑页统一 [clear]。草稿只存在于内存，进程死亡即消失。
 *
 * @property title 已校验/trim 的标题。
 * @property content 已校验的原始内容。
 */
data class PhraseEditDraft(
    val title: String,
    val content: String,
) {
    /**
     * 返回不包含标题/内容的调试字符串，避免草稿进入日志或崩溃报告。
     *
     * @return 已脱敏描述。
     */
    override fun toString(): String = "PhraseEditDraft(title=<redacted>, content=<redacted>)"
}

/**
 * 编辑页解锁流程的进程内临时草稿持有器。
 *
 * 仅允许同一时刻一个草稿；全部操作在短临界区内完成，可从任意线程调用。安全边界：
 * 不落盘、不写日志、不放入 Intent、不通过 Binder 传输；解锁成功由编辑页 [take] 消费，
 * 取消/离开/锁屏/Activity 销毁必须调用 [clear] 释放明文引用。草稿最多保留 [MAX_AGE_MS]，
 * 超时后 [take] 返回 null 并清除，避免异常离开路径在后台长期保留明文。
 */
object PhraseEditDraftHolder {

    /** 草稿最长保留时间（毫秒）；与解锁会话/认证等待时限一致。 */
    const val MAX_AGE_MS: Long = 60_000L

    /** 保护草稿引用的短锁。 */
    private val lock = Any()

    /** 带时间戳的草稿记录。 */
    private data class Entry(val draft: PhraseEditDraft, val stashedAtMs: Long)

    /** 当前临时草稿记录；无草稿为 null。 */
    private var entry: Entry? = null

    /**
     * 暂存草稿（覆盖旧值），并将标题/内容保存在内存。
     *
     * @param title 已校验/trim 的标题。
     * @param content 已校验的原始内容。
     */
    fun stash(title: String, content: String) {
        synchronized(lock) {
            entry = Entry(PhraseEditDraft(title, content), nowMs())
        }
    }

    /**
     * 一次性取出并清空草稿（解锁成功后由编辑页调用）。
     *
     * @return 草稿；不存在、已过期或已被清理时返回 null。
     */
    fun take(): PhraseEditDraft? = synchronized(lock) {
        val current = entry
        entry = null
        if (current == null || isExpired(current, nowMs())) {
            null
        } else {
            current.draft
        }
    }

    /** 清空草稿引用（取消解锁、离开页面、屏幕关闭、Activity 销毁、保存完成时调用）。 */
    fun clear() {
        synchronized(lock) {
            entry = null
        }
    }

    /** 当前单调时间（毫秒）；使用 `System.nanoTime` 避免受系统时间调整影响。 */
    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    /**
     * 判断草稿是否超过 [MAX_AGE_MS]；异常负值按未过期处理。
     *
     * @param entry 草稿记录。
     * @param nowMs 当前单调毫秒。
     * @return 过期返回 true。
     */
    private fun isExpired(entry: Entry, nowMs: Long): Boolean =
        (nowMs - entry.stashedAtMs).coerceAtLeast(0L) > MAX_AGE_MS

    /**
     * 清空草稿；仅供测试隔离使用。
     *
     * 生产代码使用 [clear]。
     */
    internal fun clearForTest() {
        clear()
    }
}
