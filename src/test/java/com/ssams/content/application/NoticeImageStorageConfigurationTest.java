package com.ssams.content.application;

import com.oracle.bmc.objectstorage.ObjectStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class NoticeImageStorageConfigurationTest {

    @TempDir
    Path temporaryDirectory;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(NoticeImageStorageConfiguration.class);

    @Test
    void defaultLocalStorageDoesNotCreateAnOciClientOrRequireCloudSettings() {
        // given: 외부 로컬 디렉터리만 설정하고 OCI 자격 증명은 없는 개발 환경
        var local = runner.withPropertyValues("ssams.notice.images.directory=" + temporaryDirectory.resolve("photos"));

        // when: 저장소 설정 컨텍스트를 시작
        local.run(context -> {
            // then: 로컬 저장소 하나만 생성하고 OCI 인증·클라이언트를 초기화하지 않음
            assertThat(context).hasNotFailed().hasSingleBean(NoticeImageFiles.class)
                    .doesNotHaveBean(ObjectStorage.class);
            assertThat(context.getBean(NoticeImageFiles.class)).isInstanceOf(LocalNoticeImageFiles.class);
        });
    }

    @Test
    void ociStorageUsesOnlyTheConfiguredCloudClientAndIgnoresLocalDirectory() {
        // given: OCI 설정과 테스트 클라이언트가 있으며 로컬 저장 경로는 허용되지 않는 저장소 루트
        ObjectStorage client = mock(ObjectStorage.class);
        var oci = configuredOci().withBean(ObjectStorage.class, () -> client)
                .withPropertyValues("ssams.notice.images.directory=" + System.getProperty("user.dir"));

        // when: OCI 저장 모드의 컨텍스트를 시작
        oci.run(context -> {
            // then: 로컬 저장소 없이 OCI 저장소 하나만 생성하고 시작 중 객체 API는 호출하지 않음
            assertThat(context).hasNotFailed().hasSingleBean(NoticeImageFiles.class)
                    .hasSingleBean(ObjectStorage.class);
            assertThat(context.getBean(NoticeImageFiles.class)).isInstanceOf(OciNoticeImageFiles.class);
            verifyNoInteractions(client);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"namespace", "bucket", "region"})
    void missingOciSettingFailsStartupInsteadOfFallingBackToLocalStorage(String name) {
        // given: OCI 모드에서 필수 버킷 설정 하나를 비워 놓은 환경
        var invalid = configuredOci().withPropertyValues("ssams.notice.images.oci." + name + "=");

        // when: 자격 증명이나 네트워크 접근 전에 저장소 설정을 바인딩
        invalid.run(context -> {
            // then: 누락 설정으로 즉시 시작을 거부하고 로컬 저장으로 전환하지 않음
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasStackTraceContaining("OCI notice image " + name + " is required");
        });
    }

    @Test
    void unknownStorageModeFailsStartup() {
        // given: 오타가 있는 저장 모드와 정상 로컬 디렉터리
        var invalid = runner.withPropertyValues("ssams.notice.images.storage=oc1",
                "ssams.notice.images.directory=" + temporaryDirectory.resolve("photos"));

        // when: 잘못된 저장 모드로 컨텍스트를 시작
        invalid.run(context -> {
            // then: 저장소 없는 상태나 로컬 대체로 실행하지 않고 설정 오류로 종료
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("Storage.oc1");
        });
    }

    @Test
    void unknownRegionFailsBeforeInstanceAuthentication() {
        // given: OCI 모드에서 존재하지 않는 리전 식별자를 지정한 환경
        var invalid = configuredOci().withPropertyValues("ssams.notice.images.oci.region=not-a-region");

        // when: 원격 인증보다 먼저 설정을 검사
        invalid.run(context -> {
            // then: 인증 시도가 아니라 리전 설정 오류로 시작을 거부
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasStackTraceContaining("OCI notice image region is invalid");
        });
    }

    private ApplicationContextRunner configuredOci() {
        return runner.withPropertyValues("ssams.notice.images.storage=oci",
                "ssams.notice.images.oci.namespace=test-namespace",
                "ssams.notice.images.oci.bucket=test-photos",
                "ssams.notice.images.oci.region=ap-chuncheon-1");
    }
}
