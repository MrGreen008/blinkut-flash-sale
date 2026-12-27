const byId = id => document.getElementById(id);
const value = id => byId(id).value.trim();
const terminal = status => ['CONFIRMED', 'FAILED'].includes(status);
const services = ['catalog', 'inventory', 'checkout', 'payment', 'notification'];
const setupModal = bootstrap.Modal.getOrCreateInstance(byId('setup-modal'));

let buyer;
let lastOrder;
let purchase;
let purchaseAction;
let pollTimer;
let pollCount;
let pollingPurchase;
let catalogController;
let setupBusy = false;

class HttpError extends Error {
    constructor(response) {
        super('HTTP ' + response.status);
        this.status = response.status;
        this.retryAfter = response.headers.get('Retry-After');
    }
}

async function api(path, { body, headers = {}, token, signal } = {}) {
    if (token !== undefined) headers = { ...headers, Authorization: 'Bearer ' + token };
    if (body !== undefined) headers = { ...headers, 'Content-Type': 'application/json' };
    const response = await fetch(path, {
        method: body === undefined ? 'GET' : 'POST',
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000), cache: 'no-store'
    });
    // Health responses may describe a DOWN service with a 503 response.
    if (!response.ok && !path.startsWith('/health/')) throw new HttpError(response);
    return response.json();
}

function errorMessage(error, action) {
    switch (error.status) {
        case 400: return 'Check the IDs and quantities and try again (HTTP 400).';
        case 401:
        case 403: return 'Open evaluator setup and use a valid buyer token (HTTP ' + error.status + ').';
        case 404: return action === 'setup'
            ? 'Evaluator setup is unavailable on this deployment (HTTP 404). You can still use an existing buyer token.'
            : 'The requested resource could not be found (HTTP 404).';
        case 409:
            if (action === 'setup') return 'Stock was not seeded (HTTP 409). Use a fresh allocation or wait for outstanding holds to settle.';
            if (action === 'reserve') return 'Stock could not be reserved (HTTP 409). The item may be sold out or the requested quantity unavailable. Refresh the catalog and try again.';
            if (action === 'checkout') return 'This reservation can no longer be checked out (HTTP 409). Reserve stock again to continue.';
            return 'The request conflicts with current state (HTTP 409).';
        case 429: return error.retryAfter && /^\d+$/.test(error.retryAfter)
            ? 'The service is busy. Try again in ' + error.retryAfter + ' seconds (HTTP 429).'
            : 'The service is busy. Wait briefly and try again (HTTP 429).';
        default:
            if (error instanceof HttpError) return 'The service could not complete the request (' + error.message + '). Try again.';
            if (error.name === 'TimeoutError') return 'The request timed out. Try again.';
            return 'Could not read a response from the service. Try again.';
    }
}

async function busy(id, label, handler) {
    const button = byId(id);
    const original = button.textContent;
    const spinner = document.createElement('span');
    spinner.className = 'spinner-border spinner-border-sm me-2';
    spinner.setAttribute('aria-hidden', 'true');
    button.replaceChildren(spinner, label);
    button.disabled = true;
    try {
        await handler();
    } finally {
        button.textContent = original;
        button.disabled = false;
    }
}

const healthStates = new Map(services.map(name => [name, { status: 'Checking' }]));

function renderHealth() {
    byId('health').replaceChildren(...services.map(name => {
        const state = healthStates.get(name);
        const item = document.createElement('li');
        item.className = 'service-pill';
        item.dataset.service = name;
        const badge = document.createElement('span');
        badge.className = 'badge ' + (state.status === 'UP' ? 'badge-up' :
            ['Checking', 'Unreachable'].includes(state.status) ? 'badge-neutral' : 'badge-issue');
        badge.textContent = state.status;
        item.append(name[0].toUpperCase() + name.slice(1), badge);
        if (state.status === 'Unreachable' && state.last) {
            const stale = document.createElement('small');
            stale.textContent = 'Last ' + state.last.status + ' · stale';
            stale.title = 'Last service response at ' + state.last.at.toLocaleString();
            item.append(stale);
        }
        return item;
    }));
}

