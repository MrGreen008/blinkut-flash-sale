/* Browser acceptance for the running local Compose gateway. No fixtures are mocked
 * except browser-clock advancement for the five-minute health interval. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright-core');

const base = 'http://localhost:8080';
const token = process.env.MCP_TOKEN;
delete process.env.MCP_TOKEN;
const screenshotDir = 'docs/ui-screenshots';
const expectedErrors = new Set(['401 /mcp', '401 /ops/summary', '409 /api/cart/reserve']);
const failures = [];
const assets = new Set();
const passed = new Set();

function pass(number, description) {
    passed.add(number);
    console.log('PASS ' + number + ' · ' + description);
}

function watch(page) {
    page.on('pageerror', error => failures.push(error.message));
    page.on('console', message => {
        if (message.type() === 'error' && !message.text().startsWith('Failed to load resource')) failures.push(message.text());
    });
    page.on('response', response => {
        if (!response.url().startsWith(base + '/')) return;
        const path = new URL(response.url()).pathname;
        if (['script', 'stylesheet'].includes(response.request().resourceType()) && response.ok()) assets.add(path);
        if (response.status() >= 400 && !expectedErrors.has(response.status() + ' ' + path)) failures.push(response.status() + ' ' + path);
    });
    page.on('requestfailed', request => {
        if (['script', 'stylesheet'].includes(request.resourceType())) failures.push('Asset request failed: ' + new URL(request.url()).pathname);
    });
    return page;
}

const clickResponse = async (page, selector, path) => {
    const [reply] = await Promise.all([
        page.waitForResponse(response => new URL(response.url()).pathname === path),
        page.locator(selector).click()
    ]);
    return reply;
};

const screenshot = (page, name) => page.screenshot({ path: screenshotDir + '/' + name + '.png', fullPage: true });
const theme = page => page.locator('html').getAttribute('data-bs-theme');
const colours = page => page.evaluate(() => [
    document.body, document.querySelector('.work-card'), document.querySelector('.site-header')
].map(element => {
    const css = getComputedStyle(element);
    return [css.backgroundColor, css.color];
}));

async function checkTheme(page, name) {
    if (await theme(page) !== name) await page.locator('#theme-toggle').click();
    assert.equal(await theme(page), name);
}

async function buy(page, qty) {
    await page.locator('#qty').fill(String(qty));
    return clickResponse(page, '#reserve', '/api/cart/reserve');
}

async function stock(page, units) {
    await page.locator('#products').getByText(units + ' available', { exact: true }).waitFor();
}

async function confirmed(page) {
    const response = await clickResponse(page, '#checkout', '/api/checkout');
    assert.equal(response.status(), 200);
    const order = await response.json();
    await page.locator('#step-outcome').getByText('Confirmed', { exact: true }).waitFor();
    return [order, response.request().headers()['idempotency-key']];
}

async function verifyHealth(browser) {
    const context = await browser.newContext();
    const page = watch(await context.newPage());
    await page.clock.install();
    const requests = new Map();
    page.on('request', request => {
        const path = new URL(request.url()).pathname;
        if (path.startsWith('/health/')) requests.set(path, (requests.get(path) || 0) + 1);
    });
    const check = async (count, action) => {
        await action();
        await page.waitForFunction(() => !document.querySelector('#refresh-health')?.disabled &&
            document.querySelector('#health-time')?.textContent.startsWith('Last checked'));
        assert.equal(requests.size, 5);
        assert.ok([...requests.values()].every(value => value === count));
    };
    await check(1, () => page.goto(base));
    await check(2, () => page.locator('#refresh-health').click());
    const last = await page.locator('#health-time').textContent();
    await check(3, () => page.clock.fastForward(300000));
    assert.notEqual(await page.locator('#health-time').textContent(), last);
    await context.close();
    pass(14, 'Initial, manual and timed 300,000 ms health checks each made exactly five requests');
}

async function verifyReference(page, context) {
    for (const service of ['Catalog', 'Inventory', 'Checkout']) {
        await page.locator('#reference-controls').getByRole('button', { name: service }).click();
        await page.locator('.reference-operation').first().waitFor();
        await page.locator('.reference-operation summary').first().click();
        await page.locator('.reference-operation-body').first().getByText('Responses', { exact: true }).waitFor();
        assert.doesNotMatch(await page.locator('#reference-endpoints').textContent(), /\/internal\//);
        const [specPage] = await Promise.all([context.waitForEvent('page'), page.getByRole('link', { name: 'View raw OpenAPI JSON' }).click()]);
        const url = base + '/docs/' + service.toLowerCase();
        await specPage.waitForURL(url, { waitUntil: 'domcontentloaded' });
        assert.ok((await (await specPage.request.get(url)).json()).openapi);
        await specPage.close();
    }
    await screenshot(page, 'api-reference');
    pass(15, 'Three expanded API contracts and three raw JSON links');
}

async function verifyOps(page, context, correlation) {
    await page.goto(base + '/ai-ops');
    await page.getByRole('heading', { name: 'AI Ops Console', exact: true }).waitFor();
    assert.ok(await page.locator('#run-tool').isDisabled());
    assert.equal((await context.request.get(base + '/ops/summary?service=checkout')).status(), 401);
    assert.equal((await context.request.post(base + '/mcp', { data: { jsonrpc: '2.0', id: 1, method: 'initialize' } })).status(), 401);
    await page.locator('#mcp-token').fill('invalid-local-token');
    await page.getByRole('button', { name: 'Show MCP token' }).click();
    assert.equal(await page.locator('#mcp-token').getAttribute('type'), 'text');
    await page.getByRole('button', { name: 'Hide MCP token' }).click();
    assert.equal(await page.locator('#mcp-token').getAttribute('type'), 'password');
    await page.locator('#mcp-connect').click();
    await page.getByText('Unauthorized (HTTP 401)', { exact: false }).waitFor();
    pass(11, 'Invalid and absent credentials received HTTP 401');
    await page.locator('#mcp-token').fill(token);
    await page.locator('#mcp-connect').click();
    await page.getByText('Connected · MCP', { exact: false }).waitFor();
    await page.getByText('Last updated', { exact: false }).waitFor();
    assert.equal(await page.locator('#mcp-token').inputValue(), '');
    const summaryReply = page.waitForResponse(response => response.url().endsWith('/ops/summary?service=inventory'));
    await page.locator('#summary-service').selectOption('inventory');
    assert.equal((await (await summaryReply).json()).service, 'inventory');
    await page.waitForFunction(() => !document.querySelector('#summary-refresh').disabled);
    pass(12, 'Valid bearer, protocol discovery, and authenticated service summary');
    const tools = {
        'get_service_metrics': 'requests_estimate',
        'search_service_logs': 'logs',
        'trace_correlation_id': 'logs',
        'get_consumer_lag': 'series',
        'analyze_checkout_errors': 'current'
    };
    for (const [tool, expected] of Object.entries(tools)) {
        await page.locator('[data-tool="' + tool + '"]').click();
        if (tool === 'trace_correlation_id') await page.locator('#correlation').fill(correlation);
        await page.locator('#run-tool').click();
        await page.waitForFunction(() => {
            const feedback = document.querySelector('#ops-feedback');
            return feedback.classList.contains('alert-danger') || feedback.textContent === 'Tool response received.';
        }, null, { timeout: 65000 });
        assert.equal(await page.locator('#ops-feedback').textContent(), 'Tool response received.', tool);
        const payload = JSON.parse(await page.locator('#raw-result').textContent());
        const data = payload.structuredContent || JSON.parse(payload.content[0].text);
        assert.ok(Object.hasOwn(data, expected), tool + ' result shape');
        assert.ok(!JSON.stringify(payload).includes(token));
        console.log('  Real MCP call succeeded · ' + tool);
    }
    await page.locator('#raw-viewer summary').click();
    await page.locator('#raw-result').waitFor();
    await page.locator('#raw-viewer summary').click();
    await screenshot(page, 'ops-console');
    await page.locator('#copy-results').click();
    await page.getByText('Sanitized MCP response copied.', { exact: true }).waitFor();
    await page.locator('#clear-results').click();
    await page.locator('#mcp-clear').click();
    assert.equal(await page.locator('#raw-result').textContent(), '');
    assert.ok(await page.locator('#run-tool').isDisabled());
    assert.ok(await page.evaluate(() => Object.keys(localStorage).every(key => key === 'blinkut-theme') &&
        sessionStorage.length === 0 && document.cookie === ''));
    pass(13, 'Five real tool invocations, expandable JSON, copy, clear and disconnect');
}

async function main() {
    assert.ok(token, 'Set MCP_TOKEN privately before running browser acceptance.');
    await fs.mkdir(screenshotDir, { recursive: true });
    const browser = await chromium.launch({ channel: 'chrome' });
    try {
        const context = await browser.newContext({
            viewport: { width: 1366, height: 980 }, colorScheme: 'light', reducedMotion: 'reduce',
            permissions: ['clipboard-read', 'clipboard-write']
        });
        const page = watch(await context.newPage());
        await page.goto(base + '/?utm_source=chatgpt.com#catalog');
        assert.equal(await theme(page), 'light');
        const light = await colours(page);
        pass(1, 'Light theme on first visit');
        await page.locator('#theme-toggle').focus();
        await page.keyboard.press('Enter');
        assert.equal(await theme(page), 'dark');
        const dark = await colours(page);
        for (let i = 0; i < light.length; i++) {
            assert.notEqual(light[i][0], dark[i][0]);
            assert.notEqual(light[i][1], dark[i][1]);
        }
        pass(2, 'Keyboard toggle changes computed body, card and nav background and foreground colours');
        await page.reload();
        assert.deepEqual(await colours(page), dark);
        pass(3, 'Reload preserves dark mode');
        await page.locator('#theme-toggle').click();
        assert.deepEqual(await colours(page), light);
        pass(4, 'Sun restores light mode');

        await page.locator('#dashboard-nav').getByRole('link', { name: 'AI Ops', exact: true }).click();
        await page.waitForURL(base + '/ai-ops');
        await page.getByRole('heading', { name: 'AI Ops Console', exact: true }).waitFor();
        pass(5, 'Top nav opens the real AI Ops console');
        await screenshot(page, 'ops-light');
        await checkTheme(page, 'dark');
        await screenshot(page, 'ops-dark');
        await page.getByRole('link', { name: 'Back to Blinkut' }).click();
        await page.waitForURL(base + '/');
        assert.equal(await theme(page), 'dark');
        await page.getByRole('link', { name: 'Open AI Ops console' }).click();
        await page.waitForURL(base + '/ai-ops');
        pass(6, 'Developer Resources opens the same console');
        await page.setExtraHTTPHeaders({ 'Cache-Control': 'no-cache' });
        assert.equal((await page.goto(base + '/ai-ops')).status(), 200);
        assert.equal((await page.reload()).status(), 200);
        pass(7, 'Direct navigation and cache-bypassing refresh');
        assert.equal((await page.goto(base + '/ai-ops/')).status(), 200);
        pass(8, 'Trailing-slash route');
        const guide = page.getByRole('link', { name: 'AI Ops guide', exact: true });
        assert.equal(await guide.getAttribute('href'), 'https://github.com/MrGreen008/blinkut-flash-sale/blob/dev/docs/ai-ops.md');
        await page.getByRole('link', { name: 'Blinkut home' }).click();
        await page.waitForURL(base + '/');
        pass(9, 'Back link and logo both return to Blinkut');
        for (const asset of ['/theme.js', '/ops.js', '/reference.js', '/demo.css', '/vendor/bootstrap-5.3.9.min.css']) assert.ok(assets.has(asset), asset);
        pass(10, 'Required JavaScript and CSS loaded successfully');

        await checkTheme(page, 'light');
        await page.getByRole('button', { name: 'Evaluator setup' }).click();
        await page.locator('#seed-store').fill('ui-8080-' + Date.now());
        await page.locator('#seed-product').fill('festival-box');
        await page.locator('#stock').fill('5');
        assert.equal((await clickResponse(page, '#setup', '/api/eval/setup')).status(), 200);
        await page.locator('#setup-modal').waitFor({ state: 'hidden' });
        pass(16, 'Fresh isolated store seeded with five units');
        await stock(page, 5);
        pass(17, 'Catalog automatically shows five available');
        await screenshot(page, 'desktop-catalog');
        await checkTheme(page, 'dark');
        await screenshot(page, 'desktop-dark');
        await checkTheme(page, 'light');

        const reservation = await buy(page, 1);
        assert.equal(reservation.status(), 200);
        const correlation = reservation.request().headers()['x-correlation-id'];
        await stock(page, 4);
        pass(18, 'Real stock converged to four without manual refresh');
        const [order, key] = await confirmed(page);
        pass(19, 'Checkout confirmed through automatic order polling');
        await screenshot(page, 'desktop-confirmed');
        const replay = await clickResponse(page, '#checkout', '/api/checkout');
        assert.equal((await replay.json()).id, order.id);
        assert.equal(replay.request().headers()['idempotency-key'], key);
        await page.getByText('Replay returned the same order ID', { exact: false }).waitFor();
        await stock(page, 4);
        pass(20, 'Replay reused checkout key and order ID and left stock at four');
        assert.equal((await buy(page, 5)).status(), 409);
        await page.locator('#result').getByText('Insufficient stock', { exact: false }).waitFor();
        assert.doesNotMatch(await page.locator('#transaction-fields').textContent(), /Order ID|Reservation ID|CONFIRMED/);
        assert.ok(await page.locator('#checkout').isDisabled());
        assert.ok(await page.locator('#poll').isDisabled());
        assert.ok((await page.locator('#last-order').textContent()).includes(order.id));
        await screenshot(page, 'desktop-rejected');
        pass(21, 'Oversized request rejected with clean current state and separate history');
        assert.equal((await buy(page, 4)).status(), 200);
        await confirmed(page);
        await stock(page, 0);
        pass(22, 'Remaining four purchased and actual stock converged to zero');
        await page.locator('#products').getByText('Sold out', { exact: true }).waitFor();
        assert.equal((await buy(page, 1)).status(), 409);
        assert.ok(await page.locator('#checkout').isDisabled());
        pass(23, 'Sold-out badge and subsequent HTTP 409');

        await verifyReference(page, context);
        await verifyHealth(browser);
        const ops = watch(await context.newPage());
        await verifyOps(ops, context, correlation);

        for (const width of [320, 375, 768, 1024, 1100, 1366, 1920]) {
            for (const target of [page, ops]) {
                await target.setViewportSize({ width, height: 900 });
                for (const appearance of ['light', 'dark']) {
                    await checkTheme(target, appearance);
                    assert.ok(await target.evaluate(() => document.documentElement.scrollWidth <= innerWidth), target.url() + ' overflows at ' + width + ' / ' + appearance);
                }
            }
        }
        await page.setViewportSize({ width: 375, height: 830 });
        await ops.setViewportSize({ width: 375, height: 830 });
        await page.getByRole('button', { name: 'Toggle navigation' }).click();
        await page.locator('#dashboard-nav').getByRole('link', { name: 'AI Ops', exact: true }).waitFor();
        await screenshot(page, 'mobile-catalog');
        await screenshot(ops, 'mobile-ops');
        pass(24, 'Both themes and pages fit all requested widths and simulated right-docked DevTools width');
        assert.deepEqual(failures, []);
        pass(25, 'No unexpected failures in console, JavaScript/CSS requests or navigation');
        assert.equal(passed.size, 25);
        console.log('PASS · all 25 acceptance checks');
    } finally {
        await browser.close();
    }
}

main().catch(error => {
    console.error('FAIL · ' + error.message);
    process.exitCode = 1;
});
