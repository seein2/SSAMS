package com.ssams.notification.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "push_subscription")
public class PushSubscription extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private long userId;

    @Column(name = "device_token", nullable = false, unique = true, length = 43)
    private String deviceToken;

    @Column(name = "endpoint_hash", nullable = false, unique = true, length = 64)
    private String endpointHash;

    @Column(nullable = false, length = 2048)
    private String endpoint;

    @Column(nullable = false, length = 87)
    private String p256dh;

    @Column(nullable = false, length = 22)
    private String auth;

    protected PushSubscription() {
    }

    public PushSubscription(long userId, String deviceToken, String endpointHash,
                            String endpoint, String p256dh, String auth) {
        this.userId = userId;
        this.deviceToken = deviceToken;
        this.endpointHash = endpointHash;
        this.endpoint = endpoint;
        this.p256dh = p256dh;
        this.auth = auth;
    }

    public Long getId() {
        return id;
    }

    public long getUserId() {
        return userId;
    }

    public String getDeviceToken() {
        return deviceToken;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public String getP256dh() {
        return p256dh;
    }

    public String getAuth() {
        return auth;
    }

    @Override
    public String toString() {
        return "PushSubscription{id=" + id + ", subscription=[REDACTED]}";
    }
}