function refreshHealth() {
    if (byId('refresh-health').disabled) return;
    return busy('refresh-health', 'Checking…', async () => {
        byId('health-time').textContent = 'Checking services…';
        await Promise.all(services.map(async name => {
            const prior = healthStates.get(name).last;
            try {
                const data = await api('/health/' + name);
                const status = ['UP', 'DOWN', 'OUT_OF_SERVICE', 'UNKNOWN'].includes(data.status) ? data.status : null;
                if (!status) throw new Error('Unrecognized health response');
                healthStates.set(name, { status, last: { status, at: new Date() } });
            } catch {
                healthStates.set(name, { status: 'Unreachable', last: prior });
            }
            renderHealth();
        }));
        byId('health-time').textContent = 'Last checked ' + new Date().toLocaleString();
    });
}
function catalogPlaceholder(title, description, note) {
    byId('products').replaceChildren();
    byId('catalog-empty').hidden = false;
    byId('empty-title').textContent = title;
    byId('empty-description').textContent = description;
    byId('catalog-note').textContent = note;
}

function refreshSelection() {
    for (const button of byId('products').querySelectorAll('button')) {
        const selected = button.dataset.product === value('product');
        button.setAttribute('aria-pressed', String(selected));
        button.textContent = selected ? 'Selected' : 'Select product';
        button.closest('.product-card').classList.toggle('selected', selected);
    }
}

function productCard(product) {
    const column = document.createElement('div');
    column.className = 'col-sm-6';
    // Static markup only. API values go through textContent or dataset.
    column.innerHTML = '<article class="product-card">' +
        '<div class="d-flex align-items-center justify-content-between gap-2">' +
        '<span class="product-icon" aria-hidden="true">▦</span><span class="stock-badge badge"></span></div>' +
        '<h3></h3><p class="stock-count mb-2"></p>' +
        '<button type="button" class="btn btn-sm btn-outline-secondary w-100"></button></article>';
    const badge = column.querySelector('.stock-badge');
    const soldOut = product.available === 0;
    badge.classList.add(soldOut ? 'badge-issue' : 'badge-up');
    badge.textContent = soldOut ? 'Sold out' : 'In stock';
    column.querySelector('h3').textContent = product.product_id;
    column.querySelector('.stock-count').textContent = product.available.toLocaleString() + ' available';
    const button = column.querySelector('button');
    button.dataset.product = product.product_id;
    button.addEventListener('click', () => {
        byId('product').value = product.product_id;
        refreshSelection();
    });
    return column;
}

const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
const projectionDelays = [0, 400, 1000, 2000, 4000, 8000];
let snapshot;
let holdTimer;
let retryTimer;
let authTimer;

function stopCatalog() {
    catalogController?.abort();
    catalogController = undefined;
}

async function refreshCatalog({ store = value('store'), matches, automatic = false } = {}) {
    if (!store || store !== value('store')) return;
    stopCatalog();
    const controller = new AbortController();
    const currentBuyer = buyer;
    catalogController = controller;
    const stale = () => controller.signal.aborted || store !== value('store') || buyer !== currentBuyer;
    const prefix = automatic ? 'Updating stock…' : 'Reading catalog…';
    byId('catalog-note').textContent = prefix;
    if (!snapshot) catalogPlaceholder(prefix, 'Checking the catalog projection.', prefix);

    for (const wait of matches ? projectionDelays : [0]) {
        if (wait) await delay(wait);
        if (stale()) return;
        try {
            const products = await api('/api/stores/' + encodeURIComponent(store) + '/products', {
                token: currentBuyer?.token || '', signal: controller.signal
            });
            if (stale()) return;
            const previous = snapshot?.products;
            snapshot = { store, products };
            if (!products.length) {
                catalogPlaceholder('No products found', 'Check the store ID or read again after stock projects.', prefix);
            } else {
                byId('catalog-empty').hidden = true;
                if (JSON.stringify(previous) !== JSON.stringify(products) || !byId('products').childElementCount) {
                    byId('products').replaceChildren(...products.map(productCard));
                }
                refreshSelection();
                syncOrderControls();
            }
            if (!matches || matches(products)) {
                byId('catalog-note').textContent = 'Stock snapshot for ' + store + ' · Inventory verifies stock at reservation.';
                return;
            }
        } catch (error) {
            if (stale()) return;
            if (rejectsBuyer(error)) {
                flagBuyer(error, currentBuyer);
                break;
            }
            if (matches) continue;
            if (!snapshot) catalogPlaceholder('Catalog unavailable', 'Read the catalog again when you are ready.', '');
            byId('catalog-note').textContent = errorMessage(error, 'browse') + (snapshot ? ' Showing the last snapshot.' : '');
            return;
        }
    }
    if (!stale()) byId('catalog-note').textContent = currentBuyer?.invalid
        ? 'Buyer authentication failed. Use evaluator setup to provide a valid token.'
        : 'Projection could not be verified yet. Read catalog to check again.';
}

