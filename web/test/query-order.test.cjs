const assert = require('node:assert/strict');
const { test } = require('node:test');
const { join } = require('node:path');
const { chromium } = require('playwright-core');

const pageUrl = 'http://dashboard.test/';
const files = { '/': 'index.html', '/app.js': 'app.js', '/style.css': 'style.css' };

test('only the newest dashboard query updates the result', { timeout: 75_000 }, async t => {
    const browser = await chromium.launch({
        executablePath: process.env.CHROME_BIN || 'google-chrome',
        timeout: 30_000
    });
    try {
        for (const lateBody of ['{"metric":"slow","points":[]}', 'invalid JSON']) {
            await t.test(lateBody === 'invalid JSON' ? 'stale error' : 'stale success', async () => {
                const page = await browser.newPage();
                page.setDefaultTimeout(10_000);
                try {
                    await page.addInitScript(() => {
                        const original = Response.prototype.json;
                        Response.prototype.json = function () {
                            const parsing = original.call(this);
                            const metric = new URL(this.url).searchParams.get('metric');
                            if (metric === 'slow' || metric === 'broken') {
                                const afterHandlers = () => setTimeout(() => {
                                    document.body.dataset.finishedQuery = metric;
                                }, 0);
                                parsing.then(afterHandlers, afterHandlers);
                            }
                            return parsing;
                        };
                    });
                    let releaseSlow;
                    const gate = new Promise(resolve => { releaseSlow = resolve; });
                    try {
                        await page.route('**/*', async route => {
                            const url = new URL(route.request().url());
                            if (Object.hasOwn(files, url.pathname)) {
                                return route.fulfill({ path: join(__dirname, '..', files[url.pathname]) });
                            }
                            if (url.pathname === '/health') return route.fulfill({ json: { segments: 0 } });
                            if (url.pathname !== '/query') return route.fulfill({ status: 404 });
                            const metric = url.searchParams.get('metric');
                            if (metric === 'slow') {
                                await gate;
                                return route.fulfill({ contentType: 'application/json', body: lateBody });
                            }
                            if (metric === 'broken') return route.fulfill({ body: 'invalid JSON' });
                            if (metric === 'unavailable') return route.fulfill({ status: 503, body: 'offline' });
                            return route.fulfill({ json: { metric, points: [] } });
                        });
                        await page.goto(pageUrl);
                        const query = page.locator('#query-metric');
                        const button = page.locator('#run-query-btn');
                        const output = page.locator('#query-output');
                        const submit = async metric => {
                            await query.fill(metric);
                            await Promise.all([
                                page.waitForRequest(req => new URL(req.url()).searchParams.get('metric') === metric),
                                button.click()
                            ]);
                        };
                        await submit('slow');
                        await submit('fast');
                        await page.waitForFunction(() => document.querySelector('#query-output').textContent.includes('"fast"'));
                        releaseSlow();
                        await page.waitForFunction(() => document.body.dataset.finishedQuery === 'slow');
                        assert.equal(JSON.parse(await output.textContent()).metric, 'fast', 'late reply replaced the newer result');

                        await submit('broken');
                        await page.waitForFunction(() => document.body.dataset.finishedQuery === 'broken');
                        const fallback = JSON.parse(await output.textContent());
                        assert.equal(fallback.source, 'simulated demo');
                        assert.equal(fallback.metric, 'broken');
                        assert.equal(fallback.aggregation, 'AVG');
                        assert.equal(fallback.window, '5s');
                        assert.ok(fallback.points.length > 0);

                        await submit('unavailable');
                        await page.waitForFunction(() => document.querySelector('#query-output').textContent === 'Query failed (HTTP 503).');
                    } finally {
                        releaseSlow();
                    }
                } finally {
                    await page.close();
                }
            });
        }
    } finally {
        await browser.close();
    }
});
