# SSAMS Docker 배포 안내

이 문서는 **Ubuntu의 기존 Nginx·Certbot을 유지하고 Java 앱과 MySQL만 Docker로 실행**하는 구성입니다.
명령은 별도 표시가 없으면 인스턴스에 SSH로 접속한 터미널에서, SSAMS 저장소 루트에서 실행합니다.
예시 저장소 경로는 `/home/ubuntu/SSAMS`입니다. GitHub의 승인된 코드를 이 경로에 받은 다음 진행하세요.

## 1. 먼저 알아둘 것

- Ubuntu에는 Docker Engine, Compose, Buildx가 필요합니다. Java·Gradle·MySQL은 호스트에 별도로 설치하지 않습니다.
- Oracle A1은 ARM64입니다. 서버에서 빌드하면 서버 아키텍처에 맞는 이미지를 만듭니다.
  다른 컴퓨터에서 이미지를 만들어 옮길 때는 `linux/arm64`로 빌드해야 합니다.
- `Dockerfile`은 Java 21로 앱을 빌드한 뒤 JRE 21 이미지에 완성된 JAR만 넣습니다.
- **이미지 빌드 성공은 테스트 통과를 뜻하지 않습니다.** 배포할 커밋에서 개발 PC/CI의 Docker를 켜고
  `./gradlew build`를 먼저 통과시켜야 합니다. 이미지 빌드에는 Docker 소켓을 연결하지 않습니다.
- 저장소의 `compose.yaml`은 로컬 개발용입니다. 운영 파일과 합치지 말고 항상 `-f compose.prod.yaml`만 지정합니다.
- Compose 프로젝트 이름은 `ssams`입니다. DB와 사진 볼륨은 각각 `ssams_mysql_data`, `ssams_notice_images`로 생성됩니다.
  운영 중 프로젝트 이름을 바꾸면 다른 빈 볼륨을 사용하게 되므로 임의로 바꾸지 않습니다.
- 기존 SEE-INSIGHT의 서비스/컨테이너가 종료됐는지 확인합니다. 이 구성은 기존 파일이나 DB를 삭제하지 않습니다.

## 2. 운영 비밀번호 파일 준비

실제 설정 파일은 Git 저장소 밖에 둡니다. 아래 파일이 이미 있다면 덮어쓰지 마세요.

```bash
install -d -m 700 /home/ubuntu/.config/ssams
cp --no-clobber deploy/.env.example /home/ubuntu/.config/ssams/deploy.env
chmod 600 /home/ubuntu/.config/ssams/deploy.env
nano /home/ubuntu/.config/ssams/deploy.env
```

다음 세 값을 채웁니다.

- `MYSQL_ROOT_PASSWORD`: DB 관리용 비밀번호
- `MYSQL_PASSWORD`: SSAMS 전용 DB 사용자의 비밀번호. 관리용 비밀번호와 다르게 설정합니다.
- `SSAMS_IMAGE_TAG`: 배포할 버전을 구분하는 태그. 검증한 커밋의 짧은 SHA를 권합니다.

`git rev-parse --short=12 HEAD`로 커밋 값을 확인할 수 있습니다. 미커밋 변경이 있으면 먼저 배포할 변경 범위를
확정하고 검증하세요. 커밋 태그를 붙인 이미지에 미커밋 코드를 섞거나, 이미 사용한 태그를 다른 코드에 재사용하지 않습니다.

비밀번호는 `openssl rand -hex 32`로 각각 생성하면 특수문자의 환경변수 해석 문제를 피할 수 있습니다.
생성된 비밀번호는 설정 파일에만 입력하고 채팅·Git·배포 로그에 공유하지 않습니다.
`SSAMS_OFFICIAL_HOLIDAY_SERVICE_KEY`는 선택 사항이며, 없으면 공휴일 자동 동기화는 비활성화됩니다.

이 파일은 컨테이너 안으로 복사되지 않고 필요한 값만 환경변수로 전달됩니다. Docker 관리자/root는
컨테이너 환경변수를 볼 수 있으므로 Docker 접근 권한을 제한합니다. 전체 `docker inspect`나
`docker compose config` 출력을 공유하지 마세요. 설정 검사는 값을 출력하지 않는 `config --quiet`를 사용합니다.

**이미 DB가 생성된 뒤 비밀번호 파일만 고쳐도 DB 계정 비밀번호가 바뀌지는 않습니다.**
비밀번호 변경은 DB 계정 변경과 앱 설정 변경을 함께 계획해야 합니다.

## 3. 설정 검사와 이미지 빌드

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml config --quiet
```

아무 출력 없이 끝나면 문법과 필수 설정 검사는 통과한 것입니다. 실제 DB 접속까지 확인한 것은 아닙니다.

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml build --pull app
```

