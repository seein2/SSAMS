package com.ssams.notification.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.notification.domain.PushSubscription;
import com.ssams.notification.repository.PushSubscriptionRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class PushSubscriptionService {

    private final PushSubscriptionRepository subscriptions;
    private final AppUserRepository users;
    private final SecureRandom random = new SecureRandom();

    public PushSubscriptionService(PushSubscriptionRepository subscriptions, AppUserRepository users) {
        this.subscriptions = subscriptions;
        this.users = users;
    }

    public boolean isSubscribed(long userId, String deviceToken) {
        requireParent(users.findById(userId));
        return currentDevice(deviceToken).filter(device -> device.getUserId() == userId).isPresent();
    }

    @Transactional
    public String subscribe(long userId, String deviceToken, String endpoint, String p256dh, String auth) {
        validateEndpoint(endpoint);
        validateKey(p256dh, 65);
        validateKey(auth, 16);
        // 같은 계정의 중복 클릭은 직렬화하고, 다른 계정의 동일 endpoint는 DB 고유키로도 막는다.
        requireParent(users.findByIdForUpdate(userId));
        String endpointHash = hash(endpoint);
        Optional<PushSubscription> existing = subscriptions.findByEndpointHash(endpointHash);
        if (existing.isPresent()) {
            PushSubscription saved = existing.get();
            if (saved.getUserId() != userId || !saved.getDeviceToken().equals(deviceToken)
                    || !saved.getP256dh().equals(p256dh) || !saved.getAuth().equals(auth)) {
                throw new IllegalStateException("Push subscription must be renewed on this device");
            }
            return saved.getDeviceToken();
        }
        currentDevice(deviceToken).ifPresent(device -> {
            if (device.getUserId() != userId) throw new AccessDeniedException("Push device access denied");
            subscriptions.delete(device);
        });
        subscriptions.flush();
        byte[] token = new byte[32];
        random.nextBytes(token);
        String newToken = Base64.getUrlEncoder().withoutPadding().encodeToString(token);
        subscriptions.saveAndFlush(new PushSubscription(userId, newToken, endpointHash, endpoint, p256dh, auth));
        return newToken;
    }

    @Transactional
    public void unsubscribe(long userId, String deviceToken) {
        currentDevice(deviceToken).filter(device -> device.getUserId() == userId)
                .ifPresent(subscriptions::delete);
    }

    /** 세션이 만료되어도 이 브라우저의 비밀 쿠키로 명시적 로그아웃을 처리한다. */
    @Transactional
    public void disconnectDevice(String deviceToken) {
        currentDevice(deviceToken).ifPresent(subscriptions::delete);
    }

    @Transactional
    public boolean disconnectOtherAccount(String deviceToken, long userId) {
        Optional<PushSubscription> device = currentDevice(deviceToken);
        if (device.isPresent() && device.get().getUserId() != userId) {
            subscriptions.delete(device.get());
            return true;
        }
        return false;
    }

    private Optional<PushSubscription> currentDevice(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return Optional.empty();
        return subscriptions.findByDeviceToken(token);
    }

    private static void requireParent(Optional<AppUser> found) {
        AppUser user = found.orElseThrow(() -> new AccessDeniedException("Push account access denied"));
        if (user.getRole() != UserRole.PARENT || user.getStatus() != UserStatus.ACTIVE) {
            throw new AccessDeniedException("Push account access denied");
        }
    }

    private static void validateEndpoint(String endpoint) {
        if (endpoint == null || endpoint.length() > 2048) throw invalidSubscription();
        try {
            URI uri = URI.create(endpoint);
            String host = uri.getHost();
            // 임의 URL을 서버가 호출하지 않도록 지원 브라우저의 푸시 서비스만 허용한다.
            boolean allowedHost = host != null && (host.equals("fcm.googleapis.com")
                    || host.equals("updates.push.services.mozilla.com")
                    || host.endsWith(".push.apple.com"));
            if (!"https".equals(uri.getScheme()) || !allowedHost || uri.getPort() != -1
                    || uri.getUserInfo() != null || uri.getFragment() != null
                    || uri.getRawPath() == null || uri.getRawPath().length() < 2) {
                throw invalidSubscription();
            }
        } catch (IllegalArgumentException exception) {
            throw invalidSubscription();
        }
    }

    private static void validateKey(String key, int byteLength) {
        if (key == null || !key.matches("[A-Za-z0-9_-]+")) throw invalidSubscription();
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(key);
            if (bytes.length != byteLength || (byteLength == 65 && bytes[0] != 4)
                    || !Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(key)) {
                throw invalidSubscription();
            }
        } catch (IllegalArgumentException exception) {
            throw invalidSubscription();
        }
    }

    private static IllegalArgumentException invalidSubscription() {
        return new IllegalArgumentException("Invalid push subscription");
    }

    private static String hash(String endpoint) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(endpoint.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
