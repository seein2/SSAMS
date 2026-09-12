#!/usr/bin/env bash
# 배포할 SSAMS 버전의 PasswordEncoder로 해시만 생성한다. DB에는 연결하지 않는다.
set +x
set -euo pipefail
umask 077

if [[ $# -ne 0 || ! -t 0 || ! -t 1 ]]; then
    printf '인자·파이프·출력 리디렉션 없이 터미널에서 실행하세요. 비밀번호는 실행 후 입력합니다.\n' >&2
    exit 1
fi

ssams_repository=$(CDPATH= cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)
ssams_java=${JAVA_HOME:+$JAVA_HOME/bin/java}
ssams_java=${ssams_java:-java}
if ! command -v "$ssams_java" >/dev/null 2>&1; then
    printf '개발 PC에 JDK 21 이상을 준비하고 JAVA_HOME 또는 PATH를 설정하세요.\n' >&2
    exit 1
fi

ssams_password_work=$(mktemp -d "${TMPDIR:-/tmp}/ssams-password.XXXXXXXX")
trap 'rm -rf -- "$ssams_password_work"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# 임시 파일에는 클래스패스와 고정 소스만 저장한다. 비밀번호·해시는 저장하지 않는다.
cat > "$ssams_password_work/init.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    rootProject.tasks.register('ssamsPasswordClasspath') {
        doLast {
            new File(System.getProperty('ssams.password.classpath')).text =
                    rootProject.configurations.runtimeClasspath.asPath
        }
    }
}
GRADLE

printf '현재 프로젝트의 비밀번호 암호화 라이브러리를 준비합니다.\n' >&2
"$ssams_repository/gradlew" -p "$ssams_repository" --quiet --console=plain \
    --no-daemon --no-configuration-cache -I "$ssams_password_work/init.gradle" \
    "-Dssams.password.classpath=$ssams_password_work/classpath" ssamsPasswordClasspath >&2
ssams_password_classpath=$(cat "$ssams_password_work/classpath")

cat > "$ssams_password_work/SsamsPasswordHash.java" <<'JAVA'
import java.io.Console;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;

class SsamsPasswordHash {
    public static void main(String[] args) {
        System.exit(generate());
    }

    private static int generate() {
        Console console = System.console();
        if (console == null) {
            System.err.println("대화형 터미널에서 실행하세요. 비밀번호를 인자나 파일로 전달할 수 없습니다.");
            return 1;
        }
        char[] password = null;
        char[] confirmation = null;
        try {
            password = console.readPassword("새 비밀번호: ");
            confirmation = console.readPassword("새 비밀번호 확인: ");
            if (password == null || confirmation == null || !Arrays.equals(password, confirmation)) {
                System.err.println("입력이 취소되었거나 두 비밀번호가 다릅니다. 다시 실행하세요.");
                return 1;
            }
            ByteBuffer utf8 = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
            int byteCount = utf8.remaining();
            Arrays.fill(utf8.array(), (byte) 0);
            if (Character.codePointCount(password, 0, password.length) < 10 || byteCount > 72
                    || CharBuffer.wrap(password).chars().allMatch(Character::isWhitespace)) {
                System.err.println("비밀번호는 공백만 사용할 수 없으며, 10글자 이상·UTF-8 72바이트 이하여야 합니다.");
                return 1;
            }
            var encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
            String encoded = encoder.encode(CharBuffer.wrap(password));
            if (!encoded.startsWith("{bcrypt}") || !encoder.matches(CharBuffer.wrap(password), encoded)) {
                System.err.println("현재 비밀번호 인코더와 저장 형식을 확인하세요. 해시를 출력하지 않았습니다.");
                return 1;
            }
            console.printf("%s%n", encoded);
            return 0;
        } finally {
            if (password != null) Arrays.fill(password, '\0');
            if (confirmation != null) Arrays.fill(confirmation, '\0');
        }
    }
}
JAVA

"$ssams_java" --class-path "$ssams_password_classpath" --source 21 "$ssams_password_work/SsamsPasswordHash.java"
