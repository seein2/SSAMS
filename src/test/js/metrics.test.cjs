const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {tmpdir} = require('node:os');
const {spawnSync} = require('node:child_process');

function fixture(t) {
    const root = fs.mkdtempSync(path.join(tmpdir(), 'ssams-metrics-'));
    t.after(() => fs.rmSync(root, {recursive: true, force: true}));
    fs.mkdirSync(path.join(root, 'scripts'));
    const script = path.join(root, 'scripts/metrics.cjs');
    fs.copyFileSync(path.resolve(__dirname, '../../../scripts/metrics.cjs'), script);
    fs.writeFileSync(path.join(root, 'gradlew'),
        '#!/bin/sh\necho synthetic-output\nif [ "$1" = test ]; then exit 7; fi\n', {mode: 0o700});
    return {
        run: (...args) => spawnSync(process.execPath, [script, ...args]).status,
        read: () => JSON.parse(fs.readFileSync(path.join(root, '.ssams-local/metrics.jsonl'), 'utf8'))
    };
}

test('검증 실패 코드를 전달하고 명령 인자와 출력 원문은 기록하지 않는다', t => {
    // given: 테스트만 실패하는 Gradle 대역
    const {run, read} = fixture(t);
    assert.equal(run('start', 'backend', 'normal'), 0);

    // when: 최초 실패 후 관련 검사와 전체 빌드가 성공
    assert.equal(run('test', '--tests', '*SyntheticCase'), 7);
    assert.equal(run('jsTest'), 0);
    assert.equal(run('build'), 0);
    assert.equal(run('finish', 'test', '1', '0'), 0);

    // then: 최초 결과와 재작업만 집계하고 민감할 수 있는 원문은 제외
    const entry = read();
    assert.equal(entry.firstRelatedCheckPassed, false);
    assert.equal(entry.firstBuildPassed, true);
    assert.equal(entry.reworkCount, 1);
    assert.equal(entry.correctiveRequests, 0);
    assert.doesNotMatch(JSON.stringify(entry), /SyntheticCase|synthetic-output/);
});

test('중복 시작과 자유 입력을 거부하고 미실행 검증을 성공으로 기록하지 않는다', t => {
    // given: 아직 검사하지 않은 화면 작업
    const {run, read} = fixture(t);
    assert.equal(run('start', 'frontend', 'simple'), 0);

    // when: 작업 덮어쓰기와 임의 문자열 입력 시도 후 종료
    assert.equal(run('start', 'test', 'complex'), 1);
    assert.equal(run('finish', 'arbitrary-text'), 1);
    assert.equal(run('finish'), 0);

    // then: 최초 작업과 미측정 상태 보존
    const entry = read();
    assert.equal(entry.type, 'frontend');
    assert.equal(entry.firstRelatedCheckPassed, null);
    assert.equal(entry.firstBuildPassed, null);
    assert.equal(entry.reworkCount, null);
});
