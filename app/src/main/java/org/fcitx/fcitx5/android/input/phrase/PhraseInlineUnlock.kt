/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.fcitx.fcitx5.android.data.phrase.PhraseAutoLockTimeout
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordError
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordFallbackState
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordPolicy
import org.fcitx.fcitx5.android.data.phrase.crypto.PhrasePasswordValidation
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseVaultError

/**
 * 面板内解锁的交互模式，由分组的密码包装状态决定。
 *
 * - [SETUP_PASSWORD]：加密分组为空且未配置任何包装，面板内输入备用密码并初始化解锁；
 * - [PASSWORD]：已配置备用密码（可同时有指纹包装），面板内输入密码解锁；
 * - [FINGERPRINT_ONLY]：仅有指纹包装且已有条目，密码不可用，只能经系统生物识别解锁后到管理页设置密码。
 */
enum class PhraseInlineUnlockMode {
    /** 空组无包装：设置备用密码并解锁。 */
    SETUP_PASSWORD,

    /** 已有备用密码包装：直接密码解锁。 */
    PASSWORD,

    /** 仅指纹包装且已有条目：提示先指纹解锁，随后到管理页设置备用密码。 */
    FINGERPRINT_ONLY,
}

/**
 * 面板内解锁失败/校验失败的安全可展示类别。
 *
 * 不携带密码、密文或异常消息；文案由 UI 层映射到双语字符串资源。
 */
sealed interface PhraseInlineUnlockFailure {
    /** 提交时输入为空。 */
    data object EmptyPassword : PhraseInlineUnlockFailure

    /** 输入不满足 4–64 位非空白字符策略。 */
    data class Invalid(val error: PhrasePasswordError) : PhraseInlineUnlockFailure

    /** 密码错误，且没有剩余尝试次数提示（仅在节流计数不可用时降级）。 */
    data object WrongPassword : PhraseInlineUnlockFailure

    /** 密码错误，仍可尝试 [remainingAttempts] 次。 */
    data class WrongPasswordRemaining(val remainingAttempts: Int) : PhraseInlineUnlockFailure

    /** 密码尝试处于冷却中，剩余 [remainingMs] 毫秒。 */
    data class Cooldown(val remainingMs: Long) : PhraseInlineUnlockFailure

    /** 空组设置备用密码时两次输入不一致（已清空两轮输入，可重新开始）。 */
    data object Mismatch : PhraseInlineUnlockFailure

    /** 读取解锁方式超时（Opening 状态兜底，可重试/取消）。 */
    data object Timeout : PhraseInlineUnlockFailure

    /** 其他 vault/密钥错误（通过 `PhraseUnlockMessages` 映射为既有文案）。 */
    data class Vault(val error: PhraseVaultError) : PhraseInlineUnlockFailure
}

/**
 * 面板内解锁状态（纯数据，JVM 可测）。
 *
 * [Idle] 表示常规面板状态机接管；[Opening] 表示正在读取分组密码包装状态；
 * [Ready] 表示解锁页可交互（含密码输入或仅指纹提示）；[Failed] 表示读取解锁方式失败。
 */
sealed interface PhraseInlineUnlockState {
    /** 当前状态关联的加密分组 id；[Idle] 为 null。 */
    val groupId: Long?

    /** 未进入面板内解锁。 */
    data object Idle : PhraseInlineUnlockState {
        override val groupId: Long? = null
    }

    /** 正在查询分组密码包装/节流状态。 */
    data class Opening(override val groupId: Long) : PhraseInlineUnlockState

