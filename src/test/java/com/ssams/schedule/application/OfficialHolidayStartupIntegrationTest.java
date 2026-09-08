package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.HolidaySyncState;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.HolidaySyncStateRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

@Import({
        TestcontainersConfiguration.class,
        OfficialHolidayStartupIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "ssams.schedule.official-holiday.years-ahead=1",
        "ssams.schedule.official-holiday.connect-timeout=1s",
        "ssams.schedule.official-holiday.request-timeout=2s",
        "ssams.schedule.official-holiday.sync-cron=-"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OfficialHolidayStartupIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-09-01T00:00:00Z");
    private static final String SERVICE_KEY = "startup-test-key";
    private static final List<YearMonth> REQUESTED_MONTHS = new CopyOnWriteArrayList<>();
    private static HttpServer apiServer;

    @Autowired
    FacilityClosureRepository closureRepository;

    @Autowired
    HolidaySyncStateRepository syncStateRepository;

    @DynamicPropertySource
    static void holidayApi(DynamicPropertyRegistry registry) throws IOException {
        apiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        apiServer.createContext("/holidays", OfficialHolidayStartupIntegrationTest::respond);
        apiServer.start();
        registry.add("ssams.schedule.official-holiday.service-key", () -> SERVICE_KEY);
        registry.add("ssams.schedule.official-holiday.endpoint", () ->
                "http://127.0.0.1:" + apiServer.getAddress().getPort() + "/holidays");
    }

    @AfterAll
    static void stopHolidayApi() {
        if (apiServer != null) {
            apiServer.stop(0);
        }
    }

    @Test
    void applicationReadySynchronizesCurrentAndNextYearThroughHttpAndDatabase() {
        // given: 2026년 고정 시각과 비어 있지 않은 테스트 키, 매년 신정만 반환하는 로컬 API로 시작한 앱
        List<YearMonth> expectedMonths = IntStream.range(0, 24)
                .mapToObj(offset -> YearMonth.of(2026, 1).plusMonths(offset))
                .toList();

        // when: 실제 ApplicationReadyEvent가 제출한 비동기 작업의 두 연도 저장 완료를 기다림
        await().atMost(Duration.ofSeconds(20)).until(() ->
                syncStateRepository.findAll().stream()
                        .filter(state -> NOW.equals(state.getLastSuccessAt()))
                        .count() == 2);

        // then: 실제 HTTP로 각 연도 12개월을 조회하고 공식 휴관일과 동기화 성공 상태를 MySQL에 저장
        assertThat(REQUESTED_MONTHS).containsExactlyElementsOf(expectedMonths);
        assertThat(closureRepository.findAll())
                .extracting(
                        FacilityClosure::getClosureDate,
                        FacilityClosure::getName,
                        FacilityClosure::getSource,
                        FacilityClosure::getStatus,
                        FacilityClosure::getOfficialSyncedAt
                )
                .containsExactlyInAnyOrder(
                        tuple(LocalDate.of(2026, 1, 1), "신정", FacilityClosure.Source.OFFICIAL,
                                FacilityClosure.Status.ACTIVE, NOW),
                        tuple(LocalDate.of(2027, 1, 1), "신정", FacilityClosure.Source.OFFICIAL,
                                FacilityClosure.Status.ACTIVE, NOW)
                );
        assertThat(syncStateRepository.findAll())
                .extracting(
                        HolidaySyncState::getSyncYear,
                        HolidaySyncState::getLastAttemptAt,
                        HolidaySyncState::getLastSuccessAt,
                        HolidaySyncState::getLastFailureCode
                )
                .containsExactlyInAnyOrder(
                        tuple(2026, NOW, NOW, null),
                        tuple(2027, NOW, NOW, null)
                );
    }

    private static void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            Map<String, String> parameters = Arrays.stream(
                            exchange.getRequestURI().getRawQuery().split("&"))
                    .map(parameter -> parameter.split("=", 2))
                    .collect(Collectors.toMap(
                            pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                            pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)
                    ));
            if (!SERVICE_KEY.equals(parameters.get("ServiceKey"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            YearMonth month = YearMonth.of(
                    Integer.parseInt(parameters.get("solYear")),
                    Integer.parseInt(parameters.get("solMonth"))
            );
            REQUESTED_MONTHS.add(month);
            boolean january = month.getMonthValue() == 1;
            String items = january ? """
                    <item><locdate>%d0101</locdate><dateName>신정</dateName><isHoliday>Y</isHoliday></item>
                    """.formatted(month.getYear()) : "";
            byte[] body = """
                    <response>
                      <header><resultCode>00</resultCode><resultMsg>NORMAL SERVICE.</resultMsg></header>
                      <body>
                        <items>%s</items>
                        <numOfRows>10</numOfRows><pageNo>1</pageNo><totalCount>%d</totalCount>
                      </body>
                    </response>
                    """.formatted(items, january ? 1 : 0).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedStartupHolidayClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
