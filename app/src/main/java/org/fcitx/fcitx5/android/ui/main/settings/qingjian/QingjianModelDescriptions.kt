/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.fcitx.fcitx5.android.ui.main.settings.qingjian

import android.content.Context
import android.text.format.Formatter
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.qingjian.QingjianModel

/**
 * Stable-ID descriptions shown on every Qingjian model row and in the test-help dialog.
 *
 * Model rows must always keep purpose, download size and input limits; the current download or
 * selection state is only a short prefix ([rowSummary]) and never replaces the description.
 */
object QingjianModelDescriptions {
    data class Description(
        val purposeRes: Int,
        val limitsRes: Int,
        val helpRes: Int,
    )

    private val descriptions: Map<String, Description> = mapOf(
        "hanzhang-tongbian" to Description(
            purposeRes = R.string.qingjian_model_purpose_hanzhang_tongbian,
            limitsRes = R.string.qingjian_model_limits_hanzhang_tongbian,
            helpRes = R.string.qingjian_model_help_hanzhang_tongbian,
        ),
        "zhiyi-feather" to Description(
            purposeRes = R.string.qingjian_model_purpose_zhiyi_feather,
            limitsRes = R.string.qingjian_model_limits_zhiyi_feather,
            helpRes = R.string.qingjian_model_help_zhiyi_feather,
        ),
        "zhiyi-flash" to Description(
            purposeRes = R.string.qingjian_model_purpose_zhiyi_flash,
            limitsRes = R.string.qingjian_model_limits_zhiyi_flash,
            helpRes = R.string.qingjian_model_help_zhiyi_flash,
        ),
        "zhiyi-pumpkin" to Description(
            purposeRes = R.string.qingjian_model_purpose_zhiyi_pumpkin,
            limitsRes = R.string.qingjian_model_limits_zhiyi_pumpkin,
            helpRes = R.string.qingjian_model_help_zhiyi_pumpkin,
        ),
    )

    val ids: Set<String> = descriptions.keys

    /** All string resources this object renders, for locale completeness tests. */
    val requiredStringResIds: Set<Int> = mutableSetOf<Int>().apply {
        for (description in descriptions.values) {
            add(description.purposeRes)
            add(description.limitsRes)
            add(description.helpRes)
        }
        add(R.string.qingjian_model_unknown_purpose)
        add(R.string.qingjian_model_unknown_limits)
        add(R.string.qingjian_model_unknown_help)
        add(R.string.qingjian_model_row_summary)
        add(R.string.qingjian_models_size)
        add(R.string.qingjian_model_help_message)
        add(R.string.qingjian_model_help_entry)
        add(R.string.qingjian_model_help_footer)
    }

    fun descriptionFor(id: String): Description? = descriptions[id]

    fun purposeRes(id: String): Int =
        descriptionFor(id)?.purposeRes ?: R.string.qingjian_model_unknown_purpose

    fun limitsRes(id: String): Int =
        descriptionFor(id)?.limitsRes ?: R.string.qingjian_model_unknown_limits

    fun helpRes(id: String): Int =
        descriptionFor(id)?.helpRes ?: R.string.qingjian_model_unknown_help

    /**
     * Row text: short status prefix followed by purpose, download size and limits, so no
     * installed/selected/downloading/failed/cancelled state can hide the model description.
     */
    fun rowSummary(context: Context, model: QingjianModel, status: String): String =
        context.getString(
            R.string.qingjian_model_row_summary,
            status,
            context.getString(purposeRes(model.id)),
            context.getString(
                R.string.qingjian_models_size,
                Formatter.formatShortFileSize(context, model.bytes),
            ),
            context.getString(limitsRes(model.id)),
        )

    fun helpEntry(context: Context, model: QingjianModel): String =
        context.getString(
            R.string.qingjian_model_help_entry,
            model.title,
            context.getString(
                R.string.qingjian_models_size,
                Formatter.formatShortFileSize(context, model.bytes),
            ),
            context.getString(purposeRes(model.id)),
            context.getString(limitsRes(model.id)),
            context.getString(helpRes(model.id)),
        )

    fun helpMessage(context: Context, catalog: List<QingjianModel>): String = buildString {
        append(context.getString(R.string.qingjian_model_help_message))
        for (model in catalog) {
            append("\n\n")
            append(helpEntry(context, model))
        }
        append("\n\n")
        append(context.getString(R.string.qingjian_model_help_footer))
    }
}