    /**
     * 解锁页就绪。
     *
     * @property groupId 目标加密分组 id。
     * @property mode 交互模式（由密码包装状态推导）。
     * @property inputLength 已输入的密码字符数（仅用于渲染掩码圆点，不含密码内容）。
     * @property submitting 是否正在校验密码（提交期间禁止继续输入/重复提交）。
     * @property failure 最近一次失败/校验错误；成功提交或继续输入后清除。
     * @property cooldownRemainingMs 冷却剩余毫秒；大于 0 时禁止输入与提交。
     * @property confirming SETUP_PASSWORD 模式是否处于“再次输入以确认”阶段；密码模式恒为 false。
     * @property fingerprintAvailable 是否显示指纹次要入口。默认值仅按 [mode] 推导（只有
     *   FINGERPRINT_ONLY 为 true）；窗口必须按 `passwordFallbackState` 传入显式值，因此
     *   `CONFIGURED_FINGERPRINT`（mode=PASSWORD）在运行时也为 true。`CONFIGURED_PASSWORD_ONLY` /
     *   `SETUP_PASSWORD` 为 false，但仍可经“完整解锁页”出口使用系统验证。
     * @property expectedPasswordLength 已知备用密码长度（4–64，非敏感 UX 元数据）；仅 PASSWORD
     *   模式生效，用于输入达到该长度时自动提交一次。null 表示旧密码未知长度、元数据无效、手动
     *   提交长度不匹配或最近一次提交失败（自动提交已被解除），退化为手动点击“解锁”；不参与
     *   KDF/AES-GCM 验证。
     */
    data class Ready(
        override val groupId: Long,
        val mode: PhraseInlineUnlockMode,
        val inputLength: Int,
        val submitting: Boolean,
        val failure: PhraseInlineUnlockFailure?,
        val cooldownRemainingMs: Long,
        val confirming: Boolean = false,
        val fingerprintAvailable: Boolean =
            PhraseInlineUnlockPolicy.showsFingerprint(mode),
        val expectedPasswordLength: Int? = null,
    ) : PhraseInlineUnlockState {
        /** 是否允许通过面板内安全键盘输入密码。 */
        val passwordEntryEnabled: Boolean
            get() = PhraseInlineUnlockPolicy.allowsPasswordInput(mode)

        /** 确认键是否可点击：密码模式、未提交、不在冷却且已达到最小密码长度（4）。 */
        val confirmEnabled: Boolean
            get() = passwordEntryEnabled && !submitting && cooldownRemainingMs <= 0L &&
                inputLength >= PhraseLimits.MIN_PASSWORD_LENGTH

        /** 是否已具备已知长度自动提交条件（仅密码模式且元数据合法）；手动“解锁”始终保留。 */
        val autoSubmitArmed: Boolean
            get() = PhraseInlineUnlockPolicy.autoSubmitLengthFor(mode, expectedPasswordLength) != null
    }

    /** 读取解锁方式失败（如分组密钥状态不一致），只能取消或按提示处理。 */
    data class Failed(
        override val groupId: Long,
        val failure: PhraseInlineUnlockFailure,
    ) : PhraseInlineUnlockState
}

/**
 * 面板内解锁的纯策略：模式映射、字符过滤、安全默认与超时常量。
 */
object PhraseInlineUnlockPolicy {
    /**
     * 面板内密码输入无操作超时（毫秒）：超时后清空密码缓冲并退出解锁态。
     *
     * 与解锁会话 TTL 独立；仅用于及时丢弃已输入但未提交的密码字符。
     */
    const val INLINE_IDLE_TIMEOUT_MS: Long = 60_000L

    /**
     * 读取解锁方式（密码包装/节流状态）的超时（毫秒）：避免 Opening 状态永久挂起。
     *
     * 超时后进入 Failed(Timeout)，用户可取消或重试；不阻塞面板关闭/后台清理。
     */
    const val INLINE_LOOKUP_TIMEOUT_MS: Long = 10_000L

    /**
     * 将密码包装状态映射为面板内交互模式。
     *
     * @param fallback [PhraseVaultManager.passwordFallbackState] 的结果。
     * @return 面板内解锁模式；指纹包装存在时仍允许密码解锁，优先走面板内密码路径。
     */
    fun modeFor(fallback: PhrasePasswordFallbackState): PhraseInlineUnlockMode =
        when (fallback) {
            PhrasePasswordFallbackState.NOT_CONFIGURED_EMPTY ->
                PhraseInlineUnlockMode.SETUP_PASSWORD

            PhrasePasswordFallbackState.NOT_CONFIGURED_FINGERPRINT ->
                PhraseInlineUnlockMode.FINGERPRINT_ONLY

            PhrasePasswordFallbackState.CONFIGURED_FINGERPRINT,
            PhrasePasswordFallbackState.CONFIGURED_PASSWORD_ONLY ->
                PhraseInlineUnlockMode.PASSWORD
        }

    /**
     * 该模式是否允许以密码解锁（决定是否显示安全键盘与掩码）。
     *
     * @param mode 面板内解锁模式。
     * @return 仅指纹模式返回 false。
     */
    fun allowsPasswordInput(mode: PhraseInlineUnlockMode): Boolean =
        mode != PhraseInlineUnlockMode.FINGERPRINT_ONLY

