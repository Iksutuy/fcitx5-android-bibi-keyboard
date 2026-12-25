/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

/**
 * 常用语数据层的机器可判定错误码。
 *
 * UI 必须根据错误码映射本地化字符串（`strings.xml`），不得直接显示 [PhraseException.message]；
 * 数据层异常信息不包含用户标题、内容、分组名、密文或密钥。
 */
enum class PhraseError {
    /** 标题为空或只包含空白。 */
    EmptyTitle,

    /** 标题去除首尾空白后超过 [PhraseLimits.MAX_TITLE_LENGTH] 个 Unicode 码点。 */
    TitleTooLong,

    /** 内容为空或只包含空白。 */
    EmptyContent,

    /** 内容超过 [PhraseLimits.MAX_CONTENT_LENGTH] 个 Unicode 码点。 */
    ContentTooLong,

    /** 分组名为空或只包含空白。 */
    GroupNameEmpty,

    /** 分组名去除首尾空白后超过 [PhraseLimits.MAX_GROUP_NAME_LENGTH] 个 Unicode 码点。 */
    GroupNameTooLong,

    /** 分组名（trim 后不区分大小写）与已有分组重复，或普通组冒用了加密组名。 */
    DuplicateGroupName,

    /** 目标分组不存在。 */
    GroupNotFound,

    /** 试图改名或删除固定加密分组。 */
    EncryptedGroupProtected,

    /** 对加密分组执行仅允许普通分组的操作（例如新增明文条目）。 */
    GroupNotPlain,

    /** 对普通分组执行仅允许加密分组的操作（例如读取包装密钥或新增密文条目）。 */
    GroupNotEncrypted,

    /** 目标条目不存在。 */
    EntryNotFound,

    /** 对加密条目执行仅允许普通条目的操作，或条目存储形态不是明文条目。 */
    EntryNotPlain,

    /** 对普通条目执行仅允许加密条目的操作，或条目存储形态不是密文条目。 */
    EntryNotEncrypted,

    /** 加密条目的 uid 为空或只包含空白。 */
    InvalidUid,

    /** 加密条目的密文 payload 为空。 */
    InvalidPayload,

    /** 加密条目的 nonce 为空。 */
    InvalidNonce,

    /** 加密条目 cryptoVersion 小于 [PhraseLimits.MIN_CRYPTO_VERSION]。 */
    InvalidCryptoVersion,

    /** 包装后的 DEK 为空。 */
    InvalidWrappedDek,

    /** 包装 DEK 使用的 wrapNonce 为空。 */
    InvalidWrapNonce,

    /** keyVersion 小于 [PhraseLimits.MIN_KEY_VERSION]，或试图覆盖/降级已有包装密钥版本。 */
    InvalidKeyVersion,

    /** 密码 KDF 盐长度不是 [PhraseLimits.PASSWORD_SALT_SIZE_BYTES] 字节。 */
    InvalidPasswordSalt,

    /** 密码 KDF 迭代次数不在 [PhraseLimits.MIN_PASSWORD_ITERATIONS]..[PhraseLimits.MAX_PASSWORD_ITERATIONS] 范围。 */
    InvalidPasswordIterations,

    /** 加密分组的包装密钥元数据不完整、版本非法，或在已有条目时试图首次包装 DEK。 */
    KeyStateMismatch,

    /** 数据库中出现了不止一个加密分组，违反固定唯一加密组的约束（fail-closed）。 */
    MultipleEncryptedGroups,
}

/**
 * 常用语数据层校验或策略失败异常。
 *
 * @property error 机器可判定的错误码；UI 应据此映射本地化文案。
 * @param error 失败原因。
 * @param message 仅供日志/调试的简短描述，默认只包含错误码名称，不包含用户输入或密文。
 */
class PhraseException(
    val error: PhraseError,
    message: String = "Phrase operation failed: ${error.name}",
) : Exception(message)

/**
 * 常用语输入校验结果。
 *
 * @param T 校验成功后的规范化文本类型。
 */
sealed interface PhraseValidationResult<out T> {
    /**
     * 校验通过。
     *
     * @property value 规范化后的文本：标题与分组名已 trim，内容保持原样。
     */
    data class Valid<T>(val value: T) : PhraseValidationResult<T>

    /**
     * 校验失败。
     *
     * @property error 具体失败原因。
     */
    data class Invalid(val error: PhraseError) : PhraseValidationResult<Nothing>
}