function quantityAt(products, product) {
    return products?.find(row => row.product_id === product)?.available;
}

function refreshTransactionStock(current, mode) {
    const { store_id: store, product_id: product, qty } = current.request;
    const baseline = current.baseline;
    let matches;
    if (mode === 'reserve') {
        matches = rows => {
            const available = quantityAt(rows, product);
            return available !== undefined && (baseline === undefined || available <= baseline - qty);
        };
    }
    if (mode === 'restore') {
        matches = rows => quantityAt(rows, product) !== undefined &&
            (baseline === undefined || quantityAt(rows, product) >= baseline);
    }
    if (mode === 'confirm' && baseline !== undefined) {
        matches = rows => quantityAt(rows, product) <= baseline - qty;
    }
    return refreshCatalog({ store, matches, automatic: true });
}

// The reserve response has no expiry timestamp. Refresh the stock view during a
// bounded hold window without using projected stock to declare a hold expired.
function watchHold(current) {
    if (purchase !== current || current.phase !== 'held') return;
    clearTimeout(holdTimer);
    const intervals = [8000, 12000, 10000, 20000, 25000, 25000, 30000, 30000];
    function check() {
        if (purchase !== current || current.phase !== 'held' || current.order) return;
        const wait = intervals.shift();
        if (wait === undefined) return;
        holdTimer = setTimeout(async () => {
            if (purchase !== current || current.phase !== 'held' || current.order) return;
            await refreshTransactionStock(current);
            check();
        }, wait);
    }
    check();
}

function report(message, tone = 'light') {
    byId('result').className = 'alert order-feedback mb-0 alert-' + tone;
    if (byId('result').textContent !== message) byId('result').textContent = message;
}

const activePurchase = () => purchase && (['reserving', 'retry', 'held', 'checkout-retry'].includes(purchase.phase) ||
    (purchase.order && !terminal(purchase.order.status)));
const usableBuyer = () => buyer && !buyer.invalid && (!buyer.expiry || buyer.expiry > Date.now());

function syncOrderControls() {
    const retryingReserve = purchase?.phase === 'retry';
    const waiting = purchase?.retryAt > Date.now();
    const busyPurchase = Boolean(purchaseAction || pollingPurchase || setupBusy);
    byId('reserve').disabled = !usableBuyer() || busyPurchase || Boolean(activePurchase() && !retryingReserve) || (retryingReserve && waiting);
    byId('store').readOnly = Boolean(activePurchase());
    byId('product').readOnly = Boolean(activePurchase());
    byId('qty').readOnly = Boolean(activePurchase());
    for (const button of byId('products').querySelectorAll('button')) button.disabled = Boolean(activePurchase());
    if (purchaseAction !== 'reserve') byId('reserve').textContent = retryingReserve ? 'Retry reservation' : 'Reserve stock';
    byId('checkout').disabled = !usableBuyer() || busyPurchase || waiting ||
        !(purchase?.order || ['held', 'checkout-retry'].includes(purchase?.phase));
    if (purchaseAction !== 'checkout') {
        byId('checkout').textContent = purchase?.order ? 'Replay checkout' : purchase?.phase === 'checkout-retry' ? 'Retry checkout' : 'Checkout';
    }
    byId('poll').disabled = !usableBuyer() || busyPurchase || waiting || !purchase?.order;
    byId('setup').disabled = Boolean(activePurchase() || busyPurchase);
    byId('use-token').disabled = busyPurchase || Boolean(activePurchase() && usableBuyer());
}

async function copyText(button, data, feedback) {
    const label = button.textContent;
    button.disabled = true;
    try {
        await navigator.clipboard.writeText(data);
        button.textContent = 'Copied';
        feedback.textContent = 'Copied to clipboard.';
    } catch {
        button.textContent = 'Copy failed';
        feedback.textContent = 'Clipboard access is unavailable.';
    } finally {
        setTimeout(() => {
            button.textContent = label;
            button.disabled = false;
        }, 1800);
    }
}

