/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

/**
 * 常用语数据层的长度与元数据版本边界常量。
 *
 * 文本长度上限由 [PhraseValidator] 按 Unicode 码点计数（避免 emoji 等补充平面字符因
 * UTF-16 代理对被重复计数）；版本常量只描述存储元数据的合法取值，不包含加解密算法参数。
 * 本对象只包含编译期常量，无状态，可在任意线程读取。
 */
object PhraseLimits {
    /** 标题去除首尾空白后的最小长度（Unicode 码点）。 */
    const val MIN_TITLE_LENGTH = 1

    /** 标题去除首尾空白后的最大长度（Unicode 码点）。 */
    const val MAX_TITLE_LENGTH = 120

    /** 内容按原始文本计数的最小长度（Unicode 码点）；纯空白另行拒绝。 */
    const val MIN_CONTENT_LENGTH = 1

    /** 内容按原始文本计数的最大长度（Unicode 码点）。 */
    const val MAX_CONTENT_LENGTH = 8192

    /** 分组名去除首尾空白后的最小长度（Unicode 码点）。 */
    const val MIN_GROUP_NAME_LENGTH = 1

    /** 分组名去除首尾空白后的最大长度（Unicode 码点）。 */
    const val MAX_GROUP_NAME_LENGTH = 40

    /** 加密条目 `cryptoVersion` 的最小合法值；由 PhraseVaultManager 生成并写入。 */
    const val MIN_CRYPTO_VERSION = 1

    /** 分组密钥版本初始值：表示尚未生成/包装 DEK。 */
    const val INITIAL_KEY_VERSION = 0

    /** 首次包装 DEK 后 `keyVersion` 的最小合法值。 */
    const val MIN_KEY_VERSION = 1

    /** 备用密码最小长度（Unicode 码点），避免用户设置过短密码。 */
    const val MIN_PASSWORD_LENGTH = 4

    /** 备用密码最大长度（Unicode 码点），限制 KDF 输入规模。 */
    const val MAX_PASSWORD_LENGTH = 64

    /** 密码 KDF 随机盐长度（字节，128-bit）。 */
    const val PASSWORD_SALT_SIZE_BYTES = 16

    /** 密码 KDF 允许的最小迭代次数（仅用于兼容/测试；新写入使用 [DEFAULT_PASSWORD_ITERATIONS]）。 */
    const val MIN_PASSWORD_ITERATIONS = 10_000

    /** 密码 KDF 允许的最大迭代次数，防止被篡改的数据库触发过长 KDF（拒绝服务）。 */
    const val MAX_PASSWORD_ITERATIONS = 1_000_000

    /**
     * 新写入密码包装时使用的默认 PBKDF2-HMAC-SHA256 迭代次数。
     *
     * 取值在低端设备解锁延迟与离线暴力成本之间折中；实际迭代次数写入数据库，升级时可通过
     * 重新设置备用密码提高。4 位数字密码的离线暴力风险仍由密码熵决定，不能仅靠迭代次数弥补。
     */
    const val DEFAULT_PASSWORD_ITERATIONS = 210_000
}
