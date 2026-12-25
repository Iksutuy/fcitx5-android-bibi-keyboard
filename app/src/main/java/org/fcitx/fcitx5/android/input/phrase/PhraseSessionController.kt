/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 触发常用语加密会话锁定的原因。
 *
 * 用于日志外的诊断、`PhraseWindow` 清理界面明文与测试断言；不包含任何用户数据。
 */
enum class PhraseLockReason {
    /** 常用语面板正常关闭（无内部 Activity 流程）。 */
    PANEL_CLOSED,

    /** 键盘/IME 窗口隐藏。 */
    KEYBOARD_HIDDEN,

    /** 屏幕关闭（`ACTION_SCREEN_OFF`）。 */
    SCREEN_OFF,

    /** 设备进入锁屏（例如 Keyguard 检测）。 */
    DEVICE_LOCKED,

    /** 应用进入后台（本应用所有 Activity 停止且未 finish）。 */
    APP_BACKGROUNDED,

    /** 输入焦点丢失（`onFinishInput`）。 */
    FOCUS_LOST,

    /** 输入连接解绑（IME 切换/客户端解绑）。 */
    INPUT_UNBOUND,

    /** 加密会话无操作超时。 */
    TIMEOUT,

    /** Activity 返回后目标应用/字段与启动前不一致。 */
    ACTIVITY_TARGET_MISMATCH,

    /** 输入会话切换到另一个宿主应用。 */
    APP_SWITCHED,

    /** 用户显式请求锁定。 */
    USER_LOCK_REQUESTED,

    /** IME 服务销毁。 */
    SERVICE_DESTROYED,
}

/**
 * 会话控制器需要的加密仓库最小接口（生产由 `PhraseVaultManager` 适配，测试用 fake）。
 *
 * 只暴露锁定时需要的操作，避免控制器直接持有 DEK/Cipher/明文。实现必须线程安全；[lockAll]
 * 需清空所有 pending 解锁上下文与会话 DEK 并递增锁定纪元。
 */
interface PhraseVaultSession {
    /** 立即锁定全部加密分组并清空 pending 解锁上下文。 */
    fun lockAll()

    /** 清理已过期的解锁会话与 pending 解锁上下文。 */
    fun sweepExpired()

    /** 刷新指定加密分组的会话活动时间（用户交互续期）。 */
    fun touch(groupId: Long)

    /** 查询指定加密分组剩余 TTL（毫秒）；0 表示锁定/过期。 */
    fun remainingTtlMs(groupId: Long): Long
}

/**
 * 会话控制器与 Task 4 `PhraseUiController` 之间的最小钩子。
 *
 * 生产实现委托给 `PhraseUiController`（Activity 流程计数、待恢复请求、选择/恢复清理）；测试
 * 使用 fake，以保持控制器纯 JVM 可测且不依赖进程级隐式状态。
 */
interface PhraseUiStateHooks {
    /** 是否有常用语 Activity 流程正在进行（`PhraseUiController.isActivityFlowActive`）。 */
    fun isActivityFlowActive(): Boolean

    /** 是否仍有待恢复请求（`PhraseUiController.peekRestore() != null`）。 */
    fun isRestorePending(): Boolean

    /** 清空待消费的搜索选中条目引用。 */
    fun clearSelection()

    /** 清空待恢复面板请求。 */
    fun clearRestore()
}

/**
 * 常用语填充目标绑定、Activity 恢复协调与加密会话生命周期控制器。
 *
 * 职责：
 * - 绑定额外一次填充请求（[offerFill] / [offerRestoredSelection]），消费时验证目标（[takeForCommit]）；
 * - Activity 启动前记录原宿主输入目标（[onInternalActivityLaunched]），返回时校验目标一致
 *   （[onInputSessionStarted]/[shouldRestorePhraseWindow]），不一致则清空并锁定；
 * - 汇总键盘隐藏、屏幕关闭、设备锁定、应用后台、焦点丢失、输入解绑、IME 服务销毁、面板关闭、
 *   超时等事件并调用 `lockAll`，同时清理 pending、恢复/选择与界面明文；
 * - 内部常用语 Activity 流程/待恢复请求期间跳过“预期”的键盘隐藏与焦点丢失事件，避免启动解锁/
 *   编辑/搜索 Activity 时误锁刚建立的会话或取消 pending handle；后台/切应用/锁屏仍无条件锁定；
 * - 维护当前可见的加密分组集合，定时 tick 时调用 `sweepExpired` 并检测过期会话；用户访问条目时
 *   `touch` 续期。
 *
 * 线程/锁：内部状态由 [stateLock] 保护；[pendingFill] 自带锁；[vault] 实现须线程安全。生产环境
 * 所有事件与提交调用都在 IME 主线程执行；锁监听器在触发锁定的线程回调，必须快速且不得反向
 * 调用本控制器。不保存任何明文、标题、内容、密文或密钥。
 *
 * @param clock 单调毫秒时钟（测试可注入）。
 * @param pendingFill 一次性填充请求存储。
 * @param vault 加密仓库最小接口（锁定/超时/touch）。
 * @param currentTarget 读取当前活跃输入目标（由 IME 服务根据 `InputSessionTracker` 与当前
 * `InputConnection` 构造）。
 * @param uiState Task 4 结果总线钩子（Activity 流程/恢复请求/清理）。
 */
