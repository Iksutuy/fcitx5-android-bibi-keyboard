/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseAutoLockTimeout
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultPolicy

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

    /** 启动内部 Activity 后记录的宿主恢复目标超过短 TTL。 */
    RESTORE_EXPIRED,

    /** 输入会话切换到另一个宿主应用。 */
    APP_SWITCHED,

    /** 新输入目标为本应用自身（且无常用语 Activity 流程）。 */
    SELF_APP_INPUT,

    /** 新输入目标不可填充（空包名/null 输入类型等，且无常用语 Activity 流程）。 */
    UNSUPPORTED_INPUT_TARGET,

    /** IME 服务销毁。 */
    SERVICE_DESTROYED,
}

/**
 * 自动锁定模式与会话锁定原因的纯策略（纯 JVM，可单测）。
 *
 * “直到熄屏”模式（[PhraseAutoLockTimeout.UNTIL_SCREEN_OFF]）下只有熄屏/设备锁屏、服务销毁等
 * 安全事件会丢弃 vault 会话；面板关闭、键盘隐藏、焦点丢失、切换应用、应用进后台与时间到期只
 * 走 UI 状态清理（[PhraseSessionController] 的 `lockUiStateOnly` 路径），不调用 `vault.lockAll()`。
 * 其余超时模式保持原有行为：任何锁定事件都丢弃会话。
 *
 * 显式锁定（直接调用 `PhraseVaultManager.lockAll()`）不经过本策略，任何模式都会立即锁定；
 * `PhraseVaultManager.cancelUnlock()` 只丢弃 pending 解锁上下文、不会锁定已解锁会话，不视为
 * 锁定事件。本策略只决定生命周期事件是否升级为 vault 锁定。
 */
object PhraseSessionLockPolicy {

    /**
     * 判断指定锁定原因在当前自动锁定模式下是否应丢弃 vault 会话。
     *
     * @param autoLockTimeout 当前设置页“解锁后自动锁定”选项。
     * @param reason 生命周期锁定原因。
     * @return true 表示调用 `vault.lockAll()` 并完整清理；false 表示仅清理界面/待填充状态。
     */
    fun shouldLockVault(
        autoLockTimeout: PhraseAutoLockTimeout,
        reason: PhraseLockReason,
    ): Boolean {
        if (!autoLockTimeout.isUntilScreenOff) return true
        return when (reason) {
            PhraseLockReason.SCREEN_OFF,
            PhraseLockReason.DEVICE_LOCKED,
            PhraseLockReason.SERVICE_DESTROYED -> true

            PhraseLockReason.PANEL_CLOSED,
            PhraseLockReason.KEYBOARD_HIDDEN,
            PhraseLockReason.APP_BACKGROUNDED,
            PhraseLockReason.FOCUS_LOST,
            PhraseLockReason.INPUT_UNBOUND,
            PhraseLockReason.TIMEOUT,
            PhraseLockReason.ACTIVITY_TARGET_MISMATCH,
            PhraseLockReason.RESTORE_EXPIRED,
            PhraseLockReason.APP_SWITCHED,
            PhraseLockReason.SELF_APP_INPUT,
            PhraseLockReason.UNSUPPORTED_INPUT_TARGET -> false
        }
    }

    /**
     * 计算“关闭常用语面板立即锁定”是否生效。
     *
     * “直到熄屏”模式禁用/忽略该开关（面板关闭只清理 UI 状态，保留解锁会话）；其余模式保持
     * 原有设置值。内部 Activity 流程保护由调用方另行判断。
     *
     * @param lockOnPanelClose 设置页开关值。
     * @param autoLockTimeout 当前自动锁定模式。
     * @return true 表示面板关闭时应锁定 vault。
     */
    fun effectiveLockOnPanelClose(
        lockOnPanelClose: Boolean,
        autoLockTimeout: PhraseAutoLockTimeout,
    ): Boolean = lockOnPanelClose && !autoLockTimeout.isUntilScreenOff