/**
 * 常用语纯逻辑校验器。
 *
 * 不依赖 Android API、无状态、线程安全；仓储层与后续 UI 层必须共用这里的规范化规则，
 * 避免在点击回调中重复实现 trim/长度判断。
 *
 * 计数规则：除特别说明外均按 Unicode 码点（`codePointCount`）计数，因此一个中文或
 * 单个 emoji 都计 1 个字符。标题与分组名先 trim 再校验长度并返回 trim 后的值；
 * 内容不做 trim（避免改动密码/短语首尾空白），只拒绝纯空白并按原始文本计数。
 */
object PhraseValidator {
    /**
     * 校验并规范化分组名：trim 后长度必须为
     * [PhraseLimits.MIN_GROUP_NAME_LENGTH]..[PhraseLimits.MAX_GROUP_NAME_LENGTH] 个 Unicode 码点。
     *
     * @param raw 用户输入的原始分组名。
     * @return 校验通过时返回 [PhraseValidationResult.Valid]（携带 trim 后的组名）；
     * 空白返回 [PhraseError.GroupNameEmpty]，超长返回 [PhraseError.GroupNameTooLong]。
     * @throws 不抛出异常。
     */
    fun validateGroupName(raw: String): PhraseValidationResult<String> =
        validateTrimmed(
            raw = raw,
            minLength = PhraseLimits.MIN_GROUP_NAME_LENGTH,
            maxLength = PhraseLimits.MAX_GROUP_NAME_LENGTH,
            emptyError = PhraseError.GroupNameEmpty,
            tooLongError = PhraseError.GroupNameTooLong,
        )

    /**
     * 校验并规范化标题：trim 后长度必须为
     * [PhraseLimits.MIN_TITLE_LENGTH]..[PhraseLimits.MAX_TITLE_LENGTH] 个 Unicode 码点。
     *
     * @param raw 用户输入的原始标题。
     * @return 校验通过时返回 [PhraseValidationResult.Valid]（携带 trim 后的标题）；
     * 空白返回 [PhraseError.EmptyTitle]，超长返回 [PhraseError.TitleTooLong]。
     * @throws 不抛出异常。
     */
    fun validateTitle(raw: String): PhraseValidationResult<String> =
        validateTrimmed(
            raw = raw,
            minLength = PhraseLimits.MIN_TITLE_LENGTH,
            maxLength = PhraseLimits.MAX_TITLE_LENGTH,
            emptyError = PhraseError.EmptyTitle,
            tooLongError = PhraseError.TitleTooLong,
        )

    /**
     * 校验内容：必须非纯空白，且原始文本长度为
     * [PhraseLimits.MIN_CONTENT_LENGTH]..[PhraseLimits.MAX_CONTENT_LENGTH] 个 Unicode 码点。
     * 内容不会被 trim，首尾空白与换行原样保留并计入长度。
     *
     * @param raw 用户输入的原始内容。
     * @return 校验通过时返回 [PhraseValidationResult.Valid]（携带原文）；
     * 空白返回 [PhraseError.EmptyContent]，超长返回 [PhraseError.ContentTooLong]。
     * @throws 不抛出异常。
     */
    fun validateContent(raw: String): PhraseValidationResult<String> {
        if (raw.isBlank() || raw.codePointCount(0, raw.length) < PhraseLimits.MIN_CONTENT_LENGTH) {
            return PhraseValidationResult.Invalid(PhraseError.EmptyContent)
        }
        if (raw.codePointCount(0, raw.length) > PhraseLimits.MAX_CONTENT_LENGTH) {
            return PhraseValidationResult.Invalid(PhraseError.ContentTooLong)
        }
        return PhraseValidationResult.Valid(raw)
    }

    /**
     * 按统一的 trim 与码点计数规则校验标题/分组名。
     *
     * @param raw 原始输入。
     * @param minLength 最小码点数。
     * @param maxLength 最大码点数。
     * @param emptyError 长度低于下限时返回的错误码。
     * @param tooLongError 长度高于上限时返回的错误码。
     * @return 通过时携带 trim 后的文本，否则携带对应错误码。
     */
    private fun validateTrimmed(
        raw: String,
        minLength: Int,
        maxLength: Int,
        emptyError: PhraseError,
        tooLongError: PhraseError,
    ): PhraseValidationResult<String> {
        val trimmed = raw.trim()
        val length = trimmed.codePointCount(0, trimmed.length)
        if (length < minLength) {
            return PhraseValidationResult.Invalid(emptyError)
        }
        if (length > maxLength) {
            return PhraseValidationResult.Invalid(tooLongError)
        }
        return PhraseValidationResult.Valid(trimmed)
    }
}
