/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.phrase.PhraseError

/**
 * 把常用语数据层错误码映射到本地化字符串资源。
 *
 * 仅包含错误码到资源 id 的稳定映射，不读取异常 message；数据层错误码不携带用户输入，
 * 界面展示的文案不包含标题、内容、密文或密钥。所有错误码均有映射，未知/内部错误落到通用提示。
 */
object PhraseErrorMessages {

    /**
     * 取错误码对应的用户提示资源 id。
     *
     * @param error 数据层错误码。
     * @return `strings.xml` 中的字符串资源 id（values 与 values-zh-rCN 均已定义）。
     */
    @StringRes
    fun stringRes(error: PhraseError): Int = when (error) {
        PhraseError.EmptyTitle -> R.string.phrase_error_title_empty
        PhraseError.TitleTooLong -> R.string.phrase_error_title_too_long
        PhraseError.EmptyContent -> R.string.phrase_error_content_empty
        PhraseError.ContentTooLong -> R.string.phrase_error_content_too_long
        PhraseError.GroupNameEmpty -> R.string.phrase_error_group_name_empty
        PhraseError.GroupNameTooLong -> R.string.phrase_error_group_name_too_long
        PhraseError.DuplicateGroupName -> R.string.phrase_error_group_name_duplicate
        PhraseError.GroupNotFound -> R.string.phrase_error_group_not_found
        PhraseError.EncryptedGroupProtected -> R.string.phrase_error_encrypted_group_protected
        PhraseError.GroupNotPlain -> R.string.phrase_error_group_not_plain
        PhraseError.GroupNotEncrypted -> R.string.phrase_error_group_not_encrypted
        PhraseError.EntryNotFound -> R.string.phrase_error_entry_not_found
        PhraseError.EntryNotPlain -> R.string.phrase_error_entry_not_plain
        PhraseError.EntryNotEncrypted -> R.string.phrase_error_entry_not_encrypted
        PhraseError.InvalidUid,
        PhraseError.InvalidPayload,
        PhraseError.InvalidNonce,
        PhraseError.InvalidCryptoVersion,
        PhraseError.InvalidWrappedDek,
        PhraseError.InvalidWrapNonce,
        PhraseError.InvalidKeyVersion,
        PhraseError.InvalidPasswordSalt,
        PhraseError.InvalidPasswordIterations,
        PhraseError.KeyStateMismatch,
        PhraseError.MultipleEncryptedGroups -> R.string.phrase_error_internal
    }
}
