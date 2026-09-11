package com.ssams.notification.config;

import nl.martijndwars.webpush.AbstractPushService;
import nl.martijndwars.webpush.Encoding;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.Utils;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.Security;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WebPushConfiguration.Settings.class)
public class WebPushConfiguration {

    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor noticePushExecutor() {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(20),
                Thread.ofPlatform().daemon(true).name("notice-push-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Bean(destroyMethod = "close")
    Client webPushClient(Settings settings) throws GeneralSecurityException {
        return new Client(settings);
    }

    @ConfigurationProperties("ssams.push")
    public record Settings(String publicKey, String privateKey, String subject) {
        public Settings {
            publicKey = publicKey == null ? "" : publicKey.strip();
            privateKey = privateKey == null ? "" : privateKey.strip();
            subject = subject == null ? "" : subject.strip();
            if (publicKey.isEmpty() != privateKey.isEmpty()
                    || (!publicKey.isEmpty() && subject.isEmpty())) {
                throw new IllegalArgumentException("Web Push requires both VAPID keys and a subject");
            }
            if (!publicKey.isEmpty()) {
                URI contact;
                try {
                    contact = URI.create(subject);
                } catch (IllegalArgumentException exception) {
                    throw new IllegalArgumentException("Invalid Web Push subject");
                }
                if (!("mailto".equals(contact.getScheme()) || "https".equals(contact.getScheme()))) {
                    throw new IllegalArgumentException("Web Push subject must use mailto or https");
                }
            }
        }

        public boolean enabled() {
            return !publicKey.isEmpty() && !privateKey.isEmpty();
        }

        @Override
        public String toString() {
            return "WebPushSettings{enabled=" + enabled() + ", credentials=[REDACTED]}";
        }
    }

    public static class Client implements AutoCloseable {
        private final Encryptor encryptor;
        private final HttpClient httpClient;

        public Client(Settings settings) throws GeneralSecurityException {
            Security.addProvider(new BouncyCastleProvider());
            this.encryptor = settings.enabled() ? new Encryptor(settings) : null;
            this.httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
        }

        public int  send(String endpoint, String p256dh, String auth, byte[] payload) throws Exception {
            if (encryptor == null) {
                throw new IllegalStateException("Web Push is disabled");
            }
            Notification notification = new Notification(endpoint, p256dh, auth, payload, 3600);
            HttpRequest request = encryptor.request(notification);
            return httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }

        @Override
        public void close() {
            httpClient.shutdownNow();
        }
    }

    private static final class Encryptor extends AbstractPushService<Encryptor> {
        private Encryptor(Settings settings) throws GeneralSecurityException {
            super(settings.publicKey(), settings.privateKey(), settings.subject());
            if (!Utils.verifyKeyPair(getPrivateKey(), getPublicKey())) {
                throw new GeneralSecurityException("Web Push VAPID key pair does not match");
            }
        }

        private HttpRequest request(Notification notification) throws Exception {
            var encrypted = prepareRequest(notification, Encoding.AES128GCM);
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(encrypted.getUrl()))
                    .timeout(Duration.ofSeconds(8))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(encrypted.getBody()));
            encrypted.getHeaders().forEach(request::header);
            return request.build();
        }
    }
}
