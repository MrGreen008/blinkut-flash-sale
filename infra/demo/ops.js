const byId = id => document.getElementById(id);
const value = id => byId(id).value.trim();
let connection;
let task;
let sequence = 0;
let output;

class McpHttpError extends Error {
    constructor(status) {
        super('MCP request returned HTTP ' + status + '.');
        this.status = status;
    }
}

async function invoke(client, method, params, signal) {
    const notification = method === 'notifications/initialized';
    const message = { jsonrpc: '2.0', method, params };
    if (!notification) message.id = ++sequence;
    const headers = {
        'Content-Type': 'application/json', Accept: 'application/json, text/event-stream',
        Authorization: 'Bearer ' + client.token
    };
    if (client.version) headers['MCP-Protocol-Version'] = client.version;
    if (client.sessionId) headers['Mcp-Session-Id'] = client.sessionId;
    const response = await fetch('/mcp', {
        method: 'POST', headers, body: JSON.stringify(message), cache: 'no-store',
        signal: AbortSignal.any([signal, AbortSignal.timeout(65000)])
    });
    if (!response.ok) throw new McpHttpError(response.status);
    client.sessionId = response.headers.get('Mcp-Session-Id') || client.sessionId;
    if (notification) return;
    const reply = await response.json(); // The existing MCP endpoint uses json_response=True.
    if (reply.id !== message.id || reply.jsonrpc !== '2.0') throw new Error('Unexpected response from MCP.');
    if (reply.error) throw new Error('MCP rejected the request.');
    return reply.result;
}

async function connect(token, signal) {
    const client = { token };
    // Mirrors ops-mcp/client.py: initialize, acknowledge, then call the tool.
    const initial = await invoke(client, 'initialize', {
        protocolVersion: '2025-06-18', capabilities: {},
        clientInfo: { name: 'blinkut-browser', version: '1.0' }
    }, signal);
    if (!initial?.protocolVersion) throw new Error('MCP protocol negotiation failed.');
    client.version = initial.protocolVersion;
    await invoke(client, 'notifications/initialized', {}, signal);
    return client;
}

function element(tag, text, className) {
    const node = document.createElement(tag);
    if (text != null) node.textContent = text;
    if (className) node.className = className;
    return node;
}

function feedback(message, tone = 'light') {
    byId('ops-feedback').className = 'alert mt-2 alert-' + tone;
    byId('ops-feedback').textContent = message;
}

function syncControls() {
    byId('mcp-connect').disabled = Boolean(task);
    byId('mcp-token').disabled = Boolean(task);
    byId('run-tool').disabled = Boolean(task || !connection);
    byId('copy-results').disabled = !output;
}

function resetOutput() {
    output = undefined;
    byId('ops-results').replaceChildren();
    byId('raw-viewer').hidden = true;
    byId('raw-viewer').open = false;
    byId('raw-result').textContent = '';
    syncControls();
}

function disconnect() {
    task?.abort();
    task = undefined;
    connection = undefined;
    byId('mcp-token').value = '';
    byId('mcp-connection').textContent = 'Disconnected';
    resetOutput();
}

function friendlyError(error) {
    if (error.status === 401) return 'Unauthorized (HTTP 401). Enter the private MCP token and reconnect.';
    if (error.status === 429) return 'The MCP gateway is busy (HTTP 429). Wait briefly before retrying.';
    if (error.status === 404) return 'The MCP endpoint or session is unavailable (HTTP 404). Reconnect and try again.';
    if (error.name === 'TimeoutError') return 'The MCP request timed out. Try a shorter window or retry.';
    if (error instanceof McpHttpError) return error.message;
    return 'MCP could not complete the request. Check the inputs and service availability.';
}

async function runTask(handler) {
    if (task) return;
    const current = new AbortController();
    task = current;
    syncControls();
    try {
        await handler(current.signal);
    } catch (error) {
        if (current.signal.aborted) return;
        if (error.status === 401 || error.status === 404) disconnect();
        if (!connection) byId('mcp-connection').textContent = 'Disconnected';
        feedback(friendlyError(error), 'danger');
    } finally {
        if (task === current) task = undefined;
        syncControls();
    }
}

function localDate(date) {
    const shifted = new Date(date.valueOf() - date.getTimezoneOffset() * 60000);
    return shifted.toISOString().slice(0, 19);
}

function defaultWindow() {
    const end = new Date();
    byId('start-time').value = localDate(new Date(end.valueOf() - 15 * 60000));
    byId('end-time').value = localDate(end);
}