function transactionFields(id, current) {
    const fields = byId(id);
    const focusedLabel = fields.contains(document.activeElement) ? document.activeElement.dataset.copyLabel : null;
    fields.replaceChildren();
    if (!current) return;
    for (const [label, data, copyable] of [
        ['Store', current.request.store_id], ['Product', current.request.product_id], ['Quantity', current.request.qty],
        ['Reservation ID', current.reservation?.reservation_id, true],
        ['Order ID', current.order?.id, true], ['Order status', current.order?.status],
        ['Correlation ID', current.reservation && current.correlation, true]
    ]) {
        if (data == null) continue;
        const term = document.createElement('dt');
        const definition = document.createElement('dd');
        term.textContent = label;
        definition.textContent = data;
        if (copyable) {
            const copy = document.createElement('button');
            copy.className = 'btn btn-sm btn-outline-secondary copy-id';
            copy.type = 'button';
            copy.textContent = 'Copy';
            copy.dataset.copyLabel = label;
            copy.setAttribute('aria-label', 'Copy ' + label.toLowerCase());
            copy.addEventListener('click', () => copyText(copy, data, byId('copy-feedback')));
            definition.append(copy);
        }
        fields.append(term, definition);
    }
    if (focusedLabel) [...fields.querySelectorAll('button')].find(button => button.dataset.copyLabel === focusedLabel)?.focus();
}

function renderPurchase() {
    const status = purchase?.order?.status;
    const phase = purchase?.phase;
    const stages = [byId('step-reserve'), byId('step-pay'), byId('step-outcome')];
    const progress = status ? (terminal(status) ? 3 : 2) : ['held', 'checkout-retry'].includes(phase) ? 1 : 0;
    const active = progress === 0 ? 0 : progress === 3 ? 2 : 1;
    stages.forEach((step, index) => {
        if (index === active) step.setAttribute('aria-current', 'step');
        else step.removeAttribute('aria-current');
    });
    stages[0].textContent = {
        reserving: 'Reserving', retry: 'Retry needed', rejected: 'Rejected', unusable: 'Hold unavailable',
        held: 'Reserved', 'checkout-retry': 'Reserved'
    }[phase] || (status ? 'Reserved' : 'Reservation');
    stages[0].classList.toggle('failed', ['rejected', 'unusable'].includes(phase));
    stages[1].textContent = {
        PENDING: 'Payment pending', CONFIRMING: 'Confirming', CANCELLING: 'Releasing stock'
    }[status] || 'Payment';
    stages[2].textContent = { FAILED: 'Failed', CONFIRMED: 'Confirmed' }[status] || 'Outcome';
    stages[2].classList.toggle('failed', status === 'FAILED');
    byId('order-progress').setAttribute('aria-valuenow', String(progress));
    byId('order-progress').setAttribute('aria-valuetext', stages[active].textContent);
    const bar = byId('order-bar');
    bar.style.width = (progress / 3 * 100) + '%';
    bar.classList.toggle('pending', progress === 2);
    bar.classList.toggle('failed', status === 'FAILED');

    byId('order-details').hidden = !purchase;
    if (phase === 'reserving' || phase === 'rejected') byId('order-details').open = true;
    transactionFields('transaction-fields', purchase);
    byId('last-order').hidden = !lastOrder;
    transactionFields('last-order-fields', lastOrder);

    const messages = {
        PENDING: ['Waiting for the payment result. Order status updates automatically.', 'warning'],
        CONFIRMING: ['Confirming the stock reservation.', 'warning'],
        CANCELLING: ['Order cancellation is in progress. Releasing reserved stock.', 'warning'],
        CONFIRMED: ['Order confirmed. Your reservation is complete.', 'success'],
        FAILED: ['Order failed. Checking the catalog for released stock.', 'danger']
    };
    const hold = phase === 'held' ? 'Reserved ' + purchase.request.qty + ' × ' + purchase.request.product_id +
        '. Continue to checkout before the hold expires.' : '';
    const [message, tone] = purchase?.notice || messages[status] ||
        (status ? ['Order status: ' + status, 'light'] : [hold || 'Reserve stock to start your order.', hold ? 'success' : 'light']);
    report(message, tone);
    syncOrderControls();
}

