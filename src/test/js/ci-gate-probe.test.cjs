const test = require('node:test');
const assert = require('node:assert/strict');

test('CI 병합 차단 확인용 임시 실패', () => {
    assert.fail('SSAMS_CI_GATE_PROBE');
});