    /**
     * 按模式默认推导是否显示指纹次要按钮（仅作为现有透明 Activity 的入口，不参与密码路径）。
     *
     * 仅 [PhraseInlineUnlockMode.FINGERPRINT_ONLY] 返回 true；`CONFIGURED_FINGERPRINT` 映射为
     * [PhraseInlineUnlockMode.PASSWORD]，模式本身无法区分“密码 + 指纹包装”与“仅密码包装”，
     * 生产窗口必须使用 [showsFingerprint] 的 fallback 重载传入真实可用性。
     *
     * @param mode 面板内解锁模式。
     * @return 仅“已有条目且无密码包装”返回 true。
     */
    fun showsFingerprint(mode: PhraseInlineUnlockMode): Boolean =
        mode == PhraseInlineUnlockMode.FINGERPRINT_ONLY

    /**
     * 按密码包装状态判断是否提供指纹次要入口。
     *
     * `CONFIGURED_FINGERPRINT`（密码 + 指纹包装）与 `NOT_CONFIGURED_FINGERPRINT`（仅指纹包装）
     * 均显示次要指纹按钮；`CONFIGURED_PASSWORD_ONLY` / `NOT_CONFIGURED_EMPTY` 不显示。密码仍是
     * 面板内主路径；仅指纹包装时指纹是唯一解锁入口，另提供“完整解锁页”出口。
     *
     * @param fallback [PhraseVaultManager.passwordFallbackState] 的结果。
     * @return true 表示提供指纹次要按钮。
     */
    fun showsFingerprint(fallback: PhrasePasswordFallbackState): Boolean = when (fallback) {
        PhrasePasswordFallbackState.CONFIGURED_FINGERPRINT,
        PhrasePasswordFallbackState.NOT_CONFIGURED_FINGERPRINT -> true

        PhrasePasswordFallbackState.CONFIGURED_PASSWORD_ONLY,
        PhrasePasswordFallbackState.NOT_CONFIGURED_EMPTY -> false
    }

    /**
     * 面板内安全键盘允许追加的字符：非空白、非控制、非代理项（与 `PhrasePasswordPolicy` 的
     * 4–64 位非空白密码策略一致；键盘只产生可打印 ASCII，因此不会输入无法从键盘恢复的字符）。
     */
    fun acceptsPasswordChar(char: Char): Boolean =
        !char.isWhitespace() &&
            !Character.isSpaceChar(char) &&
            !Character.isSurrogate(char) &&
            !Character.isISOControl(char)

    /**
     * 规范化自动提交使用的已知备用密码长度（非敏感 UX 元数据）。
     *
     * 仅 [PhraseInlineUnlockMode.PASSWORD] 且长度在 4–64 内时返回该长度；缺失、越界或模式不匹配
     * 时返回 null（退化为手动提交，不自动提交）。长度不参与密码校验，错误元数据不会绕过 KDF。
     * 长度口径与密码策略一致，为 Unicode 码点数（面板安全键盘仅 ASCII，Char 数与码点数相同）。
     *
     * @param mode 面板内解锁模式。
     * @param length 读取到的长度元数据（Unicode 码点数）；未知为 null。
     * @return 自动提交可用的长度；不可用时 null。
     */
    fun autoSubmitLengthFor(mode: PhraseInlineUnlockMode, length: Int?): Int? =
        length?.takeIf {
            mode == PhraseInlineUnlockMode.PASSWORD &&
                it in PhraseLimits.MIN_PASSWORD_LENGTH..PhraseLimits.MAX_PASSWORD_LENGTH
        }

    /**
     * 面板关闭时是否立即锁定加密会话。
     *
     * Activity 流程进行中（如指纹/管理页）必须跳过面板关闭锁定，避免取消刚准备的 pending
     * handle 或清掉解锁结果；其余情况严格跟随设置（默认 true），但“直到熄屏”模式禁用/忽略
     * 面板关闭锁定（只清理 UI 状态，保留解锁会话，与 [PhraseSessionLockPolicy] 一致）。
     *
     * @param lockOnPanelClose “关闭常用语面板后立即锁定”设置值。
     * @param internalFlowActive 是否有内部 Activity 流程/待恢复请求。
     * @param autoLockTimeout 当前“解锁后自动锁定”模式；默认 1 分钟以保持旧调用方行为，生产由
     * `PhraseWindow.onDetached` 传入设置页实时值。
     * @return true 表示需要 `lockAll()`。
     */
    fun shouldLockVaultOnPanelClose(
        lockOnPanelClose: Boolean,
        internalFlowActive: Boolean,
        autoLockTimeout: PhraseAutoLockTimeout = PhraseAutoLockTimeout.ONE_MINUTE,
    ): Boolean = !internalFlowActive &&
        PhraseSessionLockPolicy.effectiveLockOnPanelClose(lockOnPanelClose, autoLockTimeout)

