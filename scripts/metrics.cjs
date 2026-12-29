// 선택한 작업에 한해 검증의 종료 코드와 경과 시간만 기록한다.
const fs = require('node:fs');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const root = path.resolve(__dirname, '..');
const dir = path.join(root, '.ssams-local');
const active = path.join(dir, 'active.json');
const [command, ...args] = process.argv.slice(2);

function requireInput(valid, message) {
    if (!valid) throw new Error(message);
}

function count(value) {
    if (value === undefined) return null;
    requireInput(/^\d{1,6}$/.test(value), '횟수는 0 이상의 정수로 입력하세요.');
    return Number(value);
}

function run() {
    if (command === 'start') {
        const [type, risk] = args;
        requireInput(args.length === 2 && ['backend', 'frontend', 'test', 'mixed', 'docs'].includes(type)
            && ['simple', 'normal', 'complex', 'high'].includes(risk),
            'start <backend|frontend|test|mixed|docs> <simple|normal|complex|high>');
        fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
        requireInput(!fs.existsSync(active), '측정 중인 작업이 있습니다. finish로 먼저 종료하세요.');
        fs.writeFileSync(active, JSON.stringify({ type, risk, started: Date.now(), checks: [] }),
            { flag: 'wx', mode: 0o600 });
        return;
    }

    requireInput(fs.existsSync(active), '먼저 start로 측정을 시작하세요.');
    const task = JSON.parse(fs.readFileSync(active, 'utf8'));
    if (command === 'finish') {
        const [cause = 'unknown', rework, requests] = args;
        requireInput(args.length <= 3 && ['none', 'code', 'test', 'environment', 'requirements', 'mixed', 'unknown'].includes(cause),
            'finish [none|code|test|environment|requirements|mixed|unknown] [재작업 횟수] [수정 요청 횟수]');
        const first = stage => task.checks.find(check => check.stage === stage)?.passed ?? null;
        const entry = {
            ...task, durationSeconds: Math.round((Date.now() - task.started) / 1000),
            firstRelatedCheckPassed: first('related'), firstBuildPassed: first('build'),
            failureCategory: cause, reworkCount: count(rework), correctiveRequests: count(requests),
            tokens: null, cost: null
        };
        fs.appendFileSync(path.join(dir, 'metrics.jsonl'), JSON.stringify(entry) + '\n', { mode: 0o600 });
        fs.unlinkSync(active);
        console.log(JSON.stringify(entry));
        return;
    }

    requireInput(['build', 'test', 'jsTest', 'backupTest'].includes(command)
        && (args.length === 0 || (command === 'test' && args.length === 2 && args[0] === '--tests'
            && /^[\w.*$]+$/.test(args[1]))), 'build | test [--tests 패턴] | jsTest | backupTest');
    const start = Date.now();
    const result = spawnSync('./gradlew', [command, ...args], { cwd: root, stdio: 'inherit' });
    task.checks.push({
        stage: command === 'build' ? 'build' : 'related',
        passed: result.status === 0, durationMs: Date.now() - start
    });
    fs.writeFileSync(active, JSON.stringify(task));
    if (result.error) throw result.error;
    process.exitCode = result.status ?? 1;
}

try {
    run();
} catch (error) {
    console.error(error.message);
    process.exitCode = 1;
}
