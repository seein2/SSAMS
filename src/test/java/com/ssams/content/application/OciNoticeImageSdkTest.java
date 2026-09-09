package com.ssams.content.application;

import com.oracle.bmc.auth.BasicAuthenticationDetailsProvider;
import com.oracle.bmc.objectstorage.ObjectStorageClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class OciNoticeImageSdkTest {

    private static final String NAMESPACE = "sdk-test-namespace";
    private static final String BUCKET = "sdk-test-private-photos";
    private static final String KEY = "30bfe564-cf86-472e-a920-fb377bfde09e.png";
    private static final String OBJECT_PATH = "/n/" + NAMESPACE + "/b/" + BUCKET + "/o/" + KEY;
    private static final String LIST_PATH = "/n/" + NAMESPACE + "/b/" + BUCKET + "/o";

    @Test
    @Timeout(30)
    void productionSdkConnectorSignsAndTransfersAnImageThroughPutGetAndDelete() throws Exception {
        // given: 실제 OCI 대신 요청을 처리하는 루프백 서버와 메모리에서만 생성한 테스트 RSA 인증키
        byte[] image = "normalized SDK test image".getBytes(StandardCharsets.UTF_8);
        String contentMd5 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(image));
        AtomicReference<byte[]> stored = new AtomicReference<>();
        List<Request> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server();
        server.createContext("/", exchange -> {
            requests.add(request(exchange));
            try (exchange) {
                if (!OBJECT_PATH.equals(exchange.getRequestURI().getPath())) {
                    respondJson(exchange, 404, "{\"code\":\"NotFound\",\"message\":\"test route missing\"}");
                    return;
                }
                switch (exchange.getRequestMethod()) {
                    case "PUT" -> {
                        stored.set(exchange.getRequestBody().readNBytes(image.length + 1));
                        exchange.getResponseHeaders().set("etag", "sdk-test-etag");
                        exchange.getResponseHeaders().set("opc-content-md5", contentMd5);
                        exchange.sendResponseHeaders(200, -1);
                    }
                    case "GET" -> {
                        byte[] content = stored.get();
                        if (content == null) {
                            respondJson(exchange, 404, "{\"code\":\"ObjectNotFound\",\"message\":\"test object missing\"}");
                            return;
                        }
                        exchange.getResponseHeaders().set("Content-Type", "image/png");
                        exchange.getResponseHeaders().set("etag", "sdk-test-etag");
                        exchange.sendResponseHeaders(200, content.length);
                        exchange.getResponseBody().write(content);
                    }
                    case "DELETE" -> {
                        stored.set(null);
                        exchange.sendResponseHeaders(204, -1);
                    }
                    default -> exchange.sendResponseHeaders(405, -1);
                }
            }
        });
        server.start();
        try (ObjectStorageClient client = client(server)) {
            OciNoticeImageFiles files = new OciNoticeImageFiles(client, NAMESPACE, BUCKET);
            List<String> created = new ArrayList<>();

            // when: 운영과 같은 SDK 구성으로 신규 이미지를 업로드하고 읽은 다음 삭제
            files.write(KEY, image, "image/png", created::add);
            byte[] downloaded;
            try (InputStream stream = files.open(KEY)) {
                downloaded = stream.readAllBytes();
            }
            files.delete(KEY);

            // then: 실제 HTTP 직렬화·서명·본문 전달이 성공하고 같은 객체에 세 요청만 전송
            assertThat(downloaded).isEqualTo(image);
            assertThat(stored.get()).isNull();
            assertThat(created).containsExactly(KEY);
            assertThat(requests).extracting(Request::method).containsExactly("PUT", "GET", "DELETE");
            assertThat(requests).allSatisfy(request -> {
                assertThat(request.path()).isEqualTo(OBJECT_PATH);
                assertThat(request.signed()).isTrue();
            });
            Request upload = requests.getFirst();
            assertThat(upload.ifNoneMatch()).isEqualTo("*");
            assertThat(upload.contentLength()).isEqualTo(Integer.toString(image.length));
            assertThat(upload.contentType()).isEqualTo("image/png");
            assertThat(upload.contentMd5()).isEqualTo(contentMd5);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @Timeout(30)
    void productionSdkDeserializesDelete404AndAnAuthenticatedEmptyObjectListing() throws Exception {
        // given: 삭제는 OCI 형식의 404이고 부재 확인 목록은 빈 배열인 루프백 서버
        List<Request> requests = new CopyOnWriteArrayList<>();
        AtomicReference<Map<String, String>> listQuery = new AtomicReference<>();
        HttpServer server = server();
        server.createContext("/", exchange -> {
            requests.add(request(exchange));
            try (exchange) {
                if (exchange.getRequestMethod().equals("DELETE")
                        && OBJECT_PATH.equals(exchange.getRequestURI().getPath())) {
                    respondJson(exchange, 404, "{\"code\":\"NotAuthorizedOrNotFound\",\"message\":\"test object unavailable\"}");
                } else if (exchange.getRequestMethod().equals("GET")
                        && LIST_PATH.equals(exchange.getRequestURI().getPath())) {
                    listQuery.set(queryParameters(exchange));
                    respondJson(exchange, 200, "{\"objects\":[],\"prefixes\":[]}");
                } else {
                    exchange.sendResponseHeaders(405, -1);
                }
            }
        });
        server.start();
        try (ObjectStorageClient client = client(server)) {
            OciNoticeImageFiles files = new OciNoticeImageFiles(client, NAMESPACE, BUCKET);

            // when: 실제 SDK가 삭제 오류를 읽은 뒤 같은 버킷에서 정확한 대상 부재를 확인
            files.delete(KEY);

            // then: 오류·목록 JSON 역직렬화가 성공하고 제한된 인증 목록 확인 후 멱등 성공
            assertThat(requests).extracting(Request::method).containsExactly("DELETE", "GET");
            assertThat(requests).allSatisfy(request -> assertThat(request.signed()).isTrue());
            assertThat(listQuery.get()).containsEntry("prefix", KEY).containsEntry("limit", "1");
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer server() throws IOException {
        return HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    }

    private static ObjectStorageClient client(HttpServer server) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        byte[] encoded = generator.generateKeyPair().getPrivate().getEncoded();
        String base64 = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded);
        byte[] privateKey = ("-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----\n")
                .getBytes(StandardCharsets.US_ASCII);
        BasicAuthenticationDetailsProvider authentication = new BasicAuthenticationDetailsProvider() {
            @Override
            public String getKeyId() { return "sdk-test-tenancy/sdk-test-user/sdk-test-fingerprint"; }

            @Override
            public InputStream getPrivateKey() { return new ByteArrayInputStream(privateKey); }

            @Override
            public String getPassPhrase() { return null; }

            @Override
            public char[] getPassphraseCharacters() { return null; }
        };
        ObjectStorageClient client = NoticeImageStorageConfiguration.clientBuilder("ap-chuncheon-1")
                .build(authentication);
        client.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        return client;
    }

    private static Request request(HttpExchange exchange) {
        var headers = exchange.getRequestHeaders();
        // 인증 헤더 원문·개인키는 보관하지 않고 서명 헤더 유무만 검사한다.
        return new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                headers.containsKey("Authorization"), headers.getFirst("If-None-Match"),
                headers.getFirst("Content-Length"), headers.getFirst("Content-Type"),
                headers.getFirst("Content-MD5"));
    }

    private static void respondJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] content = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().set("opc-request-id", "sdk-test-request");
        exchange.sendResponseHeaders(status, content.length);
        exchange.getResponseBody().write(content);
    }

    private static Map<String, String> queryParameters(HttpExchange exchange) {
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null) return Map.of();
        return Stream.of(query.split("&"))
                .map(parameter -> parameter.split("=", 2))
                .collect(Collectors.toMap(
                        parameter -> URLDecoder.decode(parameter[0], StandardCharsets.UTF_8),
                        parameter -> parameter.length == 2
                                ? URLDecoder.decode(parameter[1], StandardCharsets.UTF_8) : ""
                ));
    }

    private record Request(String method, String path, boolean signed, String ifNoneMatch,
                           String contentLength, String contentType, String contentMd5) { }
}
