const byId = id => document.getElementById(id);
const value = id => byId(id).value.trim();
let connection;
let task;
let sequence = 0;
let output;
let selectedTool = 'analyze_checkout_errors';
const toolButtons = [...document.querySelectorAll('#tool-controls button')];
const toolActions = {
    analyze_checkout_errors: 'Analyse checkout errors',
    get_service_metrics: 'Load service metrics',
    search_service_logs: 'Search service logs',
    trace_correlation_id: 'Trace correlation ID',
    get_consumer_lag: 'Load consumer lag'
};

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
    const reply = response.headers.get('Content-Type')?.includes('text/event-stream')
        ? await readEventReply(response, message.id)
        : await response.json();
    if (reply.id !== message.id || reply.jsonrpc !== '2.0') throw new Error('Unexpected response from MCP.');
    if (reply.error) throw new Error('MCP rejected the request.');
    return reply.result;
}

async function readEventReply(response, id) {
    const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
    let pending = '';
    try {
        for (;;) {
            const { value, done } = await reader.read();
            if (done) throw new Error('MCP stream ended before the response.');
            pending += value;
            let separator;
            while ((separator = pending.match(/\r?\n\r?\n/))) {
                const event = pending.slice(0, separator.index);
                pending = pending.slice(separator.index + separator[0].length);
                const data = event.split(/\r?\n/).filter(line => line.startsWith('data:'))
                    .map(line => line.slice(5).trimStart()).join('\n');
                if (data) {
                    const reply = JSON.parse(data);
                    if (reply.id === id) return reply;
                }
            }
        }
    } finally {
        reader.cancel().catch(() => {});
        reader.releaseLock();
    }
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
    const discovery = await invoke(client, 'tools/list', {}, signal);
    client.tools = new Set(discovery.tools.map(tool => tool.name));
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
    const canRun = connection?.tools.has(selectedTool);
    byId('mcp-connect').disabled = Boolean(task);
    byId('mcp-token').disabled = Boolean(task);
    byId('mcp-reveal').disabled = Boolean(task);
    byId('summary-service').disabled = Boolean(task || !connection);
    byId('summary-refresh').disabled = Boolean(task || !connection);
    byId('run-tool').disabled = Boolean(task || !canRun);
    byId('run-tool').textContent = task ? 'Working…' : toolActions[selectedTool];
    byId('copy-results').disabled = !output;
    byId('clear-results').disabled = !output || Boolean(task);
    for (const button of toolButtons) button.disabled = Boolean(task);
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
    showToken(false);
    byId('mcp-connection').textContent = 'Disconnected';
    byId('summary-status').textContent = 'Connect to load the recent 10-minute summary.';
    byId('summary-results').replaceChildren();
    resetOutput();
}

