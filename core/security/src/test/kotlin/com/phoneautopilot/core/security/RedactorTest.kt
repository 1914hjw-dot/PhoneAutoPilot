package com.phoneautopilot.core.security

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class RedactorTest {
    @Test fun `masks standard Korean mobile number with hyphens`() {
        assertThat(Redactor.redact("연락처는 010-1234-5678 입니다")).isEqualTo("연락처는 [PHONE] 입니다")
    }

    @Test fun `masks compact Korean mobile number`() {
        assertThat(Redactor.redact("번호 01098765432 저장")).isEqualTo("번호 [PHONE] 저장")
    }

    @Test fun `masks international +82 Korean mobile number`() {
        assertThat(Redactor.redact("+82 10-2222-3333")).isEqualTo("[PHONE]")
    }

    @Test fun `masks Seoul landline number`() {
        assertThat(Redactor.redact("회사 02-123-4567")).isEqualTo("회사 [PHONE]")
    }

    @Test fun `masks regional landline number`() {
        assertThat(Redactor.redact("지점 031-777-8888")).isEqualTo("지점 [PHONE]")
    }

    @Test fun `masks email address`() {
        assertThat(Redactor.redact("메일 alice.kim@example.co.kr 확인")).isEqualTo("메일 [EMAIL] 확인")
    }

    @Test fun `masks Korean resident registration number with hyphen`() {
        assertThat(Redactor.redact("주민번호 900101-1234567")).isEqualTo("주민번호 [RRN]")
    }

    @Test fun `masks Korean resident registration number without hyphen`() {
        assertThat(Redactor.redact("9505052345678")).isEqualTo("[RRN]")
    }

    @Test fun `masks bank account format with hyphens`() {
        assertThat(Redactor.redact("계좌 110-123-456789")).isEqualTo("계좌 [ACCOUNT_OR_NUM]")
    }

    @Test fun `masks long numeric card or account sequence`() {
        assertThat(Redactor.redact("카드 1234567890123456")).isEqualTo("카드 [NUM_REDACTED]")
    }

    @Test fun `masks quoted message argument`() {
        assertThat(Redactor.redact("tool=kakao.send_message message=\"오늘 늦어요\""))
            .isEqualTo("tool=kakao.send_message message=[REDACTED]")
    }

    @Test fun `masks single-quoted text argument`() {
        assertThat(Redactor.redact("text='비밀 내용'"))
            .isEqualTo("text=[REDACTED]")
    }

    @Test fun `masks recipient field`() {
        assertThat(Redactor.redact("recipient=우리엄마❤️, tool=kakao.reply"))
            .isEqualTo("recipient=[REDACTED], tool=kakao.reply")
    }

    @Test fun `masks sender field with colon`() {
        assertThat(Redactor.redact("sender: 홍길동\nstatus: ok"))
            .isEqualTo("sender:[REDACTED]\nstatus: ok")
    }

    @Test fun `masks Korean label 내용`() {
        assertThat(Redactor.redact("내용: 회의 취소됐어요"))
            .isEqualTo("내용:[REDACTED]")
    }

    @Test fun `masks Korean label 수신자 and 발신자`() {
        val redacted = Redactor.redact("발신자: 김철수, 수신자: 이영희")
        assertThat(redacted).doesNotContain("김철수")
        assertThat(redacted).doesNotContain("이영희")
    }

    @Test fun `masks body key`() {
        assertThat(Redactor.redact("body=민감한 카톡 본문입니다"))
            .isEqualTo("body=[REDACTED]")
    }

    @Test fun `masks content key`() {
        assertThat(Redactor.redact("content=\"비밀 링크\""))
            .isEqualTo("content=[REDACTED]")
    }

    @Test fun `preserves benign operational log metadata`() {
        val input = "TurnState=EXECUTING tool=calendar.create_event elapsedMs=42"
        assertThat(Redactor.redact(input)).isEqualTo(input)
    }

    @Test fun `handles empty string safely`() {
        assertThat(Redactor.redact("")).isEmpty()
    }

    @Test fun `masks multiple PII tokens in single log line`() {
        val input = "발신자: 박민수 전화 010-5555-6666 메일 minsu@test.com message=\"내일 봐요\""
        val out = Redactor.redact(input)
        assertThat(out).doesNotContain("박민수")
        assertThat(out).doesNotContain("010-5555-6666")
        assertThat(out).doesNotContain("minsu@test.com")
        assertThat(out).doesNotContain("내일 봐요")
    }
}
