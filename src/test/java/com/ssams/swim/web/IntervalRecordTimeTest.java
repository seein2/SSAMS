package com.ssams.swim.web;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IntervalRecordTimeTest {

    @ParameterizedTest
    @CsvSource({"0:01,1000", "0:59,59000", "1:20,80000", "35791:23,2147483000"})
    void wholeSecondIntervalsRoundTripWithoutDecimalPlaces(String input, int milliseconds) {
        // given: m:ss 형식의 최소·초 경계·일반·최대 출발 간격

        // when: 밀리초로 변환한 뒤 화면 표시 형식으로 변환
        Integer parsed = IntervalRecordTime.parse(input);

        // then: 정확한 정수 초를 보존하고 소수점 없이 원래 m:ss로 표시
        assertThat(parsed).isEqualTo(milliseconds);
        assertThat(IntervalRecordTime.format(parsed)).isEqualTo(input);
    }

    @ParameterizedTest
    @ValueSource(strings = {" 1:20 ", "\t1:20\n", "\u20031:20\u2003"})
    void surroundingWhitespaceDoesNotChangeInterval(String input) {
        // given: 정상 출발 간격 앞뒤에 붙은 공백

        // when: 입력 문자열을 파싱
        Integer parsed = IntervalRecordTime.parse(input);

        // then: 주변 공백만 제거하여 80초로 변환
        assertThat(parsed).isEqualTo(80_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0:00", "1:2", "1:60", "1:20.00", "80", "1'20", "1′20", "1:020",
            "-1:20", "+1:20", "1 :20", "1: 20", "1:20,0", "1e2", "35791:24", "99999:59",
            "100000:00", "１:20", "999999999999999999999999999:00"})
    void invalidFormatOrStorageRangeIsRejected(String input) {
        // given: m:ss 문법·양수·초 범위·정수 저장 한계 중 하나를 벗어난 입력

        // when: 잘못된 출발 간격 파싱을 요청

        // then: 축약형으로 해석하거나 반올림하지 않고 입력을 거부
        assertThatThrownBy(() -> IntervalRecordTime.parse(input)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    void blankInputIsReturnedAsMissingForRequiredValidation(String input) {
        // given: 아직 출발 간격을 입력하지 않은 폼

        // when: 빈 입력을 파싱
        Integer parsed = IntervalRecordTime.parse(input);

        // then: 필수 입력 오류와 문법 오류를 구분하도록 값 없음으로 반환
        assertThat(parsed).isNull();
    }
}