처음에는 Java 이미지와 빌드 도구를 내려받아 시간이 걸릴 수 있습니다. 서버에서 빌드하면 CPU·메모리·디스크를
사용하므로 관리자가 사용 중일 때는 피합니다. 이용자가 늘어나면 PC/CI에서 검증한 이미지를 만들어 전달하는 방식으로 전환할 수 있습니다.
실행 이미지에는 코드와 Java 실행 환경만 들어가며 DB·사진·비밀번호는 넣지 않습니다.

## 4. MySQL과 앱 시작

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml up -d --no-build --wait --wait-timeout 300
```

MySQL의 SSAMS 계정으로 실제 쿼리가 성공하면 앱이 시작됩니다. 새 DB의 테이블은 기존 Flyway 마이그레이션으로 생성합니다.
`--wait`가 성공해야 두 컨테이너의 상태 검사가 통과한 것입니다. 실패했다면 Nginx를 아직 앱에 연결하지 말고 아래 상태를 확인하세요.

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml ps
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml logs --tail 100 app
curl --fail --max-time 5 http://127.0.0.1:8080/actuator/health
```

로그에는 운영 정보가 포함될 수 있으므로 공유 전 확인합니다. 앱 상태 응답의 `status`가 `UP`이면 정상입니다.
MySQL은 호스트 포트를 열지 않습니다. Java는 `127.0.0.1:8080`에만 연결되어 기존 호스트 Nginx가 접근합니다.
OCI 보안 규칙에서 **8080·3306을 인터넷에 열지 않습니다.** SSH는 관리자의 IP로 제한하고 웹 접속은 80·443만 허용합니다.
기존 방화벽 규칙은 이 문서의 명령으로 변경되지 않습니다.

앱은 비관리자 UID/GID `10001:10001`로 실행됩니다. 사진 경로 `/data/notice-images`는 작업 경로 `/app` 밖이며
첫 볼륨 생성 시 이미지에 준비된 소유권과 권한을 사용합니다. 기존 파일을 복구한다면 동일 UID/GID와 쓰기 권한이 필요합니다.
사진을 Nginx의 `root`/`alias`로 직접 공개하지 마세요. 사진 응답은 앱의 계정·자녀 소유권 검사를 거쳐야 합니다.

메모리 한도는 앱·DB 각각 1536MiB, Java 힙은 최대 768MiB로 시작합니다. 이는 소규모 테스트용 시작값이지
실제 부하에서 충분하다는 보장은 아닙니다. 사진 업로드를 포함해 사용량과 OOM 여부를 확인한 뒤 조정하세요.
`restart: unless-stopped`는 종료된 프로세스를 재시작하지만, 상태만 `unhealthy`인 프로세스를 자동 재시작하지는 않습니다.

## 5. HTTPS 완료 후 Nginx 연결

**HTTPS 인증서 발급과 자동 갱신 확인 전에는 관리자 로그인·실제 개인정보 테스트를 시작하지 않습니다.**
운영 프로필의 세션 쿠키는 HTTPS 전용이며, 이를 HTTP용으로 완화하지 않습니다.
인증서 발급 한도로 대기 중이어도 1~4단계의 서버 내부 준비는 가능합니다. 외부에는 기존 안내 페이지를 유지하세요.

1. `https://seein.kro.kr`의 인증서가 정상인지 확인합니다. Certbot의 실제 인증서 이름을 확인해 해당 인증서의 갱신 시험과 예약 작업도 확인합니다.
2. 기존 Nginx 사이트 설정을 덮어쓰지 않도록 별도 이름으로 백업합니다. `/etc/letsencrypt` 파일은 삭제하지 않습니다.
3. 다음 명령으로 앱 연결 조각을 설치합니다. 기존 조각이 있다면 먼저 차이를 확인합니다.

```bash
sudo cp --no-clobber deploy/nginx-app.conf /etc/nginx/snippets/ssams-app.conf
sudo nano /etc/nginx/sites-available/ssams
```

`listen 443 ssl`과 `server_name seein.kro.kr`가 들어 있는 **HTTPS server 블록 안**에서,
기존 안내 문구를 반환하는 `location / { ... }`만 제거하고 다음 한 줄로 대체합니다.

```nginx
include /etc/nginx/snippets/ssams-app.conf;
```

Certbot이 작성한 인증서 경로, TLS 설정, 80 포트의 HTTPS 전환 설정은 유지합니다.
같은 server 블록에 `location /`을 두 개 만들거나 이 조각을 `nginx.conf` 전체로 복사하면 안 됩니다.

```bash
sudo nginx -t && sudo systemctl reload nginx
```