function purchaseHeaders(current, key) {
    const headers = { 'X-Correlation-ID': current.correlation };
    if (key) headers['Idempotency-Key'] = key;
    return headers;
}

function stopPolling() {
    clearTimeout(pollTimer);
    pollTimer = undefined;
}

function retryAfter(error) {
    if (error.status !== 429) return 0;
    const header = error.retryAfter;
    const duration = /^\d+$/.test(header || '') ? Number(header) * 1000 : Date.parse(header) - Date.now();
    return Number.isFinite(duration) && duration >= 0 ? duration : 1500;
}

function setRetry(current, error) {
    current.retryAt = Date.now() + retryAfter(error);
    clearTimeout(retryTimer);
    retryTimer = setTimeout(syncOrderControls, Math.max(0, current.retryAt - Date.now()));
}

function schedulePoll(current, wait = 1500) {
    stopPolling();
    if (purchase !== current || !usableBuyer() || terminal(current.order.status)) return;
    pollTimer = setTimeout(async () => {
        if (purchaseAction || pollingPurchase) return schedulePoll(current);
        const next = await poll(current);
        schedulePoll(current, next);
    }, wait);
}

function updateOrder(current, order, replay) {
    const previous = current.order;
    current.order = order;
    current.phase = 'ordered';
    current.notice = replay && previous?.id === order.id
        ? ['Replay returned the same order ID · ' + order.status + '.', terminal(order.status) && order.status === 'CONFIRMED' ? 'success' : 'info']
        : undefined;
    if (!terminal(previous?.status) && terminal(order.status)) {
        if (order.status === 'CONFIRMED') lastOrder = current;
        refreshTransactionStock(current, order.status === 'FAILED' ? 'restore' : 'confirm');
    }
    renderPurchase();
}

async function poll(current) {
    pollingPurchase = current;
    syncOrderControls();
    try {
        const order = await api('/api/orders/' + encodeURIComponent(current.order.id), {
            headers: purchaseHeaders(current), token: buyer.token
        });
        current.retryAt = 0;
        if (order.status !== current.order.status || current.notice?.[1] === 'danger') {
            pollCount = 0;
            updateOrder(current, order, false);
        } else {
            pollCount += 1;
        }
        return pollCount < 10 ? 1500 : pollCount < 20 ? 5000 : 15000;
    } catch (error) {
        flagBuyer(error, buyer);
        setRetry(current, error);
        current.notice = ['Order status could not be refreshed. ' + errorMessage(error, 'poll'), 'danger'];
        renderPurchase();
        return Math.max(retryAfter(error), Math.min(15000, 1500 * 2 ** Math.min(++pollCount, 4)));
    } finally {
        pollingPurchase = undefined;
        syncOrderControls();
    }
}

async function runPurchaseAction(id, label, handler) {
    if (purchaseAction || pollingPurchase || setupBusy || !usableBuyer()) return;
    purchaseAction = id;
    syncOrderControls();
    try {
        await busy(id, label, handler);
    } finally {
        purchaseAction = undefined;
        syncOrderControls();
    }
}

function tokenClaims(token) {
    try {
        const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
        return JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(payload), char => char.charCodeAt(0))));
    } catch { return {}; }
}

function renderBuyer() {
    const expired = buyer?.expiry && buyer.expiry <= Date.now();
    const recovery = activePurchase() ? 'Use a valid token for this same buyer to resume' : 'Open evaluator setup to continue';
    byId('buyer-status').textContent = expired ? 'Buyer token expired · ' + recovery :
        buyer?.invalid ? 'Buyer token rejected · ' + recovery :
        buyer ? 'Buyer authenticated' : 'Not authenticated';
    byId('buyer-identity').hidden = !buyer;
    byId('buyer-identity').textContent = buyer ?
        ['Buyer ID ' + (buyer.id || 'unavailable'), buyer.expiry ? 'Expires ' + new Date(buyer.expiry).toLocaleString() : 'Expiry unavailable'].join(' · ') : '';
    byId('copy-buyer').disabled = !usableBuyer();
    syncOrderControls();
}