function showToken(show) {
    byId('mcp-token').type = show ? 'text' : 'password';
    byId('mcp-reveal').setAttribute('aria-pressed', String(show));
    byId('mcp-reveal').textContent = show ? 'Hide' : 'Show';
    byId('mcp-reveal').setAttribute('aria-label', show ? 'Hide MCP token' : 'Show MCP token');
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
    const tool = selectedTool;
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
    ? quantityFormat.format(Number(input)) : 'No data available';
const percent = input => input == null ? 'No data available' : number(input * 100) + '%';
const utc = iso => iso ? new Date(iso).toISOString().replace('T', ' ').replace('Z', ' UTC') : 'No data available';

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

function traceResults(logs) {
    if (!logs?.length) return element('p', 'No matching correlation events in this window.', 'text-body-secondary');
    const list = element('ol', null, 'trace-timeline list-unstyled');
    for (const row of [...logs].sort((a, b) => Date.parse(a.timestamp_utc) - Date.parse(b.timestamp_utc))) {
        const entry = element('li');
        const time = element('time', utc(row.timestamp_utc), 'small text-body-secondary');
        time.dateTime = row.timestamp_utc;
        entry.append(time, element('div', [row.service, row.operation, row.outcome, row.level, row.exception]
            .filter(Boolean).join(' · ')));
        if (row.order_id) entry.append(element('code', 'Order ' + row.order_id));
        list.append(entry);
    }
    return list;
}

function metricCards(data) {
    return facts([
        ['Requests (estimated)', number(data.requests_estimate)],
        ['Requests per second', number(data.requests_per_second)],
        ['HTTP 5xx rate', percent(data.http_5xx_fraction)],
        ['P95 latency (seconds)', number(data.p95_seconds)]
    ]);
}

async function loadSummary(signal) {
    const service = value('summary-service');
    const status = byId('summary-status');
    const target = byId('summary-results');
    status.textContent = 'Loading ' + service + ' summary…';
    target.replaceChildren();
    try {
        const response = await fetch('/ops/summary?service=' + encodeURIComponent(service), {
            headers: { Authorization: 'Bearer ' + connection.token },
            cache: 'no-store', signal: AbortSignal.any([signal, AbortSignal.timeout(25000)])
        });
        if (!response.ok) throw new McpHttpError(response.status);
        const data = await response.json();
        if (signal.aborted) return;
        target.append(metricCards(data));
        if (data.note) target.append(element('p', data.note, 'small text-body-secondary mb-0'));
        status.textContent = 'Last updated ' + utc(data.end_utc);
    } catch (error) {
        if (signal.aborted) return;
        if (error.status === 401) throw error;
        status.textContent = 'No data available. ' + friendlyError(error);
    }
}

function metrics(data, target) {
    target.append(metricCards(data));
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
    target.append(table(['Window', 'Terminal orders (est.)', 'Failed orders (est.)', 'Failure rate', 'HTTP 5xx (est.)', 'HTTP 5xx rate'],
        [['Current', data.current], ['Preceding', data.baseline]].map(([name, row]) =>
            [name, number(row?.terminal_orders_estimate), number(row?.failed_orders_estimate),
                percent(row?.failure_fraction), number(row?.http_5xx_estimate), percent(row?.http_5xx_fraction)]), 'Checkout incident comparison'));
    target.append(element('h3', 'Payment and inventory evidence (estimates)', 'result-heading'), facts([
        ['Payment failures', number(data.payment_failures_estimate)], ['Payment timeouts', number(data.payment_timeouts_estimate)],
        ['Compensations', number(data.compensations_estimate)], ['Inventory rejections', number(data.inventory_rejections_estimate)]
    ]));
    const observed = [data.current?.failed_orders_estimate, data.current?.http_5xx_estimate, data.payment_failures_estimate,
        data.payment_timeouts_estimate, data.compensations_estimate, data.inventory_rejections_estimate]
        .some(count => count > 0) || data.representative_logs?.length;
    target.append(element('h3', 'Assessment', 'result-heading'),
        element('p', observed ? data.potential_root_cause || 'Insufficient evidence to identify a root cause.'
            : 'No checkout failure evidence was observed in this window. Missing samples limit this assessment.'));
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
    if (tool === 'search_service_logs') target.append(logResults(data.logs, 'Sanitized service logs'));
    if (tool === 'trace_correlation_id') {
        target.append(element('p', 'Correlated service logs ordered by timestamp.', 'small text-body-secondary'), traceResults(data.logs));
    }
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
        feedback(client.tools.has(selectedTool) ? 'Connected. Choose a read-only tool and run it.'
            : 'Connected. The server did not advertise this tool.', 'success');
        await loadSummary(signal);
    });
});

byId('mcp-clear').addEventListener('click', () => {
    disconnect();
    feedback('Disconnected. The token and results have been cleared.');
});
byId('mcp-reveal').addEventListener('click', () => showToken(byId('mcp-token').type === 'password'));
window.addEventListener('pagehide', disconnect);
byId('summary-service').addEventListener('change', () => runTask(loadSummary));
byId('summary-refresh').addEventListener('click', () => runTask(loadSummary));

byId('tool-form').addEventListener('submit', event => {
    event.preventDefault();
    const tool = selectedTool;
    if (task || !connection?.tools.has(tool)) return;
    const args = toolArguments(tool);
    if (!args) return feedback('Choose an end time after the start, with a window of at most two hours.', 'danger');
    if (args.end_time && Date.parse(args.end_time) > Date.now() + 60000) {
        return feedback('Choose an end time in the past.', 'danger');
    }
    resetOutput();
    feedback('Running ' + toolButtons.find(button => button.dataset.tool === tool).textContent.toLowerCase() + '…', 'info');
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
byId('clear-results').addEventListener('click', () => {
    resetOutput();
    feedback('Results cleared. Run another investigation when ready.');
});
for (const button of toolButtons) {
    button.addEventListener('click', () => {
        selectedTool = button.dataset.tool;
        for (const control of toolButtons) {
            control.classList.toggle('active', control === button);
            control.setAttribute('aria-pressed', String(control === button));
        }
        resetOutput();
        syncFields();
        feedback(!connection ? 'Connect with an MCP token to run this tool.'
            : connection.tools.has(selectedTool) ? 'Set the inputs and run the selected tool.'
                : 'The connected MCP server did not advertise this tool.');
    });
}
byId('recent-window').addEventListener('click', defaultWindow);
byId('timezone').textContent = 'Local input · ' + Intl.DateTimeFormat().resolvedOptions().timeZone + '. Results show UTC.';
defaultWindow();
syncFields();
showToken(false);
syncControls();
