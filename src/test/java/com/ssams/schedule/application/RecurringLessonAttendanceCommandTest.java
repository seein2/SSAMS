package com.ssams.schedule.application;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecurringLessonAttendanceCommandTest {

    @Test
    void commandAndEntryToStringRedactChildIdentifiers() {
        // given: 식별 가능한 학생 ID를 포함한 출석 일괄 명령과 개별 항목
        long childId = 987_654_321L;
        RecurringLessonAttendanceCommand.Entry entry =
                new RecurringLessonAttendanceCommand.Entry(
                        childId,
                        AttendanceState.PRESENT
                );
        RecurringLessonAttendanceCommand command =
                new RecurringLessonAttendanceCommand(List.of(entry));

        // when: 명령과 항목을 로그 문자열로 변환
        String commandText = command.toString();
        String entryText = entry.toString();

        // then: 상태 외 학생 식별자는 두 문자열 어디에도 노출하지 않음
        assertThat(commandText)
                .contains("entries=[REDACTED]")
                .doesNotContain(Long.toString(childId));
        assertThat(entryText)
                .contains("child=[REDACTED]", "state=PRESENT")
                .doesNotContain(Long.toString(childId));
    }
}