    /**
     * 将冷却剩余毫秒转换为向上取整的秒数（用于“请在 N 秒后重试”文案）。
     *
     * @param remainingMs 剩余毫秒；非正数返回 0。
     * @return 不小于 0 的秒数。
     */
    fun cooldownSeconds(remainingMs: Long): Int {
        if (remainingMs <= 0L) return 0
        return ((remainingMs + 999L) / 1000L).coerceAtLeast(1L).toInt()
    }
}

/**
 * 面板内密码输入缓冲（固定上限、可显式清零）。
 *
 * 只保存 [PhraseLimits.MAX_PASSWORD_LENGTH] 个字符；[toString] 不包含密码内容，避免日志/异常
 * 泄漏。缓冲由调用方在取消、成功、失败、后台/锁屏/超时与卸载时调用 [clear]。
 *
 * @param maxLength 最大字符数，默认 [PhraseLimits.MAX_PASSWORD_LENGTH]（64）。
 */
class PhraseUnlockInputBuffer(
    private val maxLength: Int = PhraseLimits.MAX_PASSWORD_LENGTH,
) {
    init {
        require(maxLength > 0) { "maxLength must be positive" }
    }

    private val chars = CharArray(maxLength)
    private var length = 0

    /** 当前已输入字符数。 */
    val size: Int get() = length

    /** 缓冲是否为空。 */
    val isEmpty: Boolean get() = length == 0

    /**
     * 追加一个字符。
     *
     * 拒绝空白/控制/代理项字符与超过上限的输入；不修改已有内容。
     *
     * @param char 待追加字符。
     * @return true 表示已追加。
     */
    fun append(char: Char): Boolean {
        if (length >= maxLength) return false
        if (!PhraseInlineUnlockPolicy.acceptsPasswordChar(char)) return false
        chars[length] = char
        length += 1
        return true
    }

    /**
     * 删除最后一个字符并清零对应槽位。
     *
     * @return true 表示有字符被删除。
     */
    fun backspace(): Boolean {
        if (length == 0) return false
        length -= 1
        chars[length] = '\u0000'
        return true
    }

    /** 清零整个缓冲（覆盖所有槽位）。 */
    fun clear() {
        chars.fill('\u0000')
        length = 0
    }

    /**
     * 复制当前内容供提交使用；调用方负责在使用后清零返回值。
     *
     * @return 新分配的字符数组，长度为 [size]。
     */
    fun snapshot(): CharArray = chars.copyOf(length)

    /**
     * 与另一缓冲做常量时间长度+逐字符比较（不分配明文副本，不泄露内容）。
     *
     * 长度不同直接返回 false；长度相同则遍历所有位置（不提前退出）以避免基于内容差异的时序。
     *
     * @param other 另一密码输入缓冲（通常为空组设置密码的第一轮确认缓冲）。
     * @return true 表示长度与内容完全一致。
     */
    fun matches(other: PhraseUnlockInputBuffer): Boolean {
        if (length != other.length) return false
        var equal = true
        for (index in 0 until length) {
            if (chars[index] != other.chars[index]) {
                equal = false
            }
        }
        return equal
    }

    /**
     * 按密码策略校验当前缓冲（使用临时副本并在校验后清零）。
     *
     * @return 策略校验结果。
     */
    fun validate(): PhrasePasswordValidation {
        val copy = snapshot()
        try {
            return PhrasePasswordPolicy.validate(copy)
        } finally {
            copy.fill('\u0000')
        }
    }

    /** 仅输出长度，绝不输出密码字符。 */
    override fun toString(): String = "PhraseUnlockInputBuffer(size=$length)"
}

/**
 * 一次已通过本地策略校验、等待 vault 校验的面板内密码提交。
 *
 * 密码数组由控制器从缓冲复制并清零缓冲；调用方必须在 finally 中清零 [password]。
 * [toString] 对密码脱敏。
 *
 * @property attemptId 本次提交的代次；取消/切换/新提交后递增，用于忽略迟到结果。
 * @property groupId 目标加密分组 id。
 * @property mode 提交模式（[PhraseInlineUnlockMode.PASSWORD] 或 [PhraseInlineUnlockMode.SETUP_PASSWORD]）。
 * @property password 待校验密码副本（调用方负责清零）。
 */
