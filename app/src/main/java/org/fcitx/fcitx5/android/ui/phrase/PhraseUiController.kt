/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError

/**
 * 触发常用语 UI 的来源，用于 Activity 返回后恢复面板与错误提示。
 *
 * 只是流程标记，不包含任何用户数据；新增来源时需同步检查恢复逻辑。
 */
enum class PhraseActivitySource {
    /** 从常用语面板（IME 内 `PhraseWindow`）启动。 */
    PANEL,

    /** 从管理页启动。 */
    MANAGE,

    /** 从搜索页启动。 */
    SEARCH,

    /** 解锁页自身的来源兜底。 */
    UNLOCK,
}

/**
 * 待恢复的常用语面板状态。
 *
 * 只包含分组 id 与来源，绝不携带标题、内容、密文或密钥；Activity 在 `finish()` 前写入，
 * IME/面板在下次挂载时一次性消费。Task 5 会在此基础上绑定宿主输入目标。
 *
 * @property groupId 返回后应选中的分组 id；未知/无选中时为 null。
 * @property source 启动该流程的来源。
 */
data class PhraseRestoreRequest(
    val groupId: Long?,
    val source: PhraseActivitySource,
)

/**
 * 选中的条目引用（搜索结果/条目操作）。
 *
 * 不包含明文：Task 5 的 `PendingPhraseFill`/控制器根据 `entryId` + `groupId` 在已解锁
 * 会话中读取正文并完成目标校验。
 *
 * @property entryId 条目主键。
 * @property groupId 条目所属分组主键。
 */
data class PhraseEntryRef(
    val entryId: Long,
    val groupId: Long,
)

/**
 * 解锁失败记录，供面板展示本地化错误文案。
 *
 * @property groupId 目标分组 id。
 * @property error 稳定错误码（不含用户输入/异常 message）。
 * @property message 可选的界面级消息（例如设备锁屏）；为空时由错误码映射。
 */
data class PhraseUnlockError(
    val groupId: Long,
    val error: PhraseVaultError,
    val message: PhraseUnlockMessage? = null,
)

/**
 * 常用语 Activity 与 IME/面板之间的进程内结果总线。
 *
 * 背景：Fcitx IME 是 Service，不能依赖 `startActivityForResult` 接收结果；`PhraseUnlockActivity`、
 * `PhraseEditActivity`、`PhraseSearchActivity`、`PhraseManageActivity` 与 IME 必须同进程
 * （当前 Manifest 未给 IME 单独进程；若未来拆分进程必须改用其他 IPC，不得静默失效）。
 * Activity 在 `finish()` 前写入待恢复分组、选中条目或解锁错误，IME/面板在恢复时消费。
 *
 * 安全边界：本对象只保存 id、来源枚举与错误码，不保存标题、内容、密码、密文、密钥、
 * pending handle 或查询词；`setResult` 只用于同一 Activity 栈内部，不作为 IME 的唯一结果通道。
 * 所有读写都在短临界区内完成，可从任意线程调用。
 */
object PhraseUiController {

    /** 保护全部进程内状态的短锁；不在临界区内执行 IO 或回调。 */
    private val lock = Any()

    /** 最近选中的分组 id，供搜索默认当前组与面板恢复使用。 */
    private var selectedGroupId: Long? = null

    /** 待恢复的面板请求（一次性）。 */
    private var pendingRestore: PhraseRestoreRequest? = null

    /** 待消费的选中条目引用（一次性）。 */
    private var pendingSelection: PhraseEntryRef? = null

    /** 待展示的解锁错误（一次性）。 */
    private var pendingUnlockError: PhraseUnlockError? = null

    /** IME 内新增浮层“去解锁”请求：面板重新挂载后自动进入该锁定加密组的内联解锁（一次性）。 */
    private var pendingAddUnlockGroupId: Long? = null

    /**
     * 正在运行的常用语 Activity 流程计数。
     *
     * 用途：`PhraseWindow` 启动 Activity 后会被 IME detach；Task 3 的 onDetached 会锁定加密会话。
     * 若旧窗口在 Activity 进行中/解锁成功后 detach，直接 lockAll 会把刚建立的会话清掉或取消
     * pending handle。因此 Activity 在 onCreate/onDestroy 增减计数，面板 detach 时若计数 > 0
     * 或仍有待恢复请求（[peekRestore] 非空），旧窗口跳过锁定，由返回后的面板/ Task 5 会话控制器
     * 负责后续生命周期。
     */
    private var activityFlowDepth: Int = 0