const rejectsBuyer = error => [401, 403].includes(error.status);
function flagBuyer(error, current) {
    if (!rejectsBuyer(error) || !current || current !== buyer) return;
    buyer.invalid = true;
    renderBuyer();
}

function updateBuyer(token, id) {
    const claims = tokenClaims(token);
    stopCatalog();
    if (buyer?.token !== token && purchase && !activePurchase()) {
        stopPolling();
        clearTimeout(holdTimer);
        purchase = undefined;
        renderPurchase();
    }
    clearTimeout(authTimer);
    buyer = { token, id: id || claims.sub, expiry: Number.isFinite(claims.exp) ? claims.exp * 1000 : undefined };
    if (buyer.expiry && buyer.expiry > Date.now()) authTimer = setTimeout(renderBuyer, buyer.expiry - Date.now() + 50);
    byId('token').value = '';
    renderBuyer();
    if (purchase?.order && !terminal(purchase.order.status)) schedulePoll(purchase);
}

function setupFeedback(message) {
    byId('setup-feedback').textContent = message;
    byId('setup-feedback').hidden = !message;
}

byId('setup-modal').addEventListener('show.bs.modal', () => {
    byId('seed-store').value = value('store');
    byId('seed-product').value = value('product');
    setupFeedback(activePurchase() && usableBuyer() ? 'Resolve the current reservation or order before switching buyers or seeding more stock.' : '');
    syncOrderControls();
});
byId('setup-modal').addEventListener('hidden.bs.modal', () => { byId('token').value = ''; });

byId('setup-form').addEventListener('submit', event => {
    event.preventDefault();
    if (setupBusy || activePurchase()) return;
    const store = value('seed-store');
    const product = value('seed-product');
    if (!store || !product) return setupFeedback('Enter a store ID and product ID.');
    const stock = Number(value('stock'));
    setupBusy = true;
    syncOrderControls();
    setupFeedback('');
    busy('setup', 'Seeding…', async () => {
        try {
            const seed = await api('/api/eval/setup', { body: { store_id: store, product_id: product, stock, users: 1 } });
            if (!seed.users?.[0]?.token) throw new Error('Missing buyer');
            byId('store').value = store;
            byId('product').value = product;
            snapshot = undefined;
            updateBuyer(seed.users[0].token, seed.users[0].id);
            setupModal.hide();
            byId('seed-success').textContent = 'Test stock seeded for ' + product + ' at ' + store + '. Buyer token captured.';
            byId('seed-success').hidden = false;
            refreshCatalog({ store, matches: rows => quantityAt(rows, product) === stock, automatic: true });
        } catch (error) {
            setupFeedback(errorMessage(error, 'setup'));
        }
    }).finally(() => { setupBusy = false; syncOrderControls(); });
});

byId('token-form').addEventListener('submit', event => {
    event.preventDefault();
    const token = value('token');
    if (setupBusy || !token || (activePurchase() && usableBuyer())) return;
    if (activePurchase() && (!buyer?.id || tokenClaims(token).sub !== buyer.id)) {
        return setupFeedback('Use a replacement token for the same buyer to resume this transaction.');
    }
    setupBusy = true;
    syncOrderControls();
    setupFeedback('');
    busy('use-token', 'Verifying…', async () => {
        try {
            await api('/api/stores/' + encodeURIComponent(value('store') || 'demo-store') + '/products', { token });
            updateBuyer(token);
            setupModal.hide();
            refreshCatalog();
        } catch (error) {
            setupFeedback(errorMessage(error, 'token'));
        }
    }).finally(() => { setupBusy = false; syncOrderControls(); });
});

byId('copy-buyer').addEventListener('click', () => {
    if (usableBuyer()) copyText(byId('copy-buyer'), buyer.token, byId('buyer-copy-feedback'));
});
byId('store').addEventListener('input', () => {
    stopCatalog();
    snapshot = undefined;
    catalogPlaceholder('Store changed', 'Read the catalog for the current store ID.', 'Availability is scoped to the selected store.');
});
byId('product').addEventListener('input', refreshSelection);
byId('catalog-form').addEventListener('submit', event => {
    event.preventDefault();
    if (!byId('browse').disabled && value('store')) busy('browse', 'Reading…', refreshCatalog);
});