class PhraseInlineUnlockSubmit(
    val attemptId: Long,
    val groupId: Long,
    val mode: PhraseInlineUnlockMode,
    val password: CharArray,
) {
    /** 不输出密码内容。 */
    override fun toString(): String =
        "PhraseInlineUnlockSubmit(attemptId=$attemptId, groupId=$groupId, mode=$mode, password=<redacted>)"
}

/**
 * 面板内解锁状态机（纯 JVM、无线程/协程依赖）。
 *
 * 负责输入缓冲、本地策略校验、提交代次与取消/迟到结果隔离，不直接访问 vault 或 UI：
 * - [open] 进入 [PhraseInlineUnlockState.Opening]，返回的 token 用于校验异步读取结果；
 * - [ready]/[failOpen] 完成解锁方式读取；
 * - [input]/[backspace]/[submit] 仅在密码模式、非提交、非冷却时生效；
 * - SETUP_PASSWORD 需要两轮输入：首轮通过本地策略后暂存到独立确认缓冲并进入 confirming 阶段，
 *   第二轮一致才生成提交；不一致则清空两轮缓冲、回到首轮并提示 Mismatch；
 * - [submit] 通过本地策略后复制密码并立即清空缓冲，生成新的 attemptId；
 * - [autoSubmitIfLengthReached] 在已知密码长度（非敏感 UX 元数据）或 SETUP 第二轮达到首轮长度时
 *   自动调用 [submit] 一次；前缀不触发、不设置失败提示，提交中/冷却/取消/切换分组不重复提交；
 * - [completeSuccess]/[completeFailure] 只接受当前代次与当前分组的结果，取消后的迟到结果被忽略；
 * - [cancel] 清零缓冲并使所有在途 token/attemptId 失效（用于取消/后台/锁屏/超时/卸载）。
 *
 * 线程：UI 与状态字段只在主线程读写（与 `PhraseWindow` 一致）。
 */
class PhraseInlineUnlockController {
    private val buffer = PhraseUnlockInputBuffer()

    /** SETUP_PASSWORD 首轮密码暂存（第二轮一致后才用于提交；取消/失败/不一致时清零）。 */
    private val setupPasswordBuffer = PhraseUnlockInputBuffer()
    private var current: PhraseInlineUnlockState = PhraseInlineUnlockState.Idle
    private var generation: Long = 0L

    /** 当前状态快照。 */
    fun state(): PhraseInlineUnlockState = current

    /** 是否处于面板内解锁流程（Opening/Ready/Failed）。 */
    fun isActive(): Boolean = current != PhraseInlineUnlockState.Idle

    /**
     * 开始一次面板内解锁（进入 Opening 并清零旧缓冲）。
     *
     * @param groupId 目标加密分组 id。
     * @return 本次打开的 token，供 [ready]/[failOpen] 校验。
     */
    fun open(groupId: Long): Long {
        generation += 1
        buffer.clear()
        setupPasswordBuffer.clear()
        current = PhraseInlineUnlockState.Opening(groupId)
        return generation
    }

    /**
     * 当前 Opening 仍属于 [token] 时取消它并回到 Idle（用于异步读取早退/超时兜底）。
     *
     * 与 [cancel] 不同：只在状态仍是同 token 的 Opening 时生效，不会误清新一轮打开/Ready；不返回
     * 分组 id（Opening 阶段没有已建立会话，调用方无需锁 vault）。
     *
     * @param token [open] 返回的 token。
     * @param groupId 目标分组 id。
     * @return true 表示已取消并回到 Idle。
     */
    fun cancelOpening(token: Long, groupId: Long): Boolean {
        if (token != generation) return false
        val opening = current as? PhraseInlineUnlockState.Opening ?: return false
        if (opening.groupId != groupId) return false
        buffer.clear()
        setupPasswordBuffer.clear()
        generation += 1
        current = PhraseInlineUnlockState.Idle
        return true
    }