class PhraseSessionController(
    private val clock: () -> Long,
    private val pendingFill: PendingPhraseFill,
    private val vault: PhraseVaultSession,
    private val currentTarget: () -> PhraseTarget?,
    private val uiState: PhraseUiStateHooks,
) {
    /** 保护本类状态字段的短锁；不在持锁期间调用 vault/UI/监听器。 */
    private val stateLock = Any()

    /** 启动内部 Activity 前记录的宿主输入目标；返回后用于恢复校验。 */
    private var pendingHostTarget: PhraseTarget? = null

    /** 最近一次外部宿主应用包名；用于识别应用切换。 */
    private var lastExternalPackage: String? = null

    /** 当前已知处于解锁/查看状态的加密分组；用于超时 tick 检测。 */
    private val trackedEncryptedGroups = mutableSetOf<Long>()

    /** 界面锁监听器（例如 `PhraseWindow`）；锁定时清理已展示明文。 */
    private val lockListeners = mutableMapOf<Any, (PhraseLockReason) -> Unit>()

    // ---- 填充请求 ----

    /**
     * 为当前输入目标登记一次性填充请求（直接点击面板条目时使用）。
     *
     * 当前无目标或目标不可填充（本应用/空包名/null 类型）时清空 old pending 并返回 null。
     *
     * @param kind 内容敏感类别。
     * @return 新请求；不可登记时返回 null。
     */
    fun offerFill(kind: PhraseFillKind): PhraseFillRequest? {
        val target = currentTarget()
        if (target == null || !target.isFillable) {
            pendingFill.clear()
            return null
        }
        return pendingFill.offer(target, kind)
    }

    /**
     * 为搜索/管理 Activity 返回时选中的条目登记填充请求。
     *
     * 请求绑定到启动 Activity 前记录的原始宿主目标（而非返回后可能已重建的当前连接），以便正确
     * 判定 secret 的强目标/待确认状态；绑定成功后清除待恢复目标（请求自身已持有）。
     *
     * @param kind 内容敏感类别。
     * @return 新请求；没有启动前宿主目标或目标不可填充时返回 null。
     */
    fun offerRestoredSelection(kind: PhraseFillKind): PhraseFillRequest? {
        val target = synchronized(stateLock) {
            val captured = pendingHostTarget
            pendingHostTarget = null
            captured
        } ?: return null
        if (!target.isFillable) return null
        return pendingFill.offer(target, kind)
    }

    /**
     * 对请求做只读目标校验（不消费）。
     *
     * @param request 待校验请求。
     * @return 校验结论；`CONFIRMATION_REQUIRED` 时 UI 应展示目标应用与条目标题让用户显式确认。
     */
    fun evaluate(request: PhraseFillRequest): PhraseTargetVerdict =
        PhraseTargetVerifier.verify(request, currentTarget(), clock())

    /**
     * 校验并消费一次性请求（提交入口调用）。
     *
     * @param handle 请求 handle。
     * @param confirmed 用户是否已显式确认目标（仅对 weak secret 生效）。
     * @return 消费结果；仅 `Accepted` 允许提交明文。
     */
    fun takeForCommit(handle: String, confirmed: Boolean = false): PhraseFillTakeResult =
        pendingFill.takeForCommit(handle, currentTarget(), confirmed, clock())

    /** 清空当前 pending 填充请求（取消失败/锁定/替换）。 */
    fun clearPendingFill() {
        pendingFill.clear()
    }

    /**
     * 读取当前 pending 请求（诊断/测试用，不消费、不含明文）。
     *
     * @return 当前未过期请求；没有时为 null。
     */
    fun peekPendingFill(): PhraseFillRequest? = pendingFill.peek()

    // ---- 内部 Activity 流程与恢复 ----

    /**
     * 在启动常用语内部 Activity（解锁/编辑/搜索/管理）前调用：记录原宿主目标并清除旧 pending。
     *
     * 启动前清 pending 确保旧目标不能跨 Activity 自动提交；原宿主目标保留用于返回校验与搜索
     * 结果绑定。当前目标是本应用/无连接/不可填充时记录为 null（返回后不会恢复面板）。
     */
    fun onInternalActivityLaunched() {
        val target = currentTarget()
        synchronized(stateLock) {
            pendingHostTarget = target?.takeIf { it.isFillable }
        }
        pendingFill.clear()
    }

    /**
     * 面板已完成 Activity 返回恢复（消费 restore 且无未决搜索结果/对话框）。
     *
     * 清空原宿主目标；不影响已绑定到 [PhraseFillRequest] 的待确认请求。
     */
    fun onRestoreCompleted() {
        synchronized(stateLock) {
            pendingHostTarget = null
        }
    }

    /**
     * 判断 `InputView.startInput()` 是否应优先恢复 `PhraseWindow` 而非回到键盘。
     *
     * 条件：确有 Task 4 待恢复请求、存在启动前记录的宿主目标、当前输入目标可填充且包名+字段
     * 指纹与原目标一致。恢复面板本身不消费 secret，因此不要求此刻已有活跃连接（宿主输入连接
     * 可能短暂为空）；真正提交时由 [PhraseTargetVerifier] 要求活跃连接/强目标，否则拒绝并清
     * pending。任何条件不满足都返回 false（保持安全，不恢复/不消费）。
     *
     * @return 可以恢复常用语面板返回 true。
     */
    fun shouldRestorePhraseWindow(): Boolean {
        if (!uiState.isRestorePending()) return false
        val pending = synchronized(stateLock) { pendingHostTarget } ?: return false
        val current = currentTarget() ?: return false
        if (!current.isFillable) return false
        return PhraseTargetVerifier.isSameHostField(pending, current)
    }

    // ---- 输入会话 ----

    /**
     * 输入会话开始/变化（`onStartInput`/字段/连接变化）时由服务调用。
     *
     * 规则：
     * - 目标为 null、本应用、或不可填充：清空 pending；本应用输入不锁 vault、不清 Activity 恢复
     *   状态（编辑加密条目时用户会在本应用 EditText 中使用 IME，不能因此清掉解锁会话）；
     * - 存在启动前记录的宿主目标（Activity 返回）：包名+字段匹配且仍有恢复请求时保留目标与
     *   待确认 secret；不匹配或没有恢复请求则清空恢复/选择并锁定；
     * - 无 Activity 返回：外部宿主包名变化（切应用）则锁定；同应用字段变化只清 pending。
     *
     * @param target 最新输入目标；无输入会话时可传 null。
     */
    fun onInputSessionStarted(target: PhraseTarget?) {
        if (target == null) {
            pendingFill.clear()
            return
        }
        if (target.isOwnApp) {
            pendingFill.clear()
            return
        }
        if (!target.isFillable) {
            pendingFill.clear()
            return
        }
        val (pendingHost, lastPackage) = synchronized(stateLock) {
            pendingHostTarget to lastExternalPackage
        }
        if (pendingHost != null) {
            val sameHostField = PhraseTargetVerifier.isSameHostField(pendingHost, target)
            if (sameHostField && uiState.isRestorePending()) {
                synchronized(stateLock) { lastExternalPackage = target.packageName }
                pendingFill.onInputSessionChanged(target)
                return
            }
            synchronized(stateLock) { lastExternalPackage = target.packageName }
            lockInternal(PhraseLockReason.ACTIVITY_TARGET_MISMATCH)
            return
        }
        if (lastPackage != null && lastPackage != target.packageName) {
            synchronized(stateLock) { lastExternalPackage = target.packageName }
            lockInternal(PhraseLockReason.APP_SWITCHED)
            return
        }
        synchronized(stateLock) { lastExternalPackage = target.packageName }
        pendingFill.onInputSessionChanged(target)
    }

    // ---- 生命周期锁定事件 ----

    /**
     * 面板正常关闭：无内部 Activity 流程/待恢复请求时锁定并清理。
     *
     * 内部流程进行中调用会被忽略，避免旧窗口 detach 误锁（Task 4 `PhraseWindow.onDetached` 也会
     * 先做同样的守卫）。
     */
    fun onPanelClosed() {
        if (isInternalFlowProtected()) return
        lockInternal(PhraseLockReason.PANEL_CLOSED)
    }

    /**
     * 键盘/IME 窗口隐藏：内部 Activity 流程或待恢复请求期间跳过，否则锁定并清理。
     *
     * 启动解锁/编辑/搜索 Activity 会让键盘隐藏，这是预期事件；不能据此取消 pending handle 或
     * 清掉刚解锁的会话。真正的后台/切应用由应用后台观察者、屏幕关闭接收器与输入会话变化处理。
     */
    fun onKeyboardHidden() {
        if (isInternalFlowProtected()) return
        lockInternal(PhraseLockReason.KEYBOARD_HIDDEN)
    }

    /**
     * 输入焦点丢失（`onFinishInput`）：内部流程/待恢复期间跳过，否则锁定。
     */
    fun onFocusLost() {
        if (isInternalFlowProtected()) return
        lockInternal(PhraseLockReason.FOCUS_LOST)
    }

    /**
     * 输入连接解绑（IME 切换/客户端解绑）：内部流程/待恢复期间跳过，否则锁定。
     *
     * 跳过保护是为了避免解锁 Activity 进行中因宿主解绑取消 pending handle；Activity 退到后台时
     * 应用后台观察者会锁定会话。
     */
    fun onInputUnbound() {
        if (isInternalFlowProtected()) return
        lockInternal(PhraseLockReason.INPUT_UNBOUND)
    }

    /** 屏幕关闭（`ACTION_SCREEN_OFF`）：无条件锁定并清理。 */
    fun onScreenOff() {
        lockInternal(PhraseLockReason.SCREEN_OFF)
    }

    /** 设备进入锁屏（Keyguard 检测）：无条件锁定并清理。 */
    fun onDeviceLocked() {
        lockInternal(PhraseLockReason.DEVICE_LOCKED)
    }

    /** 本应用进入后台（所有 Activity 停止且未 finish）：无条件锁定并清理。 */
    fun onAppBackgrounded() {
        lockInternal(PhraseLockReason.APP_BACKGROUNDED)
    }

    /** 用户显式请求锁定。 */
    fun onUserLockRequested() {
        lockInternal(PhraseLockReason.USER_LOCK_REQUESTED)
    }

    /** IME 服务销毁：无条件锁定并清理（不保留 DEK/pending/明文引用）。 */
    fun onServiceDestroyed() {
        lockInternal(PhraseLockReason.SERVICE_DESTROYED)
    }

    // ---- 超时与 touch ----

    /**
     * 记录用户访问了某个加密分组（条目点击/长按/编辑等）：加入超时跟踪并 `touch` 续期。
     *
     * @param groupId 加密分组 id。
     */
    fun onGroupAccessed(groupId: Long) {
        synchronized(stateLock) { trackedEncryptedGroups += groupId }
        vault.touch(groupId)
    }

    /**
     * 记录某个加密分组当前可见/已加载（不解锁、不续期）：加入超时跟踪。
     *
     * @param groupId 加密分组 id。
     */
    fun onEncryptedGroupVisible(groupId: Long) {
        synchronized(stateLock) { trackedEncryptedGroups += groupId }
    }

    /**
     * 定时超时检查（服务每秒调用）：清理过期会话/上下文，并在已跟踪加密分组过期时锁定并清理。
     *
     * 即使未跟踪任何分组，也会调用 `sweepExpired()` 清理过期 DEK/pending；未跟踪分组的 UI 清理由
     * 面板自身锁定监视/Activity 清理逻辑完成，密码学会话仍由 vault 的 TTL 保证过期。
     *
     * @return 本次是否触发了锁定；触发返回 true。
     */
    fun onTimeoutTick(): Boolean {
        vault.sweepExpired()
        val trackedGroups = synchronized(stateLock) { trackedEncryptedGroups.toList() }
        val expired = trackedGroups.any { vault.remainingTtlMs(it) <= 0L }
        if (expired) {
            lockInternal(PhraseLockReason.TIMEOUT)
            return true
        }
        return false
    }

    // ---- 锁监听器 ----

    /**
     * 注册界面锁监听器（`PhraseWindow` 用于同步清空适配器/对话框明文）。
     *
     * @param owner 监听器所有者；同一 owner 后注册覆盖先注册。
     * @param listener 锁定时回调（参数为锁定原因）；在触发锁定的线程执行，必须快速。
     */
    fun addLockListener(owner: Any, listener: (PhraseLockReason) -> Unit) {
        synchronized(stateLock) {
            lockListeners[owner] = listener
        }
    }

    /**
     * 移除界面锁监听器。
     *
     * @param owner 注册时的所有者。
     */
    fun removeLockListener(owner: Any) {
        synchronized(stateLock) {
            lockListeners.remove(owner)
        }
    }

    // ---- 内部实现 ----

    /** 是否处于内部常用语 Activity 流程/待恢复请求保护期。 */
    private fun isInternalFlowProtected(): Boolean =
        uiState.isActivityFlowActive() || uiState.isRestorePending()

    /**
     * 统一的锁定清理路径：清空 pending/待恢复目标/跟踪组/选择与恢复请求，调用 `lockAll`，
     * 然后通知界面监听器。不持有 [stateLock] 调用外部依赖。
     */
    private fun lockInternal(reason: PhraseLockReason) {
        pendingFill.clear()
        synchronized(stateLock) {
            pendingHostTarget = null
            trackedEncryptedGroups.clear()
        }
        uiState.clearSelection()
        uiState.clearRestore()
        vault.lockAll()
        val listeners = synchronized(stateLock) { lockListeners.values.toList() }
        listeners.forEach { it(reason) }
    }
}