function syncFields() {
    const tool = value('tool');
    for (const [id, show] of [
        ['service-field', ['get_service_metrics', 'search_service_logs'].includes(tool)],
        ['time-fields', tool !== 'get_consumer_lag'],
        ['severity-field', tool === 'search_service_logs'],
        ['correlation-field', tool === 'trace_correlation_id'],
        ['lag-field', tool === 'get_consumer_lag']
    ]) {
        const field = byId(id);
        field.hidden = !show;
        for (const control of field.querySelectorAll('input, select')) control.disabled = !show;
    }
}

function toolArguments(tool) {
    if (tool === 'get_consumer_lag') return { time_window_minutes: Number(value('lag-minutes')) };
    const start = new Date(value('start-time'));
    const end = new Date(value('end-time'));
    if (!(end > start) || end - start > 2 * 60 * 60 * 1000) return;
    const args = { start_time: start.toISOString(), end_time: end.toISOString() };
    if (['get_service_metrics', 'search_service_logs'].includes(tool)) args.service = value('ops-service');
    if (tool === 'search_service_logs' && value('severity')) args.severity = value('severity');
    if (tool === 'trace_correlation_id') args.correlation_id = value('correlation');
    return args;
}

const quantityFormat = new Intl.NumberFormat('en', { maximumSignificantDigits: 5 });
const number = input => input != null && input !== '' && Number.isFinite(Number(input))
    ? quantityFormat.format(Number(input)) : 'No data';
const percent = input => input == null ? 'No data' : number(input * 100) + '%';
const utc = iso => iso ? iso.replace('T', ' ').replace(/(?:Z|\+00:00)$/, ' UTC') : 'No data';

function table(headers, rows, caption) {
    const wrapper = element('div', null, 'table-responsive');
    const grid = element('table', null, 'table table-sm align-middle ops-table');
    grid.append(element('caption', caption, 'visually-hidden'));
    const header = grid.createTHead().insertRow();
    for (const label of headers) {
        const cell = element('th', label);
        cell.scope = 'col';
        header.append(cell);
    }
    const body = grid.createTBody();
    for (const row of rows) {
        const record = body.insertRow();
        for (const cell of row) record.insertCell().textContent = cell ?? '—';
    }
    wrapper.append(grid);
    return wrapper;
}

function facts(items) {
    const list = element('dl', null, 'ops-summary');
    for (const [label, data] of items) {
        const item = element('div');
        item.append(element('dt', label), element('dd', data));
        list.append(item);
    }
    return list;
}

function logResults(logs, caption) {
    if (!logs?.length) return element('p', 'No matching log records in this window.', 'text-body-secondary');
    const sorted = [...logs].sort((a, b) => a.timestamp_utc.localeCompare(b.timestamp_utc));
    return table(['Time (UTC)', 'Service', 'Severity', 'Event details'], sorted.map(row => [
        utc(row.timestamp_utc), row.service, row.level,
        [row.operation, row.outcome, row.exception, row.order_id && 'Order ' + row.order_id,
            row.correlation_id && 'Correlation ' + row.correlation_id].filter(Boolean).join(' · ')
    ]), caption);
}

function metrics(data, target) {
    target.append(facts([
        ['Requests (estimated)', number(data.requests_estimate)],
        ['Requests per second', number(data.requests_per_second)],
        ['HTTP 5xx rate', percent(data.http_5xx_fraction)],
        ['P95 latency (seconds)', number(data.p95_seconds)]
    ]));
    target.append(element('h3', 'HTTP status distribution', 'result-heading'));
    target.append(data.statuses?.length ? table(['HTTP status', 'Estimated requests'],
        data.statuses.map(row => [row.status, number(row.estimate)]), 'HTTP status distribution') :
        element('p', 'No matching HTTP status samples.', 'text-body-secondary'));
}

function lag(data, target) {
    const series = data.series?.filter(item => item.values?.length);
    if (!series?.length) {
        target.append(element('p', 'No consumer lag samples in this window.', 'text-body-secondary'));
        return;
    }
    for (const row of series) {
        const job = row.metric?.job || 'Consumer';
        const latest = row.values.at(-1);
        const details = element('details', null, 'order-details');
        details.append(element('summary', job + ' · latest ' + number(latest[1]) + ' records'));
        details.append(table(['Time (UTC)', 'Fetch lag (records)'], row.values.map(([seconds, count]) =>
            [utc(new Date(seconds * 1000).toISOString()), number(count)]), job + ' consumer lag samples'));
        target.append(details);
    }
}