    /**
     * 判断该原因是否必须强制清空外部 Monica 桥会话/待交接秘密。
     *
     * 仅熄屏、设备锁屏与服务销毁会调用 `MonicaBridgeSession.clearAll()`；其他原因（包括
     * 后台/切应用等真正锁定 vault 的有限模式事件）保留外部授权握手与一次性 token，由控制器
     * 通过 `clearForExternalActivityLock()` 清理非授权状态。服务与面板窗口共用本判断，避免重复策略。
     *
     * @param reason 锁定/清理原因；null 表示非生命周期事件（如启动内部 Activity 前），返回 false。
     * @return true 表示应强制清空全部外部桥会话。
     */
    fun shouldForceClearSecrets(reason: PhraseLockReason?): Boolean =
        reason == PhraseLockReason.SCREEN_OFF ||
            reason == PhraseLockReason.DEVICE_LOCKED ||
            reason == PhraseLockReason.SERVICE_DESTROYED

    /**
     * 面板收到锁定/清理通知后，是否应把当前加密分组显示为锁定态。
     *
     * 仅当分组加密且（会话已不在解锁态，或控制器明确告知 vault 已被丢弃）时为 true。`vaultLocked =
     * false` 的 UI 清理通知（直到熄屏模式的键盘隐藏/切应用/后台等）若 `PhraseVaultManager.isUnlocked`
     * 仍为 true，则不得显示锁定页。
     *
     * @param encrypted 当前分组是否为加密分组。
     * @param sessionUnlocked vault 管理器确认的当前分组会话是否仍解锁。
     * @param vaultWasLocked 控制器通知中是否真正丢弃了 vault 会话。
     * @return true 表示渲染为锁定态。
     */
    fun shouldMarkEncryptedGroupLocked(
        encrypted: Boolean,
        sessionUnlocked: Boolean,
        vaultWasLocked: Boolean,
    ): Boolean = encrypted && (!sessionUnlocked || vaultWasLocked)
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