    /**
     * 完成解锁方式读取并进入可交互状态。
     *
     * @param token [open] 返回的 token。
     * @param groupId 目标分组 id（必须与 Opening 一致）。
     * @param mode 交互模式。
     * @param failure 初始失败（如冷却中）；无则 null。
     * @param cooldownRemainingMs 初始冷却剩余毫秒。
     * @param fingerprintAvailable 是否显示指纹次要入口；默认仅按 [mode] 推导（仅 FINGERPRINT_ONLY），
     *   调用方必须依据 `passwordFallbackState` 传入（`CONFIGURED_FINGERPRINT` 也应为 true）。
     * @param expectedPasswordLength 已知备用密码长度（非敏感 UX 元数据）；仅 PASSWORD 模式且处于
     *   4–64 时生效，其他情况自动忽略为 null（退化为手动提交）。
     * @return true 表示已应用；token 过期或状态不匹配时返回 false 且不改变状态。
     */
    fun ready(
        token: Long,
        groupId: Long,
        mode: PhraseInlineUnlockMode,
        failure: PhraseInlineUnlockFailure? = null,
        cooldownRemainingMs: Long = 0L,
        fingerprintAvailable: Boolean = PhraseInlineUnlockPolicy.showsFingerprint(mode),
        expectedPasswordLength: Int? = null,
    ): Boolean {
        if (token != generation) return false
        val opening = current as? PhraseInlineUnlockState.Opening ?: return false
        if (opening.groupId != groupId) return false
        buffer.clear()
        setupPasswordBuffer.clear()
        current = PhraseInlineUnlockState.Ready(
            groupId = groupId,
            mode = mode,
            inputLength = 0,
            submitting = false,
            failure = failure,
            cooldownRemainingMs = cooldownRemainingMs.coerceAtLeast(0L),
            confirming = false,
            fingerprintAvailable = fingerprintAvailable,
            expectedPasswordLength =
                PhraseInlineUnlockPolicy.autoSubmitLengthFor(mode, expectedPasswordLength),
        )
        return true
    }

    /**
     * 读取解锁方式失败：进入 [PhraseInlineUnlockState.Failed]。
     *
     * @param token [open] 返回的 token。
     * @param groupId 目标分组 id。
     * @param failure 失败类别。
     * @return true 表示已应用；过期 token 返回 false。
     */
    fun failOpen(
        token: Long,
        groupId: Long,
        failure: PhraseInlineUnlockFailure,
    ): Boolean {
        if (token != generation) return false
        val opening = current as? PhraseInlineUnlockState.Opening ?: return false
        if (opening.groupId != groupId) return false
        buffer.clear()
        setupPasswordBuffer.clear()
        current = PhraseInlineUnlockState.Failed(groupId, failure)
        return true
    }

    /**
     * 追加一个输入字符；仅在可输入状态下生效，并清除旧的失败提示。
     *
     * @param char 待输入字符。
     * @return true 表示缓冲已变化。
     */
    fun input(char: Char): Boolean {
        val ready = current as? PhraseInlineUnlockState.Ready ?: return false
        if (!ready.passwordEntryEnabled || ready.submitting || ready.cooldownRemainingMs > 0L) {
            return false
        }
        if (!buffer.append(char)) return false
        current = ready.copy(inputLength = buffer.size, failure = null)
        return true
    }

    /**
     * 删除最后一个输入字符；仅在可输入状态下生效，并清除旧的失败提示。
     *
     * @return true 表示缓冲已变化。
     */
    fun backspace(): Boolean {
        val ready = current as? PhraseInlineUnlockState.Ready ?: return false
        if (!ready.passwordEntryEnabled || ready.submitting || ready.cooldownRemainingMs > 0L) {
            return false
        }
        if (!buffer.backspace()) return false
        current = ready.copy(inputLength = buffer.size, failure = null)
        return true
    }

