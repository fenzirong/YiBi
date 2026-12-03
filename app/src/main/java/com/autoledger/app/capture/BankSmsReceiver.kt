package com.autoledger.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.autoledger.app.AutoLedgerApp
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.RawPaymentEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Capture channel 2: bank debit / credit alerts delivered by SMS.
 *
 * The receiver only does the cheap, synchronous work (decode the PDU list, glue multipart bodies).
 * Parsing and persistence run on [scope] while `goAsync()` keeps the broadcast alive.
 */
class BankSmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        val smsIntent = intent ?: return
        if (smsIntent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(smsIntent)
        }.getOrNull() ?: return
        if (messages.isEmpty()) return

        // A long alert arrives as several SmsMessage rows from the same sender. Concatenating them
        // per sender first is what keeps "…尾号3721" and "…19.90元" in one parseable body.
        val bodies = LinkedHashMap<String, StringBuilder>()
        var capturedAt = 0L
        messages.forEach { message ->
            val sender = message?.originatingAddress?.trim().orEmpty()
            if (sender.isEmpty()) return@forEach
            val body = message.displayMessageBody ?: message.messageBody ?: return@forEach
            bodies.getOrPut(sender) { StringBuilder() }.append(body)
            if (capturedAt == 0L && message.timestampMillis > 0L) {
                capturedAt = message.timestampMillis
            }
        }
        if (bodies.isEmpty()) return

        val handler = AutoLedgerApp.instance?.containerOrNull()?.autoRecordHandler ?: return
        val timestamp = if (capturedAt > 0L) capturedAt else System.currentTimeMillis()
        val pendingResult = goAsync()

        scope.launch {
            try {
                bodies.forEach { (sender, builder) ->
                    val body = builder.toString().trim()
                    if (body.isEmpty()) return@forEach
                    if (!BankSenders.isBankAlert(sender, body)) return@forEach
                    val event = RawPaymentEvent(
                        source = CaptureSource.SMS,
                        packageName = null,
                        sender = sender,
                        title = BankSenders.titleOf(body, sender),
                        content = body,
                        timestamp = timestamp
                    )
                    runCatching { handler.handleRawEvent(event) }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        /** Process-wide worker for the short post-receive job. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/**
 * Recognises bank alert senders and bodies.
 *
 * Two independent signals are accepted on their own, mirroring real devices: some banks send from a
 * `955xx` service number with a bare body, others from a `1069…` gateway that always carries a
 * `【银行名】` bracket header.
 */
internal object BankSenders {

    /** Classic 5-digit service numbers (95588 ICBC, 95555 CMB, 95533 CCB, …). */
    private val SHORT_CODES: Set<String> = setOf(
        "95588", // 工商银行
        "95555", // 招商银行
        "95533", // 建设银行
        "95599", // 农业银行
        "95566", // 中国银行
        "95559", // 交通银行
        "95580", // 邮储银行
        "95568", // 民生银行
        "95561", // 兴业银行
        "95558", // 中信银行
        "95528", // 浦发银行
        "95508", // 广发银行
        "95511", // 平安银行
        "95595", // 光大银行
        "95577", // 华夏银行
        "95516", // 中国银联
        "95551", // 银联商务
        "95501"  // 平安银行备用号
    )

    /** Gateway prefixes used by bank notification aggregators. */
    private val GATEWAY_PREFIXES = listOf("1069", "1068", "1065", "1066")

    /** Bank names as they appear in the `【…】` header of an alert. */
    private val BANK_MARKERS = listOf(
        "工商银行", "中国工商银行",
        "农业银行", "中国农业银行",
        "建设银行", "中国建设银行",
        "招商银行",
        "中国银行",
        "交通银行",
        "邮储银行", "邮政储蓄",
        "民生银行",
        "兴业银行",
        "中信银行",
        "浦发银行", "上海浦东发展银行",
        "广发银行",
        "平安银行",
        "光大银行",
        "华夏银行",
        "银联", "云闪付"
    )

    private val BRACKET_HEADER = Regex("【([^】]{1,20})】")

    /** Digits only, with the `+86` country code and punctuation stripped. */
    fun normalizeSender(raw: String?): String {
        val digits = raw.orEmpty().filter { it.isDigit() }
        return if (digits.length > 10 && digits.startsWith("86")) digits.substring(2) else digits
    }

    /** True for `955xx` service numbers and `1069…` aggregator gateways. */
    fun isBankSender(rawSender: String?): Boolean {
        val digits = normalizeSender(rawSender)
        if (digits.isEmpty()) return false
        if (digits in SHORT_CODES) return true
        if (digits.length == 5 && digits.startsWith("95")) return true
        return GATEWAY_PREFIXES.any { prefix -> digits.startsWith(prefix) }
    }

    /** True when the body names a bank, e.g. `【建设银行】您账户2266…`. */
    fun hasBankMarker(body: String): Boolean = BANK_MARKERS.any { body.contains(it) }

    /** Sender *or* body must look like a bank alert. */
    fun isBankAlert(sender: String?, body: String): Boolean =
        isBankSender(sender) || hasBankMarker(body)

    /** `【招商银行】您尾号…` -> `招商银行`; otherwise the sender address. */
    fun titleOf(body: String, sender: String?): String {
        val header = BRACKET_HEADER.find(body)?.groupValues?.getOrNull(1)?.trim()
        if (!header.isNullOrEmpty()) return header
        val normalized = sender?.trim().orEmpty()
        return if (normalized.isEmpty()) "银行短信" else normalized
    }
}
