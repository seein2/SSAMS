package com.ssams.notification.config;

import com.sun.net.httpserver.HttpServer;
import nl.martijndwars.webpush.Utils;
import org.bouncycastle.jce.ECNamedCurveTable;
import org.bouncycastle.jce.interfaces.ECPrivateKey;
import org.bouncycastle.jce.interfaces.ECPublicKey;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.util.BigIntegers;
import org.jose4j.jws.JsonWebSignature;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NoticePushServiceTransportTest {
    @Test
    void emptyKeysKeepTheApplicationClientDisabled() throws Exception {
        // given: VAPID 키가 설정되지 않은 로컬 환경
        var settings = new WebPushConfiguration.Settings(null, null, null);

        // when: 기본 설정으로 클라이언트를 생성
        try (var client = new WebPushConfiguration.Client(settings)) {
            // then: 서버 시작은 가능하고 실수로 호출한 전송은 외부 요청 전에 거부
            assertThat(settings.enabled()).isFalse();
            assertThatThrownBy(() -> client.send("https://example.com", "", "", new byte[0]))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Web Push is disabled");
        }
    }

    @Test
    void partialKeysAreRejectedWithoutExposingSecrets() {
        // given: 공개키만 설정된 불완전한 배포 환경

        // when: 일부 키만으로 Web Push 설정을 생성
        // then: 설정 오류를 명시하고 입력된 키 원문은 예외에 포함하지 않음
        assertThatThrownBy(() -> new WebPushConfiguration.Settings("PRIVATE-INPUT", "", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("PRIVATE-INPUT");
    }

    @Test
    void clientEncryptsPayloadAndSignsVapidForOneHourDelivery() throws Exception {
        // given: 테스트 수신 서버와 실제 P-256 서버·기기 키 쌍
        KeyPair serverKey = keyPair();
        KeyPair deviceKey = keyPair();
        var settings = settings(serverKey);
        var receivedBody = new AtomicReference<byte[]>();
        var authorization = new AtomicReference<String>();
        var encoding = new AtomicReference<String>();
        var ttl = new AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/push", exchange -> {
            receivedBody.set(exchange.getRequestBody().readAllBytes());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            encoding.set(exchange.getRequestHeaders().getFirst("Content-Encoding"));
            ttl.set(exchange.getRequestHeaders().getFirst("TTL"));
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        });
        server.start();
        byte[] payload = "{\"body\":\"새 공지가 등록됐어요\"}".getBytes(StandardCharsets.UTF_8);
        try (var client = new WebPushConfiguration.Client(settings)) {
            // when: 실제 라이브러리로 알림을 암호화하고 한 번 전송
            int status = client.send("http://127.0.0.1:" + server.getAddress().getPort() + "/push",
                    publicKey(deviceKey), Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]), payload);

            // then: 평문이 아닌 aes128gcm 본문·1시간 TTL·유효한 VAPID 서명을 전달
            assertThat(status).isEqualTo(201);
            assertThat(encoding.get()).isEqualTo("aes128gcm");
            assertThat(ttl.get()).isEqualTo("3600");
            assertThat(receivedBody.get()).isNotEqualTo(payload).hasSizeGreaterThan(payload.length);
            String token = authorization.get().substring("vapid t=".length()).split(", k=")[0];
            JsonWebSignature signature = new JsonWebSignature();
            signature.setCompactSerialization(token);
            signature.setKey(serverKey.getPublic());
            assertThat(signature.verifySignature()).isTrue();
            assertThat(settings.toString()).doesNotContain(settings.privateKey());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void clientDoesNotFollowProviderRedirects() throws Exception {
        // given: 다른 주소로 이동하라는 응답을 반환하는 테스트 푸시 제공자
        var settings = settings(keyPair());
        KeyPair deviceKey = keyPair();
        AtomicInteger redirectedRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/push", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Location", "/redirected");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/redirected", exchange -> {
            redirectedRequests.incrementAndGet();
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        });
        server.start();
        try (var client = new WebPushConfiguration.Client(settings)) {
            // when: 제공자가 알림 요청을 리다이렉트
            int status = client.send("http://127.0.0.1:" + server.getAddress().getPort() + "/push",
                    publicKey(deviceKey), Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]),
                    "{}".getBytes(StandardCharsets.UTF_8));

            // then: 목적지를 따라가지 않고 최초 응답만 반환
            assertThat(status).isEqualTo(302);
            assertThat(redirectedRequests).hasValue(0);
        } finally {
            server.stop(0);
        }
    }

    private static KeyPair keyPair() throws Exception {
        Security.addProvider(new BouncyCastleProvider());
        KeyPairGenerator generator = KeyPairGenerator.getInstance("ECDH", "BC");
        generator.initialize(ECNamedCurveTable.getParameterSpec("prime256v1"));
        return generator.generateKeyPair();
    }

    private static String publicKey(KeyPair pair) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Utils.encode((ECPublicKey) pair.getPublic()));
    }

    private static WebPushConfiguration.Settings settings(KeyPair pair) {
        String privateKey = Base64.getUrlEncoder().withoutPadding().encodeToString(
                BigIntegers.asUnsignedByteArray(32, ((ECPrivateKey) pair.getPrivate()).getD()));
        return new WebPushConfiguration.Settings(publicKey(pair), privateKey, "mailto:ops@example.com");
    }
}
