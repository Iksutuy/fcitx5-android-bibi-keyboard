/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

import org.junit.runner.RunWith
import org.junit.runners.Suite

/**
 * `InputSessionTargetTest` 的 CI 入口套件。
 *
 * 背景：CI 的 `--tests "*Phrase*Test*"` 按全限定类名匹配，`InputSessionTargetTest` 类名不含
 * `Phrase`（仅所在包为小写 `phrase`），可能不会被该过滤选中；本套件类名匹配过滤并显式运行
 * [InputSessionTargetTest] 全部用例，保证输入会话目标身份测试进入 PR CI。
 *
 * 不包含任何测试逻辑；新增目标测试请加入 [InputSessionTargetTest]。
 */
@RunWith(Suite::class)
@Suite.SuiteClasses(InputSessionTargetTest::class)
class PhraseInputSessionTargetTest
