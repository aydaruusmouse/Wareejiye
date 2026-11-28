package com.hage.system.ussd

object BalanceUiContract {
    const val ACTION_BALANCE_UPDATE = "com.hage.system.ussd.ACTION_BALANCE_UPDATE"
    const val EXTRA_BALANCE_PLAIN = "balance_plain"

    /** Foreground monitor is executing USSD (show running overlay). */
    const val ACTION_USSD_BUSY = "com.hage.system.ussd.ACTION_USSD_BUSY"
    const val EXTRA_BUSY = "busy"

    /** One interactive step finished (opener + index + result text). */
    const val ACTION_USSD_STEP = "com.hage.system.ussd.ACTION_USSD_STEP"
    const val EXTRA_STEP_INDEX = "step_index"
    const val EXTRA_RESULT_IS_FAILURE = "result_is_failure"
    const val EXTRA_STEP_BODY = "step_body"
    const val EXTRA_REQUEST_OPENER = "request_opener"
    const val EXTRA_SIM_LABEL = "sim_label"
}