    /**
     * 丢弃未完成的 pending 解锁上下文（Cipher/handle），不锁定已解锁会话。
     *
     * 用于保留 vault 会话的 UI 清理路径（面板关闭、键盘隐藏、切应用等），避免半途的
     * 生物识别/密码解锁上下文在 UI 离开后继续存活至 60 秒 TTL。内部 Activity 流程/外部授权
     * 进行中时控制器不得调用，以免取消正在使用的 pending handle。
     */
    fun cancelPendingUnlocks()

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
 * - 绑定一次性填充请求（[offerFill] / [offerRestoredSelection]），消费时验证目标（[takeForCommit]）；
 *   任何 `onStartInput`/输入会话变化都会先清空旧 pending（不跨会话保留，Activity 返回后的搜索
 *   选中条目是在返回后重新 offer）；
 * - Activity 启动前记录原宿主输入目标（[onInternalActivityLaunched]）并打上 TTL
 *   （默认 [RESTORE_TTL_MS]，生产环境经 [restoreTtlMsProvider] 跟随自动锁定设置取
 *   max(60 秒, 当前 auto-lock TTL)），返回时校验目标一致（[onInputSessionStarted]/
 *   [shouldRestorePhraseWindow]），
 *   不一致、过期或返回后再次隐藏/失焦/解绑则清空并锁定；
 * - `InputView` 自动恢复面板受 [PhraseInputViewRestorePolicy.PHRASE_INPUT_VIEW_RESTORE_ENABLED]
 *   控制；Task 0 真机 spike 通过前该开关为 false，回退为仅键盘窗口并保留目标绑定提交；
 * - 汇总键盘隐藏、屏幕关闭、设备锁定、应用后台、焦点丢失、输入解绑、IME 服务销毁、面板关闭、
 *   超时等事件并按当前“解锁后自动锁定”模式决定是否丢弃 vault 会话（[PhraseSessionLockPolicy]）：
 *   “直到熄屏”模式仅熄屏/设备锁屏、服务销毁升级为 `lockAll`，其余事件只清理 pending、恢复/选择
 *   与界面明文；其他超时模式保持全部事件锁定。`vault.lockAll` 幂等，调用方已锁定时可通过
 *   `vaultLocked = true` 跳过重复调用（面板关闭路径已收敛为单次）；
 * - 内部常用语 Activity 流程/有效恢复目标（未返回、未过期）期间跳过“预期”的键盘隐藏与焦点丢失
 *   事件，避免启动解锁/编辑/搜索 Activity 时误锁刚建立的会话或取消 pending handle；后台/切应用/
 *   恢复目标过期/返回后按自动锁定模式处理（有限模式无条件锁定；“直到熄屏”仅清理 UI 状态，
 *   锁屏/熄屏与服务销毁仍无条件锁定）；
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
 * @param restoreWindowEnabled 自动恢复面板开关；生产默认取
 * [PhraseInputViewRestorePolicy.PHRASE_INPUT_VIEW_RESTORE_ENABLED]（Task 0 spike 前为 false）。
 * 仅测试注入 true 以覆盖未来启用后的恢复顺序；生产服务不得显式传 true。
 * @param onSecretsInvalidated 敏感状态失效钩子（Task 9：清理进程内 Monica token/session/pending）；
 * 参数为触发锁定的原因，null 表示启动内部 Activity 前。默认空实现以保持旧测试/调用方兼容。
 * @param shouldPreserveRestoreTarget 外部 Monica 授权页进行中时为 true；此时普通锁事件保留
 * 授权前记录的宿主目标，返回后仍只按该原始目标匹配。默认 true 关闭以保持既有行为。
 * @param restoreTtlMsProvider 恢复目标保护 TTL 提供者（毫秒）。默认 [RESTORE_TTL_MS]；生产环境
 * 注入 `max(RESTORE_TTL_MS, AppPrefs.phrase.autoLockTimeout.timeoutMs)`，使 5/15 分钟自动锁定
 * 设置下恢复保护不会在 60 秒提前过期；每次过期判断动态读取。“直到熄屏”的无限 TTL 在
 * [restoreTtlMsFor] 中收敛回 [RESTORE_TTL_MS]，避免恢复保护永不过期。
 * @param autoLockTimeoutProvider 当前“解锁后自动锁定”模式提供者，决定生命周期事件是否丢弃
 * vault 会话。默认 [PhraseAutoLockTimeout.ONE_MINUTE] 以保持未注入设置的旧测试/调用方行为；
 * 生产服务注入 `AppPrefs.phrase.autoLockTimeout`（其默认值为“直到熄屏”）。
 */
class PhraseSessionController(
    private val clock: () -> Long,
    private val pendingFill: PendingPhraseFill,
    private val vault: PhraseVaultSession,
    private val currentTarget: () -> PhraseTarget?,
    private val uiState: PhraseUiStateHooks,
    private val restoreWindowEnabled: Boolean =
        PhraseInputViewRestorePolicy.PHRASE_INPUT_VIEW_RESTORE_ENABLED,
    private val onSecretsInvalidated: (PhraseLockReason?) -> Unit = { _ -> },
    private val shouldPreserveRestoreTarget: () -> Boolean = { false },
    private val restoreTtlMsProvider: () -> Long = { RESTORE_TTL_MS },
    private val autoLockTimeoutProvider: () -> PhraseAutoLockTimeout = {
        PhraseAutoLockTimeout.ONE_MINUTE
    },
) {
    companion object {
        /**
         * 启动内部 Activity 前记录的宿主恢复目标基础有效期（毫秒，默认 60 秒）。
         *
         * 目标只用于返回后的恢复校验/搜索选中条目绑定；超时后视为陈旧：清 restore/pendingHostTarget，
         * 不再让键盘隐藏/焦点丢失/解绑被无限期跳过（随后事件会走锁定路径）。生产环境实际 TTL 通过
         * [restoreTtlMsProvider] 取 `max(RESTORE_TTL_MS, 当前解锁自动锁定 TTL)`，因此选择 5/15 分钟
         * 自动锁定时恢复保护同样延长；选择“直到熄屏”（无限 TTL）时恢复保护仍固定为 60 秒，避免
         * 永久跳过生命周期清理。真机 spike/验收需记录该 TTL 与未跟踪组超时通知的边界。
         */
        const val RESTORE_TTL_MS: Long = 60_000L

        /**
         * 计算恢复保护实际 TTL：至少为 [RESTORE_TTL_MS]（60 秒），并跟随自动锁定设置延长。
         *
         * “直到熄屏”的无限超时（[PhraseVaultPolicy.NO_TIMEOUT_MS]）不能让恢复保护永不过期：
         * 此时固定返回基础 [RESTORE_TTL_MS]，否则内部 Activity 返回/目标过期保护会无限期跳过
         * 键盘隐藏、焦点丢失、面板关闭等清理路径。
         *
         * @param autoLockTimeoutMs 设置页“解锁后自动锁定”的毫秒值（30s/60s/300s/900s 或无限）。
         * @return `max(RESTORE_TTL_MS, autoLockTimeoutMs)`；无限/非正值回退 60 秒。
         */
        fun restoreTtlMsFor(autoLockTimeoutMs: Long): Long {
            if (PhraseVaultPolicy.isUnlimitedTimeout(autoLockTimeoutMs)) return RESTORE_TTL_MS
            return maxOf(RESTORE_TTL_MS, autoLockTimeoutMs.coerceAtLeast(0L))
        }
    }

    /** 保护本类状态字段的短锁；不在持锁期间调用 vault/UI/监听器。 */
    private val stateLock = Any()

    /** 启动内部 Activity 前记录的宿主输入目标；返回后用于恢复校验。 */
    private var pendingHostTarget: PhraseTarget? = null

    /** [pendingHostTarget] 的记录时间（单调毫秒）；用于 [restoreTtlMsProvider] 与时钟回拨 fail-closed。 */
    private var pendingHostCapturedAtMs: Long = 0L

    /** 宿主是否已返回匹配目标（结束恢复保护，避免返回后键盘隐藏/失焦仍被跳过）。 */
    private var pendingHostTargetReturned: Boolean = false

    /** 最近一次外部宿主应用包名；用于识别应用切换。 */
    private var lastExternalPackage: String? = null

    /** 当前已知处于解锁/查看状态的加密分组；用于超时 tick 检测。 */
    private val trackedEncryptedGroups = mutableSetOf<Long>()

    /**
     * 界面锁定/清理监听器（例如 `PhraseWindow`）。
     *
     * 回调参数为 `(reason, vaultLocked)`：`vaultLocked = true` 表示 vault 会话已被丢弃；
     * `false` 表示仅清理界面明文/pending，已解锁会话仍保留（“直到熄屏”模式的非熄屏事件、
     * 关闭面板立即锁定开关关闭等）。监听器不得把 `false` 当成已锁 vault。
     */
    private val lockListeners = mutableMapOf<Any, (PhraseLockReason, Boolean) -> Unit>()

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
     * @return 新请求；没有启动前宿主目标、目标已过期或不可填充时返回 null。
     */
    fun offerRestoredSelection(kind: PhraseFillKind): PhraseFillRequest? {
        val expired = pruneExpiredRestore()
        val target = synchronized(stateLock) {
            val captured = pendingHostTarget
            clearRestoreTargetLocked()
            captured
        }
        if (expired) {
            uiState.clearSelection()
            uiState.clearRestore()
        }
        if (target == null || !target.isFillable) return null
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
        val now = clock()
        synchronized(stateLock) {
            pendingHostTarget = target?.takeIf { it.isFillable }
            pendingHostCapturedAtMs = now
            pendingHostTargetReturned = false
        }
        pendingFill.clear()
        onSecretsInvalidated(null)
    }

    /**
     * 面板已完成 Activity 返回恢复（消费 restore 且无未决搜索结果/对话框）。
     *
     * 清空原宿主目标与保护标记；不影响已绑定到 [PhraseFillRequest] 的待确认请求。
     */
    fun onRestoreCompleted() {
        synchronized(stateLock) {
            clearRestoreTargetLocked()
        }
    }

    /**
     * 判断 `InputView.startInput()` 是否应优先恢复 `PhraseWindow` 而非回到键盘。
     *
     * 恢复决策委托给 [PhraseInputViewRestorePolicy]：Task 0 真机 spike 未通过前开关为 false，
     * 返回 false（`InputView` 回退键盘窗口，目标绑定提交仍可用）。此时若恢复请求存在且原宿主
     * 目标与当前目标匹配，会标记宿主已返回从而结束恢复保护；开关开启且策略返回 true 时**不**
     * 提前结束保护：必须等新 `PhraseWindow.onAttached` 消费 restore/选中条目
     * （[onRestoreCompleted]/[offerRestoredSelection]）后才结束，否则新窗口 attach 前的旧窗口
     * `onDetached` 会误锁并清掉 restore/selection/pendingHostTarget。
     *
     * 开启开关不能只改常量：还需真机焦点恢复 spike 验收，并验证 flag=true 下旧窗口 `onDetached`
     * 受恢复保护、新窗口 `onAttached` 成功消费 restore/选中条目（见 `PhraseSessionControllerTest`）。
     *
     * 恢复面板本身不消费 secret；真正提交时由 [PhraseTargetVerifier] 要求活跃连接/强目标，否则
     * 拒绝并清 pending。
     *
     * @return 开关开启且目标匹配时返回 true；生产默认 false。
     */
    fun shouldRestorePhraseWindow(): Boolean {
        if (pruneExpiredRestore()) {
            uiState.clearSelection()
            uiState.clearRestore()
            return false
        }
        val pending = synchronized(stateLock) { pendingHostTarget } ?: return false
        val restorePending = uiState.isRestorePending()
        val current = currentTarget()
        val shouldRestore = PhraseInputViewRestorePolicy.shouldRestore(
            restorePending = restorePending,
            pendingHostTarget = pending,
            currentTarget = current,
            enabled = restoreWindowEnabled,
        )
        if (shouldRestore) {
            // 保持恢复保护：新窗口 attach 前旧窗口 onDetached 不能 lockAll 清掉 restore/selection。
            synchronized(stateLock) { pendingHostTargetReturned = false }
        } else if (restorePending && (!restoreWindowEnabled ||
                (current != null && current.isFillable &&
                    PhraseTargetVerifier.isSameHostField(pending, current)))
        ) {
            // 已确认不恢复（feature flag=false，或开启时目标不匹配/不可填充）：结束保护，让旧窗口
            // detach/隐藏事件走锁定清理。
            synchronized(stateLock) { pendingHostTargetReturned = true }
        }
        return shouldRestore
    }

    /**
     * 当前是否处于“等待宿主返回”的恢复保护期。
     *
     * 条件：Task 4 恢复请求存在、启动前记录的宿主目标有效且未过期、宿主尚未返回匹配目标。
     * 供 `PhraseWindow.onDetached` 与生命周期间隔判断；过期目标会被清理并返回 false。此方法
     * 不包含 Activity 流程计数，内部流程保护由调用方/`isInternalFlowProtected` 另行判断。
     *
     * @return 恢复保护仍有效返回 true。
     */
    fun isRestoreProtectionActive(): Boolean {
        if (pruneExpiredRestore()) return false
        val returned = synchronized(stateLock) { pendingHostTargetReturned }
        if (returned) return false
        return uiState.isRestorePending() && synchronized(stateLock) { pendingHostTarget != null }
    }

    // ---- 输入会话 ----

    /**
     * 输入会话开始/变化（`onStartInput`/字段/连接变化）时由服务调用。
     *
     * 规则：
     * - 任何会话变化先清空 pending 填充请求（按计划不跨 `onStartInput` 保留；Activity 返回后的
     *   搜索选中条目由面板在返回后重新 [offerRestoredSelection]）；
     * - 目标为 null：清 pending，不在这里锁定（由 onFinishInput/窗口隐藏处理）；
     * - 目标为本应用或不可填充：若无常用语 Activity 流程运行，清 restore/pendingHostTarget 并
     *   锁定（避免本应用 EditText/无效输入框让恢复保护长期存在）；若存在 Activity 流程（例如
     *   在编辑页 EditText 中使用本 IME），只清 pending，不清恢复状态/不锁 vault；
     * - 存在启动前记录的宿主目标（Activity 返回）：先 prune 过期目标；包名+字段匹配且仍有恢复
     *   请求时保留目标；仅当恢复策略确认不恢复（feature flag=false 等）才标记宿主已返回并结束
     *   保护，flag=true 且策略通过时保持保护直到新窗口消费 restore/选中条目；不匹配、过期或没有
     *   恢复请求则清空并锁定；
     * - 无 Activity 返回：外部宿主包名变化（切应用）则锁定；同应用字段变化只清 pending。
     *
     * @param target 最新输入目标；无输入会话时可传 null。
     */
    fun onInputSessionStarted(target: PhraseTarget?) {
        // 计划硬约束：任何 onStartInput/会话变化先清 pending（不跨会话保留）。
        pendingFill.clear()
        if (target == null) return
        if (target.isOwnApp || !target.isFillable) {
            if (!uiState.isActivityFlowActive()) {
                lockInternal(
                    if (target.isOwnApp) {
                        PhraseLockReason.SELF_APP_INPUT
                    } else {
                        PhraseLockReason.UNSUPPORTED_INPUT_TARGET
                    }
                )
            }
            return
        }
        val restoreExpired = pruneExpiredRestore()
        if (restoreExpired) {
            synchronized(stateLock) { lastExternalPackage = target.packageName }
            lockInternal(PhraseLockReason.RESTORE_EXPIRED)
            return
        }
        val (pendingHost, lastPackage) = synchronized(stateLock) {
            pendingHostTarget to lastExternalPackage
        }
        if (pendingHost != null) {
            val restorePending = uiState.isRestorePending()
            val sameHostField = PhraseTargetVerifier.isSameHostField(pendingHost, target)
            if (sameHostField && restorePending) {
                val shouldRestore = PhraseInputViewRestorePolicy.shouldRestore(
                    restorePending = restorePending,
                    pendingHostTarget = pendingHost,
                    currentTarget = target,
                    enabled = restoreWindowEnabled,
                )
                synchronized(stateLock) {
                    lastExternalPackage = target.packageName
                    // 仅当确认不恢复（flag=false 等）才结束恢复保护；flag=true 时等新窗口 onAttached
                    // 消费 restore/selection（onRestoreCompleted/offerRestoredSelection）后再结束。
                    pendingHostTargetReturned = !shouldRestore
                }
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
    }

    // ---- 生命周期锁定事件 ----

    /**
     * 面板正常关闭：无内部 Activity 流程/有效恢复保护时锁定并清理。
     *
     * 内部流程进行中调用会被忽略，避免旧窗口 detach 误锁（Task 4 `PhraseWindow.onDetached` 也会
     * 先做同样的守卫）。`lockVault = true` 且 `PhraseWindow.onDetached` 已调用
     * `PhraseVaultManager.lockAll()` 时会传 `vaultLocked = true`，避免重复调用 `vault.lockAll()`；
     * `lockAll` 本身幂等，状态/监听器清理仍执行一次。`PhraseVaultManager.cancelUnlock()` 只丢弃
     * pending 解锁上下文、不锁定已解锁会话，不参与这里的 `lockVault` 判定。
     *
     * 当设置页关闭“关闭常用语面板后立即锁定”时，[lockVault] 为 false：只清理进程内 UI 状态
     * （待填充请求、选中/恢复请求、Monica 待交接秘密）并通知监听器清空界面明文，不丢弃已解锁
     * 的 vault 会话；会话仍由“解锁后自动锁定”TTL、锁屏、切应用、后台、服务销毁强制锁定。
     * 选择“直到熄屏”模式时即使传入 [lockVault] = true 也降级为仅清理 UI 状态（由
     * [PhraseSessionLockPolicy] 统一判断），不再因面板关闭丢弃会话。
     * [trackedEncryptedGroups] 保留，确保关闭面板后 TTL 到期时 `onTimeoutTick` 仍能触发锁定。
     *
     * @param vaultLocked 调用方是否已锁定 vault；true 时不再重复调用 `vault.lockAll()`。
     * @param lockVault 是否在面板关闭时立即丢弃 vault 会话（默认 true，安全默认；“直到熄屏”模式忽略）。
     */
    fun onPanelClosed(vaultLocked: Boolean = false, lockVault: Boolean = true) {
        if (isInternalFlowProtected()) return
        if (lockVault) {
            lockInternal(PhraseLockReason.PANEL_CLOSED, vaultLocked)
        } else {
            lockUiStateOnly(PhraseLockReason.PANEL_CLOSED)
        }
    }

    /**
     * 键盘/IME 窗口隐藏：内部 Activity 流程或待恢复请求期间跳过，否则按自动锁定模式锁定并清理。
     *
     * 启动解锁/编辑/搜索 Activity 会让键盘隐藏，这是预期事件；不能据此取消 pending handle 或
     * 清掉刚解锁的会话。真正的后台/切应用由应用后台观察者、屏幕关闭接收器与输入会话变化处理。
     * “直到熄屏”模式下只清理 UI/待填充状态，不丢弃已解锁会话（[PhraseSessionLockPolicy]）。
     */
    fun onKeyboardHidden() {
        if (isInternalFlowProtected()) return
        lockInternal(PhraseLockReason.KEYBOARD_HIDDEN)
    }

    /**
     * 输入焦点丢失（`onFinishInput`）：内部流程/待恢复期间跳过，否则按自动锁定模式锁定/清理。
     *
     * “直到熄屏”模式下切换应用/收起键盘导致的失焦不丢弃解锁会话，只清理 UI 状态。
     */
    fun onFocusLost() {
        if (isInternalFlowProtected()) return
        lockInternal(PhraseLockReason.FOCUS_LOST)
    }

    /**
     * 输入连接解绑（IME 切换/客户端解绑）：内部流程/待恢复期间跳过，否则按自动锁定模式锁定/清理。
     *
     * 跳过保护是为了避免解锁 Activity 进行中因宿主解绑取消 pending handle；Activity 退到后台时
     * 应用后台观察者会按模式清理/锁定会话。“直到熄屏”模式下解绑不丢弃解锁会话。
     */
    fun onInputUnbound() {
        if (isInternalFlowProtected()) return
        lockInternal(PhraseLockReason.INPUT_UNBOUND)
    }

    /** 屏幕关闭（`ACTION_SCREEN_OFF`）：任何自动锁定模式都无条件锁定并清理。 */
    fun onScreenOff() {
        lockInternal(PhraseLockReason.SCREEN_OFF)
    }

    /** 设备进入锁屏（Keyguard 检测）：任何自动锁定模式都无条件锁定并清理。 */
    fun onDeviceLocked() {
        lockInternal(PhraseLockReason.DEVICE_LOCKED)
    }

    /**
     * 本应用进入后台（所有 Activity 停止且未 finish）：按自动锁定模式锁定/清理。
     *
     * “直到熄屏”模式下只清理 UI/待填充状态并通知监听器清空界面明文，不丢弃 vault 会话；
     * 其他超时模式保持无条件锁定。
     */
    fun onAppBackgrounded() {
        lockInternal(PhraseLockReason.APP_BACKGROUNDED)
    }

    /** IME 服务销毁：任何自动锁定模式都无条件锁定并清理（不保留 DEK/pending/明文引用）。 */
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
     * “直到熄屏”模式下 vault TTL 为无限，正常不会出现过期；若会话已被显式锁定/清除，则只走
     * 界面状态清理，不重复丢弃会话。
     *
     * @return 本次是否触发了锁定/清理路径；触发返回 true。
     */
    fun onTimeoutTick(): Boolean {
        vault.sweepExpired()
        val trackedGroups = synchronized(stateLock) { trackedEncryptedGroups.toList() }
        val expired = trackedGroups.any { vault.remainingTtlMs(it) <= 0L }
        if (expired) {
            val lockVault = PhraseSessionLockPolicy.shouldLockVault(
                autoLockTimeoutProvider(),
                PhraseLockReason.TIMEOUT,
            )
            if (!lockVault) {
                // 直到熄屏模式下 TTL 不会自然到期；能走到这里说明会话已被显式锁定/清除。
                // 清理跟踪集，避免每秒重复通知界面清理。
                synchronized(stateLock) { trackedEncryptedGroups.clear() }
            }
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
     * @param listener 锁定/清理回调（参数为原因与 vault 是否真正锁定）；在触发线程执行，必须快速。
     */
    fun addLockListener(owner: Any, listener: (PhraseLockReason, Boolean) -> Unit) {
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

    /**
     * 是否处于内部常用语 Activity 流程/有效恢复保护期。
     *
     * 恢复保护仅在“有恢复请求 + 启动前宿主目标未过期 + 宿主尚未返回匹配目标”时成立；过期目标
     * 会在这里被清理并返回 false，随后调用方的锁定事件（键盘隐藏/焦点丢失/解绑/面板关闭）不再
     * 被无限期跳过。
     */
    private fun isInternalFlowProtected(): Boolean =
        uiState.isActivityFlowActive() || isRestoreProtectionActive()

    /**
     * 检查并清理过期的恢复目标（只清内部字段；UI 的 restore/selection 清理由调用方或锁定路径完成）。
     *
     * @return 目标过期并被清理返回 true；无目标或仍有效返回 false。
     */
    private fun pruneExpiredRestore(): Boolean {
        val now = clock()
        // 动态读取恢复保护 TTL（生产为 max(60s, 当前 auto-lock TTL)）：5/15 分钟设置不会提前过期。
        val restoreTtlMs = restoreTtlMsProvider().coerceAtLeast(1L)
        return synchronized(stateLock) {
            val target = pendingHostTarget ?: return@synchronized false
            val capturedAt = pendingHostCapturedAtMs
            val expired = now < capturedAt || now - capturedAt >= restoreTtlMs
            if (expired) {
                clearRestoreTargetLocked()
            }
            expired
        }
    }

    /** 清空恢复目标相关字段；调用方必须已持有 [stateLock]。 */
    private fun clearRestoreTargetLocked() {
        pendingHostTarget = null
        pendingHostCapturedAtMs = 0L
        pendingHostTargetReturned = false
    }

    /**
     * 保留 vault 会话时的轻量清理路径：面板关闭但关闭锁定开关关闭/“直到熄屏”模式，以及
     * “直到熄屏”模式下非熄屏的锁定事件（键盘隐藏、失焦、解绑、切应用、应用进后台等）。
     *
     * 只清空待填充请求、选择/恢复请求、外部待交接秘密并通知监听器清空界面明文；不调用
     * `vault.lockAll()`，也不清空 [trackedEncryptedGroups]，使 TTL 到期时 `onTimeoutTick` 仍能
     * 触发 [lockInternal]。不持有 [stateLock] 调用外部依赖。
     *
     * 同时丢弃未完成的 pending 解锁上下文（不锁定已解锁会话），但内部 Activity 流程或外部
     * Monica 授权进行中时跳过，避免取消正在使用的 pending handle/授权链路。监听器收到的
     * `vaultLocked` 为 false，表示 vault 会话仍保留。
     *
     * @param reason 通知监听器的锁定/清理原因（如 PANEL_CLOSED/APP_SWITCHED/KEYBOARD_HIDDEN）。
     */
    private fun lockUiStateOnly(reason: PhraseLockReason) {
        pendingFill.clear()
        val preserveRestoreTarget = shouldPreserveRestoreTarget()
        val preservePendingUnlocks = preserveRestoreTarget || isInternalFlowProtected()
        synchronized(stateLock) {
            // 与 lockInternal 对齐：外部 Monica 授权期间保留原宿主目标，其余情况清理待恢复目标。
            if (!preserveRestoreTarget) {
                clearRestoreTargetLocked()
            }
        }
        if (!preservePendingUnlocks) {
            vault.cancelPendingUnlocks()
        }
        uiState.clearSelection()
        uiState.clearRestore()
        onSecretsInvalidated(reason)
        val listeners = synchronized(stateLock) { lockListeners.values.toList() }
        listeners.forEach { it(reason, false) }
    }

    /**
     * 统一的锁定清理路径：按当前自动锁定模式决定是否丢弃 vault 会话。
     *
     * “直到熄屏”模式下非熄屏原因降级为 [lockUiStateOnly]（只清理 UI/待填充状态与界面明文），
     * 其余模式清空 pending/待恢复目标/跟踪组/选择与恢复请求，调用 `lockAll`，然后通知界面监听器。
     * 不持有 [stateLock] 调用外部依赖。
     *
     * @param reason 锁定原因。
     * @param vaultLocked 调用方是否已调用 `vault.lockAll()`；true 时跳过重复锁定（`lockAll` 幂等，
     * 但避免面板关闭路径重复调用）；状态清理与监听器通知始终执行一次。
     */
    private fun lockInternal(reason: PhraseLockReason, vaultLocked: Boolean = false) {
        if (!PhraseSessionLockPolicy.shouldLockVault(autoLockTimeoutProvider(), reason)) {
            lockUiStateOnly(reason)
            return
        }
        // 外部 Monica 授权页会让本应用短暂进入后台/发生 IME 会话变化；此时保留启动前记录的
        // 原始宿主目标，返回后 offerRestoredSelection 仍只按该目标匹配（跨应用/新连接走既有
        // REJECTED/CONFIRMATION_REQUIRED 校验）。锁屏/设备锁定/服务销毁必须清掉目标。
        val preserveRestoreTarget = shouldPreserveRestoreTarget() &&
            reason != PhraseLockReason.SCREEN_OFF &&
            reason != PhraseLockReason.DEVICE_LOCKED &&
            reason != PhraseLockReason.SERVICE_DESTROYED
        pendingFill.clear()
        synchronized(stateLock) {
            if (!preserveRestoreTarget) {
                clearRestoreTargetLocked()
            }
            trackedEncryptedGroups.clear()
        }
        uiState.clearSelection()
        uiState.clearRestore()
        if (!vaultLocked) {
            vault.lockAll()
        }
        onSecretsInvalidated(reason)
        val listeners = synchronized(stateLock) { lockListeners.values.toList() }
        listeners.forEach { it(reason, true) }
    }
}