    /**
     * 校验并开始一次密码提交（SETUP_PASSWORD 为两轮确认）。
     *
     * 空输入/本地策略失败只设置 failure 并返回 null（缓冲保留以便继续输入）。SETUP_PASSWORD：
     * - 首轮通过策略后把密码暂存到独立确认缓冲、清空当前输入并进入 confirming 阶段，返回 null；
     * - 第二轮再次通过策略后与首轮比较：不一致则清空两轮缓冲、回到首轮并设置 Mismatch 返回 null；
     *   一致则用第二轮内容作为密码并进入提交。
     *
     * PASSWORD 模式或 SETUP 第二轮一致后：复制密码、立即清空缓冲并进入 submitting 状态，返回的
     * attemptId 用于隔离迟到结果。PASSWORD 模式下若手动提交的缓冲长度与已知长度元数据不一致，
     * 会先解除自动提交（expectedPasswordLength 置空），避免过期/偏长元数据继续提示自动解锁。
     *
     * @return 待提交密码副本；需要确认/校验失败/不可提交时返回 null。
     */
    fun submit(): PhraseInlineUnlockSubmit? {
        var ready = current as? PhraseInlineUnlockState.Ready ?: return null
        if (!ready.passwordEntryEnabled || ready.submitting || ready.cooldownRemainingMs > 0L) {
            return null
        }
        if (buffer.isEmpty) {
            current = ready.copy(failure = PhraseInlineUnlockFailure.EmptyPassword)
            return null
        }
        when (val validation = buffer.validate()) {
            is PhrasePasswordValidation.Invalid -> {
                current = ready.copy(failure = PhraseInlineUnlockFailure.Invalid(validation.error))
                return null
            }

            PhrasePasswordValidation.Valid -> Unit
        }
        // 手动在非元数据长度提交：长度元数据可能过期/偏长/偏短，立即解除自动提交，避免 UI 继续
        // 提示“将自动解锁”。自动提交路径只会在缓冲长度恰好等于元数据长度时进入，天然不触发。
        if (ready.mode == PhraseInlineUnlockMode.PASSWORD &&
            ready.expectedPasswordLength != null &&
            buffer.size != ready.expectedPasswordLength
        ) {
            ready = ready.copy(expectedPasswordLength = null)
        }
        if (ready.mode == PhraseInlineUnlockMode.SETUP_PASSWORD) {
            if (!ready.confirming) {
                // 第一轮：暂存副本到独立确认缓冲，清空当前输入并进入“再次输入”阶段。
                setupPasswordBuffer.clear()
                val firstCopy = buffer.snapshot()
                try {
                    firstCopy.forEach { char -> setupPasswordBuffer.append(char) }
                } finally {
                    firstCopy.fill('\u0000')
                }
                buffer.clear()
                current = ready.copy(
                    inputLength = 0,
                    confirming = true,
                    failure = null,
                )
                return null
            }
            // 第二轮：必须与首轮完全一致；不一致清空两轮并回到首轮重试。
            if (!setupPasswordBuffer.matches(buffer)) {
                buffer.clear()
                setupPasswordBuffer.clear()
                current = ready.copy(
                    inputLength = 0,
                    confirming = false,
                    failure = PhraseInlineUnlockFailure.Mismatch,
                )
                return null
            }
            val password = buffer.snapshot()
            buffer.clear()
            setupPasswordBuffer.clear()
            generation += 1
            val attemptId = generation
            current = ready.copy(
                inputLength = 0,
                submitting = true,
                confirming = false,
                failure = null,
            )
            return PhraseInlineUnlockSubmit(
                attemptId = attemptId,
                groupId = ready.groupId,
                mode = ready.mode,
                password = password,
            )
        }
        val password = buffer.snapshot()
        buffer.clear()
        generation += 1
        val attemptId = generation
        current = ready.copy(inputLength = 0, submitting = true, confirming = false, failure = null)
        return PhraseInlineUnlockSubmit(
            attemptId = attemptId,
            groupId = ready.groupId,
            mode = ready.mode,
            password = password,
        )
    }

    /**
     * 输入后检查是否达到已知长度并在此时自动提交（仅一次，不重复触发 KDF/失败计数）。
     *
     * 触发条件（全部满足才动作）：
     * - 状态为 [PhraseInlineUnlockState.Ready]、允许密码输入、未提交且不在冷却；
     * - PASSWORD 模式：已通过 [PhraseInlineUnlockPolicy.autoSubmitLengthFor] 校验的已知长度，
     *   且缓冲字符数**恰好等于**该长度；
     * - SETUP_PASSWORD 模式的第二轮（`confirming == true`）：缓冲字符数恰好等于首轮长度
     *   （沿用 [submit] 的常量时间比较；一致才提交，不一致清空两轮并回到首轮提示 Mismatch）；
     * - 首轮 SETUP、旧密码无长度元数据、仅指纹模式一律返回 null（仍由用户手动点“解锁”/“下一步”）。
     *
     * 达到长度前的前缀不会调用 [submit]，不会设置失败提示或计一次失败。触发后交给 [submit]
     * 进入 `submitting`/清空缓冲；因此重复调用本方法或继续输入都不会再次提交。提交失败后
     * [completeFailure] 会解除自动提交（元数据偏短时不会反复自动提交错误前缀），手动提交长度与
     * 元数据不一致时 [submit] 也会解除；成功解锁后由 vault 重新记录长度自愈。
     *
     * @return 自动生成的待提交密码；未触发或自动比较不一致时返回 null。
     */
    fun autoSubmitIfLengthReached(): PhraseInlineUnlockSubmit? {
        val ready = current as? PhraseInlineUnlockState.Ready ?: return null
        if (!ready.passwordEntryEnabled || ready.submitting || ready.cooldownRemainingMs > 0L) {
            return null
        }
        val targetLength = when (ready.mode) {
            PhraseInlineUnlockMode.PASSWORD -> {
                if (!ready.autoSubmitArmed) return null
                ready.expectedPasswordLength ?: return null
            }

            PhraseInlineUnlockMode.SETUP_PASSWORD -> {
                if (!ready.confirming) return null
                setupPasswordBuffer.size
            }

            PhraseInlineUnlockMode.FINGERPRINT_ONLY -> return null
        }
        if (targetLength < PhraseLimits.MIN_PASSWORD_LENGTH || buffer.size != targetLength) {
            return null
        }
        return submit()
    }

