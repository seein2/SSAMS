package com.ssams.swim.web;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class IntervalRecordTimeTest {

    @ParameterizedTest
    @CsvSource({"1000,0:01", "59000,0:59", "80000,1:20", "3599000,59:59"})
    void targetIntervalsUseWholeMinutesAndSeconds(int milliseconds, String expected) {
        // given: 초 단위로 설정한 목표 인터벌

        // when: 화면에 표시할 목표 시간을 계산
        String formatted = IntervalRecordTime.format(milliseconds);

        // then: 소수점 없는 분:초 형식으로 표시
        assertThat(formatted).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {"0,00:00.0", "45678,00:45.6", "90001,01:30.0", "null,—"}, nullValues = "null")
    void elapsedTimesKeepTenthsAndMissingTimesStayEmpty(Long milliseconds, String expected) {
        // given: 완주한 실제 소요 시간 또는 완주 기록이 없는 상태

        // when: 화면에 표시할 회차 기록을 계산
        String formatted = IntervalRecordTime.formatElapsed(milliseconds);

        // then: 소수점 한 자리까지 버림하여 표시하고 미완주는 빈 표시 유지
        assertThat(formatted).isEqualTo(expected);
    }
}
