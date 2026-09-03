package com.ssams.swim.web;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SwimRecordTimeTest {

    @ParameterizedTest
    @CsvSource({"0:00.01,10", "0:59.99,59990", "1:20.12,80120", "35791:23.64,2147483640"})
    void hundredthsRoundTripWithoutFloatingPoint(String input, int expectedMs) {
        // given: 양수이며 정확히 소수 두 자리인 최소값·초 경계·일반값·최대값

        // when: 화면 시간을 정수 밀리초로 변환하고 다시 표시
        Integer parsed = SwimRecordTime.parse(input);

        // then: 부동소수점 오차 없이 원래 표시값과 10ms 단위 정수가 보존됨
        assertThat(parsed).isEqualTo(expectedMs);
        assertThat(SwimRecordTime.format(parsed)).isEqualTo(input);
    }

    @ParameterizedTest
    @CsvSource({
            "1'04,64000,1:04.00", "1'22,82000,1:22.00", "30.4,30400,0:30.40", "43.7,43700,0:43.70",
            "1:20.3,80300,1:20.30", "50.4,50400,0:50.40", "1:20,80000,1:20.00",
            "1'4.3,64300,1:04.30", "1:4.03,64030,1:04.03", "1’04,64000,1:04.00",
            "1′04.05,64050,1:04.05", "64,64000,1:04.00", "0.01,10,0:00.01",
            "2147483.64,2147483640,35791:23.64"
    })
    void shorthandTimesAreStoredExactlyAndShownWithTwoDecimalPlaces(String input, int expectedMs,
                                                                   String expectedDisplay) {
        // given: 분 구분자 또는 총 초로 작성하고 소수를 생략하거나 한두 자리까지 입력한 기록

        // when: 간편 입력을 정수 밀리초로 변환하고 표준 형식으로 표시
        Integer parsed = SwimRecordTime.parse(input);

        // then: 시간값은 정확히 보존하고 표시는 항상 분:초와 소수 두 자리로 정규화
        assertThat(parsed).isEqualTo(expectedMs);
        assertThat(SwimRecordTime.format(parsed)).isEqualTo(expectedDisplay);
    }

    @ParameterizedTest
    @ValueSource(strings = {" 1'04 ", "\t1'04\n", "\u20031'04\u2003"})
    void surroundingWhitespaceDoesNotChangeTheRecordedTime(String input) {
        // given: 올바른 기록의 앞뒤에 붙은 공백 또는 줄바꿈

        // when: 공백을 포함한 입력을 파싱
        Integer parsed = SwimRecordTime.parse(input);

        // then: 주변 공백만 제거하여 원래 기록값을 저장
        assertThat(parsed).isEqualTo(64_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "0:00.00", "0'0", "1:60.00", "1'60", "1’60", "1′60",
            "1:20.123", "30.456", "-1:20.00", "-30.4", "+30.4", "1.20.00", "1:20,00", "1:004",
            "1' 04", "1:20.", "30.", ".4", "1e2", "35791:23.65", "2147483.65", "99999:59.99",
            "100000:00", "10000000", "9999999999999999999999999999", "１:20.00", "1\"04"})
    void unsupportedTimesAreRejected(String input) {
        // given: 허용 문법·소수 자릿수·초 범위·양수·정수 저장 한계 중 하나를 위반한 입력

        // when: 유효하지 않은 화면 시간을 파싱

        // then: 값을 반올림하거나 임의 보정하지 않고 거부
        assertThatThrownBy(() -> SwimRecordTime.parse(input)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n", "\u2003"})
    void blankNewRowHasNoTime(String input) {
        // given: 아직 기록을 입력하지 않은 신규 학생 행

        // when: 빈 시간 입력을 파싱
        Integer parsed = SwimRecordTime.parse(input);

        // then: 저장할 시간 없음으로 표현하고 화면에는 빈 문자열을 사용
        assertThat(parsed).isNull();
        assertThat(SwimRecordTime.format(null)).isEmpty();
    }
}
