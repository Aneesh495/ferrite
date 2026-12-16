const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const { setImmediate } = require('node:timers/promises');
const vm = require('node:vm');

const source = readFileSync(join(__dirname, '..', 'app.js'), 'utf8');

async function query(fetch) {
    const canvas = new Proxy({}, { get: () => () => {} });
    const nodes = new Map();
    function getElementById(id) {
        if (!nodes.has(id)) nodes.set(id, {
            value: id === 'query-metric' ? 'reading' : 'none',
            getContext: () => canvas,
            addEventListener(event, listener) { this[event] = listener; }
        });
        return nodes.get(id);
    }
    vm.runInNewContext(source, {
        fetch,
        document: { getElementById, addEventListener: (_, start) => start() },
        setInterval() {}, requestAnimationFrame() {}
    });
    nodes.get('run-query-btn').click();
    await setImmediate();
    return nodes.get('query-output').textContent;
}

test('a server HTTP error never displays a simulated measurement', async () => {
    for (const json of [async () => ({error: 'Unavailable'}), async () => { throw new SyntaxError(); }]) {
        const output = await query(async () => ({ok: false, status: 503, json}));
        assert.equal(output, 'Query failed (HTTP 503).');
    }
});

test('offline samples are labeled and live results stay unchanged', async () => {
    const fallback = JSON.parse(await query(async () => { throw new Error('offline'); }));
    assert.equal(fallback.source, 'simulated demo');
    assert.ok(fallback.points.length);
    const healthy = { metric: 'reading', points: [{value: 2}] };
    assert.deepEqual(JSON.parse(await query(async () => ({ok: true, json: async () => healthy}))), healthy);
});
