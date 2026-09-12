# SSAMS Docker 배포 안내

이 문서는 **Ubuntu의 기존 Nginx·Certbot을 유지하고 Java 앱과 MySQL만 Docker로 실행**하는 구성입니다.
MySQL 데이터는 Docker 볼륨에, 공지 사진은 **OCI의 비공개 Object Storage 버킷**에 저장합니다.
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
- Compose 프로젝트 이름은 `ssams`입니다. DB 볼륨은 `ssams_mysql_data`로 생성됩니다. 운영 사진 볼륨은 생성하지 않습니다.
  운영 중 프로젝트 이름을 바꾸면 다른 빈 볼륨을 사용하게 되므로 임의로 바꾸지 않습니다.
- 운영 `prod` 프로필은 OCI 사진 저장을 사용합니다. 기본 프로필의 로컬 파일 저장은 개발·테스트용이며,
  운영에서 OCI 설정 누락이나 접근 실패가 나더라도 로컬 저장으로 전환하지 않습니다.
- 기존 SEE-INSIGHT의 서비스/컨테이너가 종료됐는지 확인합니다. 이 구성은 기존 파일이나 DB를 삭제하지 않습니다.

## 2. 운영 설정 파일과 OCI 권한 준비

실제 설정 파일은 Git 저장소 밖에 둡니다. 아래 파일이 이미 있다면 덮어쓰지 마세요.

```bash
install -d -m 700 /home/ubuntu/.config/ssams
cp --no-clobber deploy/.env.example /home/ubuntu/.config/ssams/deploy.env
chmod 600 /home/ubuntu/.config/ssams/deploy.env
nano /home/ubuntu/.config/ssams/deploy.env
```

다음 여섯 값을 확인하고 채웁니다.

- `MYSQL_ROOT_PASSWORD`: DB 관리용 비밀번호
- `MYSQL_PASSWORD`: SSAMS 전용 DB 사용자의 비밀번호. 관리용 비밀번호와 다르게 설정합니다.
- `SSAMS_IMAGE_TAG`: 배포할 버전을 구분하는 태그. 검증한 커밋의 짧은 SHA를 권합니다.
- `SSAMS_OCI_NAMESPACE`: `axf7aobqptnc`
- `SSAMS_OCI_BUCKET`: `ssams-photos`
- `SSAMS_OCI_REGION`: 춘천 리전 식별자인 `ap-chuncheon-1`

마지막 세 값은 비밀키가 아닌 버킷 식별자입니다. 예시 파일에는 현재 SSAMS 버킷 값이 들어 있습니다.
다른 환경에 배포할 때는 해당 환경의 버킷·권한과 함께 변경합니다. 기존 설정 파일은 복사 명령으로
덮어쓰지 않으므로, 사진 설정이 없다면 직접 추가해야 합니다. 빈 필수 설정은 Compose 검사와 운영 앱 시작에서 거부됩니다.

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

### 2.1. 비공개 버킷과 Instance Principal