byId('reserve-form').addEventListener('submit', event => {
    event.preventDefault();
    if (byId('reserve').disabled || !value('store') || !value('product')) return;
    if (purchase?.phase !== 'retry') {
        const request = { store_id: value('store'), product_id: value('product'), qty: Number(value('qty')) };
        purchase = { request, phase: 'reserving', correlation: crypto.randomUUID(), reserveKey: crypto.randomUUID(),
            baseline: snapshot?.store === request.store_id ? quantityAt(snapshot.products, request.product_id) : undefined };
    }
    const current = purchase;
    current.phase = 'reserving';
    current.notice = ['Reserving ' + current.request.qty + ' × ' + current.request.product_id + '…', 'info'];
    renderPurchase();
    runPurchaseAction('reserve', 'Reserving…', async () => {
        try {
            current.reservation = await api('/api/cart/reserve', {
                body: current.request, headers: purchaseHeaders(current, current.reserveKey), token: buyer.token
            });
            current.phase = 'held';
            current.checkoutKey = crypto.randomUUID();
            current.notice = undefined;
            current.retryAt = 0;
            refreshTransactionStock(current, 'reserve').then(() => watchHold(current));
        } catch (error) {
            flagBuyer(error, buyer);
            setRetry(current, error);
            const rejected = [400, 401, 403, 409].includes(error.status) && !current.ambiguous;
            current.phase = rejected || error.status === 409 ? 'rejected' : 'retry';
            if (current.phase === 'retry' && error.status !== 429) current.ambiguous = true;
            current.notice = [error.status === 409
                ? 'Reservation rejected · Insufficient stock or conflicting request (HTTP 409).'
                : errorMessage(error, 'reserve') + (current.phase === 'retry' ? ' Retry this same reservation to resolve its outcome.' : ''), 'danger'];
            if (error.status === 409) refreshTransactionStock(current);
        }
        renderPurchase();
    });
});

byId('checkout').addEventListener('click', () => {
    if (byId('checkout').disabled) return;
    runPurchaseAction('checkout', 'Submitting…', async () => {
        const current = purchase;
        const replay = Boolean(current.order);
        stopPolling();
        try {
            const order = await api('/api/checkout', {
                body: { reservation_id: current.reservation.reservation_id },
                headers: purchaseHeaders(current, current.checkoutKey), token: buyer.token
            });
            clearTimeout(holdTimer);
            current.retryAt = 0;
            updateOrder(current, order, replay);
        } catch (error) {
            flagBuyer(error, buyer);
            setRetry(current, error);
            if (error.status === 409 && !current.order) {
                clearTimeout(holdTimer);
                current.phase = 'unusable';
                current.notice = ['Hold expired or is no longer active (HTTP 409). Reserve stock again to continue.', 'warning'];
                refreshTransactionStock(current, 'restore');
            } else {
                if (!current.order) current.phase = 'checkout-retry';
                current.notice = [errorMessage(error, 'checkout') + ' Retrying uses the same checkout key.', 'danger'];
            }
            renderPurchase();
        }
        if (current.order) {
            pollCount = 0;
            schedulePoll(current, Math.max(1500, current.retryAt - Date.now()));
        }
    });
});

byId('poll').addEventListener('click', () => {
    if (byId('poll').disabled) return;
    runPurchaseAction('poll', 'Checking…', async () => {
        stopPolling();
        schedulePoll(purchase, await poll(purchase));
    });
});

for (const button of document.querySelectorAll('.section-toggle')) {
    const panel = byId(button.getAttribute('aria-controls'));
    const title = button.parentElement.querySelector('h2, h3').textContent;
    button.setAttribute('aria-label', 'Collapse ' + title);
    button.addEventListener('click', () => {
        panel.hidden = !panel.hidden;
        button.setAttribute('aria-expanded', String(!panel.hidden));
        button.textContent = panel.hidden ? 'Expand' : 'Collapse';
        button.setAttribute('aria-label', button.textContent + ' ' + title);
    });
}

renderHealth();
byId('refresh-health').addEventListener('click', refreshHealth);
refreshHealth();
setInterval(refreshHealth, 300000);
for (const link of document.querySelectorAll('#dashboard-nav a[href^="#"]')) {
    link.addEventListener('click', () => bootstrap.Collapse.getInstance(byId('dashboard-nav'))?.hide());
}
renderBuyer();
