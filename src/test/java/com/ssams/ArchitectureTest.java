package com.ssams;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.spi.ToolProvider;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ArchitectureTest {
    private static final String ROOT = "com.ssams.";

    @Test
    void productionClassesRespectLayerBoundaries() throws Exception {
        // given: 테스트 클래스와 분리된 애플리케이션 클래스 디렉터리와 JDK의 jdeps
        var classes = Path.of(SsamsApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var jdeps = ToolProvider.findFirst("jdeps").orElseThrow(() -> new IllegalStateException("JDK jdeps가 필요합니다."));
        var output = new StringWriter();
        var errors = new StringWriter();

        // when: 외부 라이브러리를 로드하지 않고 클래스 간 직접 참조를 분석
        int status = jdeps.run(new PrintWriter(output), new PrintWriter(errors),
                "-verbose:class", "-filter:none", classes.toString());

        // then: 분석 자체가 성공하고 금지된 의존 관계가 없어야 한다
        assertThat(status).as("jdeps: %s", errors).isZero();
        assertThat(violations(output.toString())).as("AGENTS.md §3 의존성 위반").isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "home.HomeController, child.repository.ChildRepository",
            "child.web.StudentPage, account.repository.AppUserRepository",
            "child.domain.Child, child.web.admin.ChildForm",
            "child.repository.ChildRepository, global.web.Headers",
            "child.application.ChildService, child.web.View",
            "child.web.ChildController, account.web.LoginForm",
            "child.web.ChildController, account.web.LoginController"
    })
    void forbiddenDependencyIdentifiesBothClasses(String source, String target) {
        // given: 이름이 Controller로 끝나지 않는 Spring 컨트롤러와 금지된 직접 참조
        String edge = ROOT + source + " -> " + ROOT + target;
        String report = "com.ssams.child.web.StudentPage -> org.springframework.stereotype.Controller not found\n"
                + edge + " main";

        // when: jdeps 출력에서 계층 위반을 수집
        var problems = violations(report);

        // then: 실패 원인을 추적할 수 있도록 양쪽 클래스를 표시
        assertThat(problems).containsExactly(edge);
    }

    @Test
    void controllerToServiceAndTransactionalRepositoryAccessAreAllowed() {
        // given: 화면의 서비스 호출과 계정 서비스의 학생 저장소 잠금 조회
        String report = """
                com.ssams.account.web.SettingsController -> com.ssams.child.application.ParentService main
                com.ssams.account.application.PasswordService -> com.ssams.child.repository.ChildRepository main
                """;

        // when: 정상 참조를 검사
        var problems = violations(report);

        // then: 업무상 가능한 기능 간 참조를 일괄 차단하지 않는다
        assertThat(problems).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "main -> java.base", "com.ssams.Sample -> java.lang.String java.base"})
    void missingInternalDependenciesFailVerification(String report) {
        // given: 내부 클래스 의존성이 없는 분석 결과

        // when: 분석 결과를 검사
        var failure = catchThrowable(() -> violations(report));

        // then: 검사 대상이 사라진 경우 정상으로 판정하지 않는다
        assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessageContaining("jdeps");
    }

    private static Set<String> violations(String output) {
        var edges = output.lines()
                .map(String::strip)
                .filter(line -> line.startsWith(ROOT))
                .map(line -> line.split("\\s+", 4))
                .filter(parts -> parts.length >= 3 && parts[1].equals("->"))
                .toList();
        var controllers = edges.stream()
                .filter(parts -> parts[2].equals("org.springframework.stereotype.Controller")
                        || parts[2].equals("org.springframework.web.bind.annotation.RestController"))
                .map(parts -> parts[0])
                .collect(Collectors.toSet());

        Set<String> problems = new HashSet<>();
        boolean foundInternal = false;
        for (var parts : edges) {
            if (!parts[2].startsWith(ROOT)) continue;
            foundInternal = true;
            String from = parts[0].substring(ROOT.length());
            String to = parts[2].substring(ROOT.length());
            String source = from.split("\\$", 2)[0];
            String target = to.split("\\$", 2)[0];
            boolean controller = source.endsWith("Controller") || controllers.contains(ROOT + source);
            boolean webType = target.endsWith("Controller") || controllers.contains(ROOT + target)
                    || to.endsWith("Form") && to.contains(".web.");
            boolean core = from.matches("[^.]+\\.(application|domain|repository)\\..+");
            boolean otherFeature = !from.split("\\.", 2)[0].equals(to.split("\\.", 2)[0]);

            if ((controller && to.contains(".repository."))
                    || (core && (to.contains(".web.") || webType))
                    || (otherFeature && webType)) {
                problems.add(parts[0] + " -> " + parts[2]);
            }
        }
        if (!foundInternal) throw new IllegalStateException("jdeps: com.ssams 내부 클래스 의존성이 없습니다.");
        return problems;
    }
}