    /**
     * 正在运行的 IME 内新增常用语浮层流程计数。
     *
     * 用途：浮层需要切回 Fcitx 键盘窗口并保持键盘可见，旧 `PhraseWindow` 会在这一刻 detach；
     * 若其按正常面板关闭立即 `lockAll()` 会把刚解锁的加密会话清掉。因此浮层打开时增减计数，
     * 面板 detach 时若计数 > 0 跳过关闭锁定，浮层关闭/取消/锁定/生命周期清理时成对结束。
     * 只保护面板 detach 路径，不阻止锁屏/熄屏/切应用/键盘隐藏等会话锁定事件。
     */
    private var addOverlayFlowDepth: Int = 0

    /**
     * 记录当前选中分组。
     *
     * @param groupId 分组 id；调用方保证其存在。
     */
    fun selectGroup(groupId: Long) {
        synchronized(lock) {
            selectedGroupId = groupId
        }
    }

    /**
     * 读取最近选中的分组 id。
     *
     * @return 分组 id；尚未选择时为 null。
     */
    fun selectedGroupId(): Long? = synchronized(lock) { selectedGroupId }

    /**
     * 写入待恢复的面板请求；后写入覆盖先写入。
     *
     * @param groupId 返回后应选中的分组 id；可为 null。
     * @param source 启动来源。
     */
    fun requestRestore(groupId: Long?, source: PhraseActivitySource) {
        synchronized(lock) {
            pendingRestore = PhraseRestoreRequest(groupId, source)
        }
    }

    /**
     * 读取但不清除待恢复请求。
     *
     * @return 当前待恢复请求；没有时为 null。
     */
    fun peekRestore(): PhraseRestoreRequest? = synchronized(lock) { pendingRestore }

    /**
     * 一次性消费待恢复请求（面板挂载/IME 恢复时调用）。
     *
     * @return 待恢复请求；消费后清空。
     */
    fun consumeRestore(): PhraseRestoreRequest? = synchronized(lock) {
        val request = pendingRestore
        pendingRestore = null
        request
    }

    /**
     * 丢弃待恢复请求。
     *
     * Task 5 的会话控制器在输入会话切换/锁屏/超时/目标失效时调用；Task 4 中保留供 Task 5 接入。
     */
    fun clearRestore() {
        synchronized(lock) {
            pendingRestore = null
        }
    }

    /**
     * 记录用户选中的条目引用（搜索页点击结果时调用）；不含明文。
     *
     * @param entryId 条目主键。
     * @param groupId 条目所属分组主键。
     */
    fun offerSelection(entryId: Long, groupId: Long) {
        synchronized(lock) {
            pendingSelection = PhraseEntryRef(entryId, groupId)
        }
    }

    /**
     * 读取但不清除选中条目引用。
     *
     * Task 5 的目标校验/诊断路径使用（Task 4 仅写入）；不会返回明文。
     *
     * @return 选中条目引用；没有时为 null。
     */
    fun peekSelection(): PhraseEntryRef? = synchronized(lock) { pendingSelection }

    /**
     * 一次性消费选中条目引用（Task 5 结合解锁会话读取正文并做目标绑定）。
     *
     * @return 选中条目引用；消费后清空。
     */
    fun consumeSelection(): PhraseEntryRef? = synchronized(lock) {
        val selection = pendingSelection
        pendingSelection = null
        selection
    }

    /**
     * 丢弃选中条目引用（目标失效/取消/锁屏时调用）。
     *
     * Task 5 的会话控制器使用；Task 4 中保留供 Task 5 接入。
     */
    fun clearSelection() {
        synchronized(lock) {
            pendingSelection = null
        }
    }

    /**
     * 记录解锁失败（只含分组 id 与错误码），供面板展示。
     *
     * @param groupId 目标分组 id。
     * @param error 稳定错误码。
     * @param message 可选的界面级消息（例如设备锁屏）；为空时由错误码映射。
     */
    fun reportUnlockError(
        groupId: Long,
        error: PhraseVaultError,
        message: PhraseUnlockMessage? = null,
    ) {
        synchronized(lock) {
            pendingUnlockError = PhraseUnlockError(groupId, error, message)
        }
    }

