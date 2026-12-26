package com.lcr.instasaver

import android.os.SystemClock

/** 계정 보호: 요청 사이에 간격을 두고, 막혔다는 응답이 오면 바로 멈춘다 */
object Guard {
    private const val GAP_MS = 1500L
    private var last = 0L

    enum class Verdict { OK, LOGIN, LIMITED, CHECKPOINT }

    /** 응답 해석 (순수 함수) */
    fun judge(code: Int, location: String, body: String): Verdict {
        fun has(vararg k: String) = k.any { body.contains("\"$it\"") }
        return when {
            has("checkpoint_required", "challenge_required", "checkpoint_url") || location.contains("challenge") || location.contains("checkpoint") -> Verdict.CHECKPOINT
            code == 401 || location.contains("accounts/login") || (code !in 200..299 && has("login_required")) || Regex("\"require_login\"\\s*:\\s*true").containsMatchIn(body) -> Verdict.LOGIN
            code == 429 || has("feedback_required") || code in 300..399 -> Verdict.LIMITED
            else -> Verdict.OK
        }
    }

    fun inspect(code: Int, location: String, body: String) {
        when (judge(code, location, body)) {
            Verdict.OK -> return
            Verdict.LOGIN -> throw LoginRequiredException()
            Verdict.LIMITED -> blocked = "인스타그램이 요청을 막았어요 (HTTP $code)"
            Verdict.CHECKPOINT -> { verify = true; blocked = "인스타그램이 본인 확인을 요구했어요\n아래 버튼에서 확인을 마치고 뒤로 가면 다시 시도해요" }
        }
        check()
    }

    /** 막힌 뒤에는 이번 다운로드에서 더 요청하지 않는다 */
    @Volatile private var blocked: String? = null
    @Volatile private var verify = false
    fun check() { blocked?.let { throw BlockedException(it, verify) } }

    /** 사용자가 새로 받기를 누르면 다시 시도 */
    fun reset() { blocked = null; verify = false }

    /** 요청 사이 최소 간격 */
    @Synchronized fun pace() {
        val wait = last + GAP_MS - SystemClock.elapsedRealtime()
        if (last != 0L && wait > 0) Thread.sleep(wait)
        last = SystemClock.elapsedRealtime()
    }
}