이 조각은 26MiB 업로드, 전달 헤더 정리, 관리 엔드포인트의 외부 차단을 포함합니다.
현재 공지 업로드는 URL 쿼리에 CSRF 토큰을 사용하므로 기본 접근 로그를 끕니다. 접근 로그가 필요하면
쿼리 문자열·Referer를 제외한 별도 형식을 설계하세요. Nginx 오류 로그에도 요청 정보가 포함될 수 있어 접근을 제한해야 합니다.
현재는 직접 인터넷 요청을 받는 호스트 Nginx 한 대를 신뢰하는 구성입니다. 다른 프록시/CDN을 앞에 붙일 때는 전달 헤더 신뢰 범위를 다시 검토합니다.

## 6. 관리자 테스트 전에 남은 작업

- **첫 관리자 계정 생성:** 현재 코드에는 자동 생성 명령이나 초기 관리자 계정이 없습니다.
  기본 비밀번호나 공개 가입 기능을 임의로 만들지 않습니다. 안전한 1회 생성 절차를 별도로 준비한 뒤 관리자에게 전달합니다.
- **백업과 복구 시험:** DB와 공지 사진은 한 쌍으로 보관해야 합니다. 일관된 백업을 위해 앱 쓰기를 멈춘 상태에서
  MySQL 논리 덤프와 사진 파일을 함께 확보하고, 별도 DB·사진 저장소에 복원해 확인하세요.
  실행 중인 MySQL 데이터 폴더를 단순 복사한 것을 정상 백업으로 취급하지 않습니다.
- 백업 파일은 같은 인스턴스뿐 아니라 별도 저장소에도 보관합니다. **이 구성은 백업 예약·외부 저장소 업로드를 자동 설정하지 않습니다.**
- SSH/OCI·Ubuntu 방화벽, 디스크 여유, 보안 업데이트, HTTPS 자동 갱신, 실제 역할별 화면을 확인합니다.
- 관리자의 체험용 데이터와 실제 운영 데이터의 전환 방침을 정합니다. 운영 데이터를 버리는 초기화는 별도 확인 없이 하지 않습니다.

## 7. 앱 업데이트

먼저 기존 이미지 태그를 기록하고, DB·사진 백업과 변경되는 Flyway 마이그레이션을 확인합니다.
개발 PC/CI에서 새 커밋의 `./gradlew build`를 통과시키고, 서버에서 승인된 커밋을 받습니다.
`deploy.env`의 `SSAMS_IMAGE_TAG`만 새 커밋 값으로 변경한 뒤 새 이미지를 빌드합니다.

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml build --pull app
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml up -d --no-deps --no-build --wait --wait-timeout 300 app
```

새 이미지 빌드가 실패하면 교체 명령을 실행하지 않습니다. 이 명령은 MySQL을 재생성하지 않고 앱만 교체합니다.
앱 교체 중에는 짧은 접속 중단이 발생하고, 메모리 기반 로그인 세션은 사라져 다시 로그인해야 합니다.
볼륨의 DB·사진은 유지됩니다. DB 이미지 버전 변경은 앱 업데이트와 별도로 검토합니다.

장애 복구 때는 이전 로컬 이미지가 남아 있는지 확인하고 태그를 이전 값으로 돌린 뒤, 빌드 없이 같은 앱 교체 명령을 사용합니다.
**DB 마이그레이션은 이미지 태그를 돌려도 되돌아가지 않습니다.** 새 스키마가 이전 코드와 호환될 때만 이미지로 복구하고,
호환되지 않으면 서비스 중단 후 사전 백업을 별도 환경에 복원하는 절차가 필요합니다. 이전 이미지와 백업을 확인 전에 삭제하지 않습니다.

## 8. 중지와 데이터 보존

컨테이너 실행을 잠시 중지하려면:

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml stop
```

데이터는 볼륨에 남습니다. 컨테이너를 제거하는 일반 `down`도 이름 있는 볼륨은 보존하지만,
**`down -v`, 볼륨 삭제, 전체 Docker 데이터 폴더 삭제는 DB·사진을 잃게 할 수 있으므로 실행하지 않습니다.**
영속 볼륨은 백업이 아니며, 인스턴스의 디스크 자체를 잃으면 데이터도 잃을 수 있습니다.

## 참고 문서

- [Docker 멀티 스테이지 빌드](https://docs.docker.com/build/building/multi-stage/)
- [Compose 시작 순서와 상태 검사](https://docs.docker.com/compose/how-tos/startup-order/)
- [Docker 볼륨](https://docs.docker.com/engine/storage/volumes/)
- [Spring Boot 프록시 뒤에서 실행](https://docs.spring.io/spring-boot/how-to/webserver.html#howto.webserver.use-behind-a-proxy-server)
