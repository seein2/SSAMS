package com.ssams.schedule.application;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static com.ssams.schedule.domain.HolidaySyncState.FailureCode.INCOMPLETE_RESPONSE;
import static com.ssams.schedule.domain.HolidaySyncState.FailureCode.INVALID_RESPONSE;
import static com.ssams.schedule.domain.HolidaySyncState.FailureCode.REMOTE_ERROR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KasiHolidayClientTest {

    @Test
    void documentedParametersAreUsedForTwelveMonthlyRequests() throws Exception {
        // given: 1월과 5월에는 공휴일을, 나머지 달에는 빈 결과를 반환하는 월별 API 대역
        List<String> queries = new CopyOnWriteArrayList<>();
        HttpServer server = server(exchange -> {
            queries.add(exchange.getRequestURI().getRawQuery());
            String month = queryParameters(exchange).get("solMonth");
            String items = switch (month) {
                case "01" -> item("20260101", "1월 1일", "Y");
                case "05" -> item("20260505", "어린이날", "Y")
                        + item("20260505", "부처님오신날", "Y");
                default -> null;
            };
            int totalCount = month.equals("05") ? 2 : items == null ? 0 : 1;
            respond(exchange, successXml(items, totalCount));
        });
        server.start();
        try {
            KasiHolidayClient client = client(server, "a+b/=");

            // when: 2026년 공식 공휴일 전체를 월별로 조회
            List<KasiHolidayClient.OfficialHoliday> holidays = client.fetchYear(2026);

            // then: 인증키와 연·월만 보낸 12회 요청을 합치고 같은 날짜의 명칭도 보존
            assertThat(holidays).containsExactly(
                    new KasiHolidayClient.OfficialHoliday(
                            LocalDate.of(2026, 1, 1),
                            "1월 1일"
                    ),
                    new KasiHolidayClient.OfficialHoliday(
                            LocalDate.of(2026, 5, 5),
                            "어린이날 / 부처님오신날"
                    )
            );
            assertThat(queries).hasSize(12);
            for (int index = 0; index < queries.size(); index++) {
                Map<String, String> parameters = queryParameters(queries.get(index));
                assertThat(parameters).containsExactlyInAnyOrderEntriesOf(Map.of(
                        "ServiceKey", "a+b/=",
                        "solYear", "2026",
                        "solMonth", "%02d".formatted(index + 1)
                ));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void monthlyResponseMissingItemsFromTotalCountIsRejected() throws Exception {
        // given: 1월 totalCount는 2이지만 실제 item은 한 건만 반환하는 API 대역
        HttpServer server = server(exchange -> respond(
                exchange,
                successXml(item("20260101", "1월 1일", "Y"), 2)
        ));
        server.start();
        try {
            KasiHolidayClient client = client(server, "test-key");

            // when: 기본 응답 크기를 넘겨 일부만 온 월의 연간 스냅샷을 조회
            // then: 누락된 공휴일을 저장하지 않도록 전체 조회를 불완전 응답으로 거부
            assertThatThrownBy(() -> client.fetchYear(2026))
                    .isInstanceOfSatisfying(
                            KasiHolidayClient.ClientException.class,
                            exception -> assertThat(exception.failureCode())
                                    .isEqualTo(INCOMPLETE_RESPONSE)
                    );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void dateOutsideRequestedMonthIsRejected() throws Exception {
        // given: 1월 요청에 2월 날짜를 반환하는 잘못된 월별 API 대역
        HttpServer server = server(exchange -> respond(
                exchange,
                successXml(item("20260201", "잘못된 날짜", "Y"), 1)
        ));
        server.start();
        try {
            KasiHolidayClient client = client(server, "test-key");

            // when: 요청 연도는 같지만 월이 다른 항목이 포함된 스냅샷을 조회
            // then: 다른 월 데이터가 섞여 저장되지 않도록 잘못된 응답으로 거부
            assertThatThrownBy(() -> client.fetchYear(2026))
                    .isInstanceOfSatisfying(
                            KasiHolidayClient.ClientException.class,
                            exception -> assertThat(exception.failureCode())
                                    .isEqualTo(INVALID_RESPONSE)
                    );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void duplicatedRawItemsCannotMasqueradeAsACompleteYearSnapshot() throws Exception {
        // given: 1월 totalCount와 item 수는 맞지만 같은 item을 두 번 반환하는 API 대역
        HttpServer server = server(exchange -> {
            String month = queryParameters(exchange).get("solMonth");
            String duplicated = item("20260101", "1월 1일", "Y").repeat(2);
            respond(
                    exchange,
                    successXml(month.equals("01") ? duplicated : "", month.equals("01") ? 2 : 0)
            );
        });
        server.start();
        try {
            KasiHolidayClient client = client(server, "test-key");

            // when: 원시 item 수만 totalCount와 같은 중복 응답으로 연도 전체를 조회
            // then: 중복으로 가려진 누락 가능성이 있으므로 불완전 응답으로 전체 스냅샷을 거부
            assertThatThrownBy(() -> client.fetchYear(2026))
                    .isInstanceOfSatisfying(
                            KasiHolidayClient.ClientException.class,
                            exception -> assertThat(exception.failureCode())
                                    .isEqualTo(INCOMPLETE_RESPONSE)
                    );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void remoteErrorAndMalformedXmlDoNotExposeResponseText() throws Exception {
        // given: 인증 관련 원문을 담은 오류 응답과 외부 엔티티를 선언한 XML 응답
        HttpServer remoteErrorServer = server(exchange -> respond(exchange, """
                <response>
                  <header>
                    <resultCode>30</resultCode>
                    <resultMsg>SECRET_KEY_IS_INVALID: do-not-expose</resultMsg>
                  </header>
                  <body><items/><numOfRows>10</numOfRows><pageNo>1</pageNo><totalCount>0</totalCount></body>
                </response>
                """));
        remoteErrorServer.start();
        HttpServer malformedServer = server(exchange -> respond(exchange, """
                <?xml version="1.0"?>
                <!DOCTYPE response [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <response><header><resultCode>00</resultCode><resultMsg>&xxe;</resultMsg></header></response>
                """));
        malformedServer.start();
        try {
            KasiHolidayClient remoteErrorClient = client(remoteErrorServer, "secret-key");
            KasiHolidayClient malformedClient = client(malformedServer, "secret-key");

            // when: 두 안전하지 않은 응답을 각각 조회
            // then: 원문·키 없이 정해진 실패 코드만 예외에 남김
            assertThatThrownBy(() -> remoteErrorClient.fetchYear(2026))
                    .isInstanceOfSatisfying(
                            KasiHolidayClient.ClientException.class,
                            exception -> {
                                assertThat(exception.failureCode()).isEqualTo(REMOTE_ERROR);
                                assertThat(exception.getMessage()).isEqualTo("REMOTE_ERROR");
                                assertThat(exception.getMessage()).doesNotContain("SECRET_KEY");
                            }
                    );
            assertThatThrownBy(() -> malformedClient.fetchYear(2026))
                    .isInstanceOfSatisfying(
                            KasiHolidayClient.ClientException.class,
                            exception -> assertThat(exception.failureCode())
                                    .isEqualTo(INVALID_RESPONSE)
                    );
        } finally {
            remoteErrorServer.stop(0);
            malformedServer.stop(0);
        }
    }

    @Test
    void oversizedResponseIsRejectedWithoutReadingAnUnboundedBody() throws Exception {
        // given: 허용된 2MB보다 큰 본문을 반환하는 공휴일 API 대역
        HttpServer server = server(exchange -> respond(
                exchange,
                new byte[2_000_001]
        ));
        server.start();
        try {
            KasiHolidayClient client = client(server, "test-key");

            // when: 과도하게 큰 월별 응답을 포함한 연간 공휴일을 조회
            // then: 제한 크기까지만 읽고 원문을 파싱하지 않은 채 잘못된 응답으로 거부
            assertThatThrownBy(() -> client.fetchYear(2026))
                    .isInstanceOfSatisfying(
                            KasiHolidayClient.ClientException.class,
                            exception -> assertThat(exception.failureCode())
                                    .isEqualTo(INVALID_RESPONSE)
                    );
        } finally {
            server.stop(0);
        }
    }

    private KasiHolidayClient client(HttpServer server, String serviceKey) {
        OfficialHolidayProperties properties = new OfficialHolidayProperties();
        properties.setServiceKey(serviceKey);
        properties.setEndpoint(URI.create(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/holidays"
        ));
        properties.setConnectTimeout(Duration.ofSeconds(1));
        properties.setRequestTimeout(Duration.ofSeconds(2));
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .build();
        return new KasiHolidayClient(properties, httpClient);
    }

    private HttpServer server(ThrowingHandler handler) throws IOException {
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                0
        );
        server.createContext("/holidays", exchange -> {
            try {
                handler.handle(exchange);
            } catch (Exception exception) {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            }
        });
        return server;
    }

    private static Map<String, String> queryParameters(HttpExchange exchange) {
        return queryParameters(exchange.getRequestURI().getRawQuery());
    }

    private static Map<String, String> queryParameters(String rawQuery) {
        return Arrays.stream(rawQuery.split("&"))
                .map(parameter -> parameter.split("=", 2))
                .collect(Collectors.toMap(
                        pair -> decode(pair[0]),
                        pair -> decode(pair.length == 2 ? pair[1] : "")
                ));
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, String xml) throws IOException {
        respond(exchange, xml.getBytes(StandardCharsets.UTF_8));
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=UTF-8");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private static String successXml(String items, int totalCount) {
        String itemsElement = items == null ? "" : "<items>" + items + "</items>";
        return """
                <response>
                  <header><resultCode>00</resultCode><resultMsg>NORMAL SERVICE.</resultMsg></header>
                  <body>
                    %s
                    <numOfRows>10</numOfRows><pageNo>1</pageNo><totalCount>%d</totalCount>
                  </body>
                </response>
                """.formatted(itemsElement, totalCount);
    }

    private static String item(String date, String name, String holiday) {
        return """
                <item><locdate>%s</locdate><dateName>%s</dateName><isHoliday>%s</isHoliday></item>
                """.formatted(date, name, holiday);
    }

    @FunctionalInterface
    private interface ThrowingHandler {
        void handle(HttpExchange exchange) throws Exception;
    }
}