    /**
     * 一次性消费解锁失败记录。
     *
     * @return 解锁失败记录；消费后清空。
     */
    fun consumeUnlockError(): PhraseUnlockError? = synchronized(lock) {
        val error = pendingUnlockError
        pendingUnlockError = null
        error
    }

    /** 丢弃解锁失败记录（例如重试成功或用户已处理）。 */
    fun clearUnlockError() {
        synchronized(lock) {
            pendingUnlockError = null
        }
    }

    /**
     * 记录 IME 内新增浮层“去解锁”请求；面板重新挂载并加载分组后一次性消费。
     *
     * 只保存分组 id，不携带草稿/明文；调用方为浮层关闭前选中的加密分组。
     *
     * @param groupId 待解锁的加密分组 id。
     */
    fun requestPhraseAddUnlock(groupId: Long) {
        synchronized(lock) {
            pendingAddUnlockGroupId = groupId
        }
    }

    /**
     * 一次性消费新增浮层“去解锁”请求。
     *
     * @return 待解锁分组 id；没有请求时为 null。
     */
    fun consumePhraseAddUnlock(): Long? = synchronized(lock) {
        val id = pendingAddUnlockGroupId
        pendingAddUnlockGroupId = null
        id
    }

    /**
     * 清除尚未消费的新增浮层“去解锁”请求（生命周期清理/测试隔离）。
     */
    fun clearPhraseAddUnlock() {
        synchronized(lock) {
            pendingAddUnlockGroupId = null
        }
    }

    /**
     * 标记一个常用语 Activity 流程开始（Activity.onCreate 调用）。
     *
     * 仅用于保护旧 `PhraseWindow` 的 detach 不在解锁流程中锁定会话；不会获取或保存任何密钥。
     */
    fun beginActivityFlow() {
        synchronized(lock) {
            activityFlowDepth += 1
        }
    }

    /**
     * 标记一个常用语 Activity 流程结束（Activity.onDestroy 调用）；与 [beginActivityFlow] 成对。
     *
     * 计数不会小于 0；重复结束或未开始结束会被忽略，避免异常生命周期把计数减成负数。
     */
    fun endActivityFlow() {
        synchronized(lock) {
            if (activityFlowDepth > 0) activityFlowDepth -= 1
        }
    }

    /**
     * 是否有常用语 Activity 流程正在进行。
     *
     * @return 计数 > 0 返回 true；供 `PhraseWindow.onDetached` 决定是否跳过锁定。
     */
    fun isActivityFlowActive(): Boolean = synchronized(lock) { activityFlowDepth > 0 }

    /**
     * 标记一个 IME 内新增常用语浮层流程开始（打开浮层、切回键盘窗口前调用）。
     *
     * 仅用于保护旧 `PhraseWindow` 的 detach 不在切回键盘时锁定会话；不获取/保存任何密钥。
     */
    fun beginPhraseAddOverlayFlow() {
        synchronized(lock) {
            addOverlayFlowDepth += 1
        }
    }

    /**
     * 标记一个 IME 内新增常用语浮层流程结束；与 [beginPhraseAddOverlayFlow] 成对。
     *
     * 计数不会小于 0；重复结束或未开始结束会被忽略。
     */
    fun endPhraseAddOverlayFlow() {
        synchronized(lock) {
            if (addOverlayFlowDepth > 0) addOverlayFlowDepth -= 1
        }
    }

    /**
     * 是否有 IME 内新增常用语浮层流程正在进行。
     *
     * @return 计数 > 0 返回 true；供 `PhraseWindow.onDetached` 决定是否跳过关闭锁定。
     */
    fun isPhraseAddOverlayFlowActive(): Boolean = synchronized(lock) { addOverlayFlowDepth > 0 }

    /**
     * 清空全部进程内状态；仅供测试隔离使用。
     *
     * 生产代码不得调用（否则会丢弃 Activity 返回结果）。
     */
    internal fun clearForTest() {
        synchronized(lock) {
            selectedGroupId = null
            pendingRestore = null
            pendingSelection = null
            pendingUnlockError = null
            pendingAddUnlockGroupId = null
            activityFlowDepth = 0
            addOverlayFlowDepth = 0
        }
    }
}
