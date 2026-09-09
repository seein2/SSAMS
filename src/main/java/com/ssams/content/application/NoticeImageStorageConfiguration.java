package com.ssams.content.application;

import com.oracle.bmc.ClientConfiguration;
import com.oracle.bmc.Region;
import com.oracle.bmc.auth.InstancePrincipalsAuthenticationDetailsProvider;
import com.oracle.bmc.http.client.jersey3.Jersey3ClientProperties;
import com.oracle.bmc.objectstorage.ObjectStorage;
import com.oracle.bmc.objectstorage.ObjectStorageClient;
import com.oracle.bmc.retrier.RetryConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(NoticeImageStorageConfiguration.Settings.class)
class NoticeImageStorageConfiguration {

    @Bean
    @ConditionalOnProperty(name = "ssams.notice.images.storage", havingValue = "local", matchIfMissing = true)
    NoticeImageFiles localNoticeImageFiles(Settings settings) {
        return new LocalNoticeImageFiles(settings.directory());
    }

    @Bean
    @ConditionalOnProperty(name = "ssams.notice.images.storage", havingValue = "oci")
    NoticeImageFiles ociNoticeImageFiles(Settings settings, ObjectStorage client) {
        return new OciNoticeImageFiles(client, settings.oci().namespace(), settings.oci().bucket());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(ObjectStorage.class)
    @ConditionalOnProperty(name = "ssams.notice.images.storage", havingValue = "oci")
    ObjectStorage noticeObjectStorageClient(Settings settings) {
        try {
            // OCI 모드에서만 메타데이터 서비스에 접근한다. 개인 API 키나 로컬 저장 대체 경로는 없다.
            var authentication = InstancePrincipalsAuthenticationDetailsProvider.builder().build();
            return clientBuilder(settings.oci().region()).build(authentication);
        } catch (RuntimeException exception) {
            // SDK 예외의 요청 URL·인증 정보가 시작 로그에 포함되지 않도록 원문은 전달하지 않는다.
            throw new IllegalStateException("OCI notice image authentication or client initialization failed");
        }
    }

    static ObjectStorageClient.Builder clientBuilder(String region) {
        return ObjectStorageClient.builder()
                .region(Region.fromRegionId(region))
                .configuration(ClientConfiguration.builder()
                        .connectionTimeoutMillis(5_000)
                        .readTimeoutMillis(15_000)
                        .retryConfiguration(RetryConfiguration.NO_RETRY_CONFIGURATION)
                        .build())
                // 부분 읽기 종료 시 남은 전체 객체를 소비하는 Apache 기본 종료 전략을 피한다.
                .clientConfigurator(builder -> builder.property(Jersey3ClientProperties.USE_APACHE_CONNECTOR, false));
    }

    enum Storage { LOCAL, OCI }

    @ConfigurationProperties("ssams.notice.images")
    record Settings(Storage storage, String directory, Oci oci) {
        Settings {
            storage = storage == null ? Storage.LOCAL : storage;
            directory = directory == null ? System.getProperty("user.home") + "/.ssams/notice-images" : directory;
            if (storage == Storage.OCI) {
                if (oci == null) throw new IllegalArgumentException("OCI notice image settings are required");
                requireSetting(oci.namespace(), "namespace");
                requireSetting(oci.bucket(), "bucket");
                requireSetting(oci.region(), "region");
                try {
                    Region.fromRegionId(oci.region());
                } catch (IllegalArgumentException exception) {
                    throw new IllegalArgumentException("OCI notice image region is invalid");
                }
            }
        }

        private static void requireSetting(String value, String name) {
            if (value == null || value.isBlank() || !value.equals(value.strip())) {
                throw new IllegalArgumentException("OCI notice image " + name + " is required without surrounding whitespace");
            }
        }
    }

    record Oci(String namespace, String bucket, String region) { }
}