    /**
     * 标记当前提交成功并回到 [PhraseInlineUnlockState.Idle]。
     *
     * @param groupId 提交时的分组 id。
     * @param attemptId [submit] 返回的代次。
     * @return true 表示结果被接受；取消/切换后的迟到结果返回 false 且不改变状态。
     */
    fun completeSuccess(groupId: Long, attemptId: Long): Boolean {
        val ready = current as? PhraseInlineUnlockState.Ready ?: return false
        if (!ready.submitting || ready.groupId != groupId || attemptId != generation) return false
        buffer.clear()
        setupPasswordBuffer.clear()
        generation += 1
        current = PhraseInlineUnlockState.Idle
        return true
    }

    /**
     * 标记当前提交失败并显示错误；缓冲保持为空（密码未保留）。
     *
     * 任何提交失败都会解除已知长度的自动提交（将 [PhraseInlineUnlockState.Ready.expectedPasswordLength]
     * 置空）：偏短/过期元数据导致自动提交错误前缀后，不会在缓冲清空后再次达到该长度又自动提交，
     * 用户可继续输入完整密码手动解锁；成功解锁后由 `PhraseVaultManager` 重新记录真实长度自愈。
     *
     * @param groupId 提交时的分组 id。
     * @param attemptId [submit] 返回的代次。
     * @param failure 失败类别。
     * @param cooldownRemainingMs 冷却剩余毫秒（无冷却为 0）。
     * @return true 表示结果被接受；迟到结果返回 false。
     */
    fun completeFailure(
        groupId: Long,
        attemptId: Long,
        failure: PhraseInlineUnlockFailure,
        cooldownRemainingMs: Long = 0L,
    ): Boolean {
        val ready = current as? PhraseInlineUnlockState.Ready ?: return false
        if (!ready.submitting || ready.groupId != groupId || attemptId != generation) return false
        setupPasswordBuffer.clear()
        current = ready.copy(
            inputLength = 0,
            submitting = false,
            confirming = false,
            failure = failure,
            cooldownRemainingMs = cooldownRemainingMs.coerceAtLeast(0L),
            expectedPasswordLength = null,
        )
        return true
    }

    /**
     * 更新冷却剩余时间（由 UI 轮询节流状态时调用）。
     *
     * 冷却大于 0 时设置/刷新 [PhraseInlineUnlockFailure.Cooldown] 并禁止输入；归零时清除冷却
     * 失败提示并允许重新输入。
     *
     * @param groupId 目标分组 id。
     * @param remainingMs 节流状态给出的剩余毫秒。
     * @return true 表示状态已更新；非 Ready、分组不匹配或正在提交时返回 false。
     */
    fun setCooldown(groupId: Long, remainingMs: Long): Boolean {
        val ready = current as? PhraseInlineUnlockState.Ready ?: return false
        if (ready.groupId != groupId || ready.submitting) return false
        val remaining = remainingMs.coerceAtLeast(0L)
        if (remaining > 0L) {
            current = ready.copy(
                cooldownRemainingMs = remaining,
                failure = PhraseInlineUnlockFailure.Cooldown(remaining),
            )
        } else {
            val failure = if (ready.failure is PhraseInlineUnlockFailure.Cooldown) {
                null
            } else {
                ready.failure
            }
            current = ready.copy(cooldownRemainingMs = 0L, failure = failure)
        }
        return true
    }

    /**
     * 取消面板内解锁：清零缓冲、递增代次使在途结果失效并回到 Idle。
     *
     * @return 被取消状态关联的分组 id；原本 Idle 时返回 null（调用方据此决定是否锁定该分组）。
     */
    fun cancel(): Long? {
        val groupId = current.groupId
        buffer.clear()
        setupPasswordBuffer.clear()
        generation += 1
        current = PhraseInlineUnlockState.Idle
        return groupId
    }
}