function incident(data, target) {
    target.append(table(['Window', 'Terminal orders (est.)', 'Failed orders (est.)', 'Failure rate', 'HTTP 5xx rate'],
        [['Current', data.current], ['Preceding', data.baseline]].map(([name, row]) =>
            [name, number(row?.terminal_orders_estimate), number(row?.failed_orders_estimate),
                percent(row?.failure_fraction), percent(row?.http_5xx_fraction)]), 'Checkout incident comparison'));
    target.append(element('h3', 'Payment and inventory evidence (estimates)', 'result-heading'), facts([
        ['Payment failures', number(data.payment_failures_estimate)], ['Payment timeouts', number(data.payment_timeouts_estimate)],
        ['Compensations', number(data.compensations_estimate)], ['Inventory rejections', number(data.inventory_rejections_estimate)]
    ]));
    target.append(element('h3', 'Assessment', 'result-heading'),
        element('p', data.potential_root_cause || 'Insufficient evidence to identify a root cause.'));
    if (data.correlation_ids?.length) {
        const list = element('ul', null, 'small');
        for (const id of data.correlation_ids) list.append(element('li', id));
        target.append(element('h3', 'Related correlation IDs', 'result-heading'), list);
    }
    target.append(element('h3', 'Supporting log records', 'result-heading'), logResults(data.representative_logs, 'Incident evidence'));
}

function renderResult(tool, data, payload) {
    const target = byId('ops-results');
    if (data.start_utc && data.end_utc) target.append(element('p', utc(data.start_utc) + ' → ' + utc(data.end_utc), 'result-window'));
    if (tool === 'get_service_metrics') metrics(data, target);
    if (tool === 'get_consumer_lag') lag(data, target);
    if (tool === 'analyze_checkout_errors') incident(data, target);
    if (tool === 'search_service_logs' || tool === 'trace_correlation_id') target.append(logResults(data.logs, 'Sanitized service logs'));
    if (data.note || data.uncertainty) target.append(element('p', data.note || data.uncertainty, 'small text-body-secondary mt-2'));
    output = JSON.stringify(payload, null, 2);
    byId('raw-result').textContent = output;
    byId('raw-viewer').hidden = false;
    feedback('Tool response received.', 'success');
}

byId('mcp-access').addEventListener('submit', event => {
    event.preventDefault();
    const token = value('mcp-token');
    if (!token || task) return;
    disconnect();
    feedback('Connecting to MCP…', 'info');
    runTask(async signal => {
        const client = await connect(token, signal);
        if (signal.aborted) return;
        connection = client;
        byId('mcp-connection').textContent = 'Connected · MCP ' + client.version;
        feedback('Connected. Choose a read-only tool and run it.', 'success');
    });
});

byId('mcp-clear').addEventListener('click', () => {
    disconnect();
    feedback('Disconnected. The token and results have been cleared.');
});

byId('tool-form').addEventListener('submit', event => {
    event.preventDefault();
    if (task || !connection) return;
    const tool = value('tool');
    const args = toolArguments(tool);
    if (!args) return feedback('Choose an end time after the start, with a window of at most two hours.', 'danger');
    resetOutput();
    feedback('Running ' + byId('tool').selectedOptions[0].textContent.toLowerCase() + '…', 'info');
    runTask(async signal => {
        const result = await invoke(connection, 'tools/call', { name: tool, arguments: args }, signal);
        if (signal.aborted) return;
        if (result?.isError) return feedback('The tool could not retrieve the requested data. Check the parameters and telemetry availability.', 'danger');
        const data = result?.structuredContent || JSON.parse(result?.content?.find(item => item.type === 'text')?.text || 'null');
        if (!data || typeof data !== 'object') throw new Error('Missing tool data.');
        renderResult(tool, data, result);
    });
});

byId('copy-results').addEventListener('click', async () => {
    if (!output) return;
    try {
        await navigator.clipboard.writeText(output);
        feedback('Sanitized MCP response copied.', 'success');
    } catch {
        feedback('Clipboard access is unavailable. Select the text in the raw JSON viewer to copy it.', 'warning');
    }
});
byId('tool').addEventListener('change', syncFields);
byId('recent-window').addEventListener('click', defaultWindow);
byId('timezone').textContent = 'Local input · ' + Intl.DateTimeFormat().resolvedOptions().timeZone + '. Results show UTC.';
defaultWindow();
syncFields();