버킷은 루트 구획의 `ssams-photos`이며 **비공개**를 유지합니다. 앱은 OCI Java SDK와
`Instance Principal`로 인스턴스 자체를 인증합니다. 컨테이너에 OCI CLI, 사용자 API 비밀키,
`~/.oci/config`를 설치하거나 마운트하지 않습니다. [Oracle 인증 안내](https://docs.oracle.com/en-us/iaas/Content/Identity/Tasks/callingservicesfrominstances.htm)

동적 그룹 `ssams-photo-server`의 일치 규칙은 배포 인스턴스 한 대만 포함해야 합니다.

```text
instance.id = '배포할_인스턴스_OCID'
```

루트 구획에 생성한 정책은 다음과 같습니다. `YNY`는 춘천의 IAM 리전 코드입니다.

```text
Allow dynamic-group ssams-photo-server to manage objects in tenancy where all {target.bucket.name = 'ssams-photos', request.region = 'YNY'}
```

이 정책은 해당 버킷 안의 객체 접근용이며 버킷 공개 설정 변경이나 버킷 삭제 권한을 추가하지 않습니다.
사진은 검증·재인코딩 후 단일 PUT 요청으로 저장하므로 멀티파트 업로드를 구성할 필요가 없습니다.
SSH 사용자와 다른 프로세스도 인스턴스 권한을 사용할 수 있으므로 서버 접근자를 제한합니다.
[객체 권한](https://docs.oracle.com/en-us/iaas/Content/Identity/Reference/objectstoragepolicyreference.htm),
[리전 코드](https://docs.oracle.com/en-us/iaas/Content/General/Concepts/regions.htm)

서버 호스트에서 OCI CLI로 목록 조회·테스트 파일 업로드·다운로드·삭제를 확인했습니다.
이는 **호스트 인증·버킷 접근 검증**이며, Docker 컨테이너의 네트워크나 Java SDK 및 실제 사진 화면의
동작까지 검증한 결과는 아닙니다. 컨테이너 실행 후에는 4단계와 6단계의 검증을 별도로 수행합니다.

### 2.2. 기존 로컬 사진이 있는 환경의 전환

**자동 파일 이관은 없습니다.** 기존 DB에 `notice_image` 또는 `notice_image_deletion` 데이터가 있다면,
사진이 없는 신규 배포처럼 앱을 바로 교체하지 마세요. 삭제 대기 작업도 현재 선택된 저장소에 적용됩니다.

1. 기존 앱을 중지해 업로드·수정과 삭제 재시도를 멈추고, DB와 기존 사진 파일을 한 세트로 백업합니다.
2. 두 테이블의 `storage_key`와 기존 사진 파일 목록을 대조합니다. 필요한 파일은 **키를 바꾸거나 경로 접두사를 붙이지 않고**
   버킷의 객체 이름으로 그대로 수동 이관합니다. 이미 같은 이름의 객체가 있다면 덮어쓰지 말고 내용부터 비교합니다.
3. 참조 중인 사진은 누락 없이 크기·내용이 일치하는지 확인하고, 삭제 대기 키의 파일 존재 여부와 처리 방침도 확인합니다.
   삭제 대상이 이미 없으면 없어도 되는 파일인지 확인한 뒤 기록합니다. 삭제 대기 기록을 임의로 비우지 않습니다.
4. 모든 참조 사진과 삭제 대기를 검증한 뒤에만 OCI 버전으로 전환하고, 실제 화면에서 조회·삭제를 시험합니다.

기존 `ssams_notice_images` 볼륨은 새 Compose 파일에서 참조하지 않을 뿐, 삭제하거나 이관하지 않습니다.
**이관 검증과 복구 계획 확정 전에는 기존 볼륨을 절대 삭제하지 않습니다.** OCI 전환 뒤 추가된 사진은
이전 로컬 저장 이미지에서 읽을 수 없으므로, 이미지 태그만 되돌리는 방식의 복구도 금지합니다.

### 2.3. 선택: 새 공지 푸시 알림

알림은 신규 공지 저장이 확정된 뒤 대상 학부모의 동의 기기에 한 번씩 전송합니다.
자동 재시도·발송 대기 테이블·서버 재시작 후 복구는 없으므로 일시 장애 때 알림은 누락될 수 있습니다.
공지 자체는 정상 저장되며, 공지 수정으로 다시 발송하지 않습니다. 공급자가 만료(404/410)로 응답한 기기는 정리합니다.

다음 명령을 **Node.js가 있는 개발 PC**에서 한 번 실행하면 추가 패키지 없이 VAPID 키를 생성할 수 있습니다.
출력에는 비밀키가 있으므로 채팅·Git·공유 로그에 붙여 넣지 말고 운영 설정 파일에 보관합니다.

```bash
node --input-type=module <<'JS'
import {createECDH} from 'node:crypto';
const key = createECDH('prime256v1');
key.generateKeys();
console.log('SSAMS_PUSH_PUBLIC_KEY=' + key.getPublicKey().toString('base64url'));
console.log('SSAMS_PUSH_PRIVATE_KEY=' + key.getPrivateKey().toString('base64url'));
JS
```

운영 `deploy.env`에 위 두 값과 `SSAMS_PUSH_SUBJECT=mailto:운영자이메일주소`를 함께 추가합니다.
키는 배포마다 새로 만들지 않습니다. 키를 바꾸면 기존 기기에서 알림을 껐다가 다시 켜야 합니다.
세 값이 비어 있으면 앱은 정상 실행되며 설정 화면의 알림 기능은 비활성화됩니다.
키가 일부만 설정되거나 쌍이 맞지 않으면 시작 시 설정 오류로 처리합니다.

운영 HTTPS에서 학부모 계정으로 로그인하고 우측 사용자 아이콘 → 내 설정에서 알림을 켭니다.
iPhone은 iOS 16.4 이상에서 홈 화면에 추가한 웹 앱으로 실행해야 합니다.
앱이 시스템 알림 권한을 강제로 변경하지 않으며, 차단 시 기기 설정에서 허용해야 합니다.
지원 발송 주소는 Android Chrome의 `fcm.googleapis.com`, Apple의 `*.push.apple.com`,
Firefox의 `updates.push.services.mozilla.com`으로 제한합니다. 서버에서 이 주소로 HTTPS 연결이 가능해야 합니다.
[Apple Web Push 안내](https://webkit.org/blog/13878/web-push-for-web-apps-on-ios-and-ipados/)

실제 iPhone 홈 화면 앱과 Android Chrome에서 새 공지 수신, 해당 공지 이동, 로그인 후 복귀,
기기별 끄기·로그아웃을 확인합니다. 알림을 꺼도 이미 공급자에게 전달한 알림은 회수되지 않습니다.
Java 테스트는 `./gradlew build`, 브라우저 로직 테스트는 `node --test src/test/js/push-notifications.test.cjs`로 실행합니다.
자동 테스트 통과는 실제 휴대폰 수신 검증을 대신하지 않습니다.

## 3. 설정 검사와 이미지 빌드

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml config --quiet
```

아무 출력 없이 끝나면 문법과 필수 설정 검사는 통과한 것입니다. 실제 DB 접속이나 OCI 인증·객체 접근까지 확인한 것은 아닙니다.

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

로그에는 운영 정보가 포함될 수 있으므로 공유 전 확인합니다. 앱 상태 응답의 `status`가 `UP`이면 기본 상태 검사가 통과한 것입니다.
이 상태 검사는 사진 업로드·조회·삭제 성공을 보장하지 않으므로 실제 사진 시험도 진행합니다.
MySQL은 호스트 포트를 열지 않습니다. Java는 `127.0.0.1:8080`에만 연결되어 기존 호스트 Nginx가 접근합니다.
OCI 보안 규칙에서 **8080·3306을 인터넷에 열지 않습니다.** SSH는 관리자의 IP로 제한하고 웹 접속은 80·443만 허용합니다.
기존 방화벽 규칙은 이 문서의 명령으로 변경되지 않습니다.

앱은 비관리자 UID/GID `10001:10001`로 실행되며 사진 디스크 마운트는 없습니다. 이 사용자로 실행한
컨테이너에서 인스턴스 메타데이터 서비스(`169.254.169.254`)와 OCI 인증·Object Storage의 HTTPS(443),
DNS에 접근할 수 있어야 합니다. 인바운드 포트를 추가로 열 필요는 없습니다.
인스턴스 인증으로 시작하지 못한다면 다음 명령으로 **같은 이미지·네트워크·비관리자 사용자**의 메타데이터 연결부터 확인합니다.
메타데이터 본문과 인증서는 출력하지 않습니다.

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml run --rm --no-deps --entrypoint curl app \
  --fail --silent --show-error --max-time 5 \
  -H 'Authorization: Bearer Oracle' --output /dev/null --write-out 'IMDS HTTP %{http_code}\n' \
  http://169.254.169.254/opc/v2/instance/region
```

`IMDS HTTP 200`은 메타데이터 연결만 확인합니다. 실패하면 Docker·호스트 방화벽과 메타데이터 서비스 접근 설정을
확인하고, 성공해도 OCI HTTPS 통신과 IAM 정책을 따로 확인합니다. 인증 오류를 피하려고 루트 실행,
호스트 네트워크, 전체 버킷 공개, 광범위한 IAM 권한으로 바꾸지 마세요.
[메타데이터 서비스 안내](https://docs.oracle.com/en-us/iaas/Content/Compute/Tasks/gettingmetadata.htm)

사진을 Nginx의 `root`/`alias`나 공개 버킷 URL로 직접 공개하지 마세요. 사진 응답은 기존 앱의 계정·자녀
소유권 검사를 거친 뒤 서버가 OCI에서 읽어 전달하며, 서명 URL이나 사전 인증 요청(PAR)을 만들지 않습니다.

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

- **첫 관리자·강사 계정 생성:** [운영 계정 생성 절차](accounts/README.md)에 따라 개발 PC에서 비밀번호 해시를 만들고
  운영 DB에 필요한 계정만 추가합니다. 기본 계정·공개 가입·직원 초대 화면은 제공하지 않습니다.
- **백업과 복구 시험:** DB와 공지 사진은 한 쌍으로 보관해야 합니다. 일관된 백업을 위해 앱 쓰기를 멈춘 상태에서
  삭제 재시도도 중단하고, MySQL 논리 덤프와 해당 시점의 OCI 객체 사본·키 목록을 함께 확보합니다.
  별도 DB·비공개 버킷에 한 세트로 복원해 참조 사진과 삭제 대기를 확인하세요. DB 덤프만 복원해도 사진은 복원되지 않습니다.
  실행 중인 MySQL 데이터 폴더를 단순 복사한 것을 정상 백업으로 취급하지 않습니다.
- 운영 버킷에 사진을 저장하는 것 자체는 백업이 아닙니다. 앱도 객체 삭제 권한이 있으므로 실수·침해에 대비한
  별도 사본/보존 정책을 정하고 복구를 시험합니다. 버전 관리나 보존 규칙은 비용과 앱 삭제 동작을 검토한 뒤 별도로 적용합니다.
- 백업 파일은 같은 인스턴스뿐 아니라 별도 저장소에도 보관합니다. Mac으로 DB만 수동 백업하려면
  [암호화 DB 백업 스크립트](backup/README.md)를 사용합니다. DB 추출·압축, SSH 전송, 로컬 암호화·검사를 한 명령으로 실행합니다.
  사진 백업은 포함하지 않으므로 위의 DB·사진 전체 복구 절차를 대체하지는 않습니다. **Google Drive로 DB 덤프를 보내는 작업과
  백업 예약·외부 업로드·자동 대사 기능은 이 구성에서 구현하지 않습니다.**
- **실제 앱 사진 시험:** 개인정보가 없는 테스트 사진으로 공지 작성·수정·사진 제거·공지 삭제를 실행합니다.
  관리자 및 해당 자녀 학부모의 사진 조회 성공, 다른 자녀 학부모·비로그인 사용자의 접근 거부를 확인합니다.
  OCI 객체 생성과 삭제 결과, 실패 시 삭제 대기의 재시도를 확인합니다. 앱 재시작 후에도 사진을 조회할 수 있어야 합니다.
- 삭제 대기는 앱 시작 후 기본 **5분 뒤부터 한 번에 최대 100건** 자동 재시도합니다. 한 회차가 끝난 뒤 다시 5분을 기다립니다.
  간격 설정은 `ssams.notice.images.cleanup-delay`이며 기본값은 `PT5M`입니다. DB 조회 실패나 삭제 실패는 다음 회차에 다시 시도합니다.
- 사진 요청은 최대 다섯 장을 순차 처리하고 커밋 뒤에도 삭제를 시도하므로, OCI 지연 시 Nginx의 60초 응답 제한을 넘을 수 있습니다.
  **HTTP 504가 나와도 DB에는 이미 저장됐을 수 있습니다.** 즉시 같은 공지를 다시 등록하지 말고 목록·상세에서 반영 여부를 확인합니다.
- SSH/OCI·Ubuntu 방화벽, 디스크 여유, 보안 업데이트, HTTPS 자동 갱신, 실제 역할별 화면을 확인합니다.
- 관리자의 체험용 데이터와 실제 운영 데이터의 전환 방침을 정합니다. 운영 데이터를 버리는 초기화는 별도 확인 없이 하지 않습니다.

### DB와 사진 저장소의 일관성 한계

DB 트랜잭션과 OCI 객체 요청은 하나의 원자적 작업이 아닙니다. 일반적인 실패에는 보상 삭제와 DB 삭제 대기로
재시도하지만, 프로세스 강제 종료·DB 장애 또는 타임아웃 이후 늦게 성공한 PUT 등에서는 DB에 참조도 삭제 대기도
없는 **고아 객체**가 남을 수 있습니다. 반대로 OCI 객체를 수동 삭제하면 DB에는 존재하지만 읽을 수 없는 사진이 생깁니다.

장애 뒤에는 앱 쓰기와 삭제 작업을 멈추고 진행 중이던 요청이 끝난 것을 확인한 뒤, `notice_image.storage_key`,
`notice_image_deletion.storage_key`, OCI 객체 목록을 대조합니다. 불일치한 객체를 곧바로 일괄 삭제하지 말고
내용과 요청 결과·백업을 확인해 누락 사진 복구 또는 정확한 고아 객체의 정리를 결정합니다.
이 대조와 복구는 현재 수동 운영 절차이며, 삭제 재시도만으로 모든 고아 객체가 자동 정리되지는 않습니다.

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
DB 볼륨과 OCI 사진 객체는 유지됩니다. DB 이미지 버전 변경은 앱 업데이트와 별도로 검토합니다.

장애 복구 때는 이전 로컬 이미지가 남아 있고 **동일한 OCI 저장 방식·키와 호환되는지** 확인한 뒤 태그를 이전 값으로
돌리고, 빌드 없이 같은 앱 교체 명령을 사용합니다. 로컬 사진 저장 버전으로의 복귀에는 2.2의 별도 이관·복구 계획이 필요합니다.
**DB 마이그레이션은 이미지 태그를 돌려도 되돌아가지 않습니다.** 새 스키마가 이전 코드와 호환될 때만 이미지로 복구하고,
호환되지 않으면 서비스 중단 후 사전 백업을 별도 환경에 복원하는 절차가 필요합니다. 이전 이미지와 백업을 확인 전에 삭제하지 않습니다.

## 8. 중지와 데이터 보존

컨테이너 실행을 잠시 중지하려면:

```bash
sudo docker compose --env-file /home/ubuntu/.config/ssams/deploy.env -f compose.prod.yaml stop
```

DB는 볼륨에, 사진은 OCI 버킷에 남습니다. 컨테이너를 제거하는 일반 `down`도 이름 있는 볼륨은 보존하지만,
**`down -v`, 볼륨 삭제, 전체 Docker 데이터 폴더 삭제는 DB나 이관 전 사진을 잃게 할 수 있으므로 실행하지 않습니다.**
Compose의 중지·제거는 OCI 객체를 지우지 않습니다. 영속 볼륨은 백업이 아니며, 인스턴스 디스크를 잃으면 DB도 잃을 수 있습니다.

## 참고 문서

- [Docker 멀티 스테이지 빌드](https://docs.docker.com/build/building/multi-stage/)
- [Compose 시작 순서와 상태 검사](https://docs.docker.com/compose/how-tos/startup-order/)
- [Docker 볼륨](https://docs.docker.com/engine/storage/volumes/)
- [Spring Boot 프록시 뒤에서 실행](https://docs.spring.io/spring-boot/how-to/webserver.html#howto.webserver.use-behind-a-proxy-server)
