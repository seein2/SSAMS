# syntax=docker/dockerfile:1

FROM eclipse-temurin:21-jdk-jammy AS build

WORKDIR /workspace

COPY gradlew build.gradle settings.gradle ./
COPY gradle/wrapper/ gradle/wrapper/
COPY src/main/ src/main/

# 테스트는 배포 전 ./gradlew build로 검증한다. 이미지 빌드에는 Docker 소켓이 필요 없다.
RUN --mount=type=cache,target=/root/.gradle \
    sh ./gradlew --no-daemon --max-workers=2 bootJar \
    && cp build/libs/*.jar /workspace/app.jar

FROM eclipse-temurin:21-jre-jammy AS runtime

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 ssams \
    && useradd --uid 10001 --gid ssams --no-create-home \
        --home-dir /app --shell /usr/sbin/nologin ssams \
    && mkdir -p /data/notice-images \
    && chown ssams:ssams /data/notice-images \
    && chmod 700 /data/notice-images

WORKDIR /app

COPY --from=build /workspace/app.jar ./app.jar

# Compose 환경변수로 조정할 수 있다. 힙 외 메모리도 필요하므로 컨테이너 한도는 더 크게 둔다.
ENV JAVA_TOOL_OPTIONS="-Xms256m -Xmx768m -XX:+ExitOnOutOfMemoryError"
ENV SSAMS_NOTICE_IMAGE_DIRECTORY=/data/notice-images

USER 10001:10001

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
