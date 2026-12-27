const byId = id => document.getElementById(id);
const value = id => byId(id).value.trim();
const terminal = status => ['CONFIRMED', 'FAILED'].includes(status);
const services = ['catalog', 'inventory', 'checkout', 'payment', 'notification'];
const setupModal = bootstrap.Modal.getOrCreateInstance(byId('setup-modal'));

let buyer = '';
let reservationIntent;
let purchase;
let purchaseAction;
let pollTimer;
let pollCount;
let pollingPurchase;
let catalogRevision = 0;

class HttpError extends Error {
    constructor(response) {
        super('HTTP ' + response.status);
        this.status = response.status;
        this.retryAfter = response.headers.get('Retry-After');
    }
}

async function api(path, { body, headers = {}, token } = {}) {
    if (token !== undefined) headers = { ...headers, Authorization: 'Bearer ' + token };
    if (body !== undefined) headers = { ...headers, 'Content-Type': 'application/json' };
    const response = await fetch(path, {
        method: body === undefined ? 'GET' : 'POST',
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: AbortSignal.timeout(7000)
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

async function health() {
    byId('health-time').textContent = 'Checking services…';
    const states = await Promise.all(services.map(async name => {
        try {
            const data = await api('/health/' + name);
            return typeof data.status === 'string' && data.status ? data.status : 'Unavailable';
        } catch {
            return 'Unavailable';
        }
    }));
    byId('health').replaceChildren(...services.map((name, index) => {
        const state = states[index];
        const item = document.createElement('li');
        item.className = 'service-pill';
        const dot = document.createElement('span');
        dot.className = 'health-dot ' + (state === 'UP' ? 'up' : state === 'Unavailable' ? '' : 'issue');
        dot.setAttribute('aria-hidden', 'true');
        const badge = document.createElement('span');
        badge.className = 'badge ' + (state === 'UP' ? 'badge-up' : state === 'Unavailable' ? 'badge-neutral' : 'badge-issue');
        badge.textContent = state;
        item.append(dot, name[0].toUpperCase() + name.slice(1), badge);
        return item;
    }));
    byId('health-time').textContent = 'Checked at ' + new Date().toLocaleTimeString([], { hour: 'numeric', minute: '2-digit', second: '2-digit' });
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

async function browse() {
    const store = value('store');
    const revision = ++catalogRevision;
    catalogPlaceholder('Loading catalog…', 'Checking the latest catalog projection.', 'Reading ' + store + '…');
    try {
        const products = await api('/api/stores/' + encodeURIComponent(store) + '/products', { token: buyer });
        if (revision !== catalogRevision) return;
        if (!products.length) {
            catalogPlaceholder('No products found', 'Check the store ID, or read again after newly seeded stock has projected.', 'Catalog read for ' + store + '.');
            return;
        }
        byId('catalog-empty').hidden = true;
        byId('products').replaceChildren(...products.map(productCard));
        byId('catalog-note').textContent = 'Stock snapshot for ' + store + ' · Inventory is verified when you reserve.';
        refreshSelection();
    } catch (error) {
        if (revision === catalogRevision) catalogPlaceholder('Catalog unavailable', 'Read the catalog again when you are ready.', errorMessage(error, 'browse'));
    }
}

function report(message, tone = 'light') {
    byId('result').className = 'alert order-feedback mb-0 alert-' + tone;
    byId('result').textContent = message;
}

function syncOrderControls() {
    byId('reserve').disabled = Boolean(purchaseAction);
    byId('checkout').disabled = Boolean(purchaseAction || !purchase || pollingPurchase === purchase);
    if (purchaseAction !== 'checkout') {
        byId('checkout').textContent = purchase?.order ? 'Replay checkout' : 'Checkout';
    }
    byId('poll').disabled = Boolean(purchaseAction || !purchase?.order || pollingPurchase === purchase);
}

function renderPurchase() {
    const status = purchase?.order?.status;
    const stages = [byId('step-reserve'), byId('step-pay'), byId('step-outcome')];
    const progress = status ? (terminal(status) ? 3 : 2) : purchase ? 1 : 0;
    const active = progress === 0 ? 0 : progress === 3 ? 2 : 1;
    stages.forEach((step, index) => {
        if (index === active) step.setAttribute('aria-current', 'step');
        else step.removeAttribute('aria-current');
    });
    stages[0].textContent = purchase ? 'Reserved' : 'Reservation';
    stages[1].textContent = {
        PENDING: 'Payment pending', CONFIRMING: 'Confirming', CANCELLING: 'Releasing stock'
    }[status] || 'Payment';
    stages[2].textContent = status === 'FAILED' ? 'Failed' : status === 'CONFIRMED' ? 'Confirmed' : 'Outcome';
    stages[2].classList.toggle('failed', status === 'FAILED');
    byId('order-progress').setAttribute('aria-valuenow', String(progress));
    byId('order-progress').setAttribute('aria-valuetext', stages[active].textContent);
    const bar = byId('order-bar');
    bar.style.width = (progress / 3 * 100) + '%';
    bar.classList.toggle('pending', progress === 2);
    bar.classList.toggle('failed', status === 'FAILED');

    const fields = byId('transaction-fields');
    fields.replaceChildren();
    byId('order-details').hidden = !purchase;
    if (purchase) {
        for (const [label, data] of [
            ['Store', purchase.request.store_id], ['Product', purchase.request.product_id],
            ['Quantity', purchase.request.qty], ['Reservation ID', purchase.reservation.reservation_id],
            ['Order ID', purchase.order?.id], ['Status', status], ['Correlation ID', purchase.correlation]
        ]) {
            if (data === undefined) continue;
            const term = document.createElement('dt');
            const definition = document.createElement('dd');
            term.textContent = label;
            definition.textContent = data;
            fields.append(term, definition);
        }
    }

    const reserved = purchase ? 'Reserved ' + purchase.request.qty + ' × ' + purchase.request.product_id + '. Continue to checkout before the hold expires.' : '';
    const messages = {
        PENDING: ['Waiting for the payment result. Order status updates automatically.', 'warning'],
        CONFIRMING: ['Payment accepted. Confirming the stock reservation.', 'warning'],
        CANCELLING: ['Order cancellation is in progress. Releasing reserved stock.', 'warning'],
        CONFIRMED: ['Order confirmed. Your reservation is complete.', 'success'],
        FAILED: ['Order failed. The checkout has ended. Refresh the catalog before starting a new reservation.', 'danger']
    };
    const [message, tone] = messages[status] ||
        (status ? ['Order status: ' + status, 'light'] : [reserved || 'Reserve stock to start your order.', purchase ? 'success' : 'light']);
    if (byId('result').textContent !== message) report(message, tone);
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

function schedulePoll(current) {
    if (purchase !== current || terminal(current.order.status)) return;
    if (pollCount >= 30) {
        report('Automatic updates have paused. Select Check order to get the latest status.', 'warning');
        return;
    }
    pollTimer = setTimeout(async () => {
        pollTimer = undefined;
        if (!purchaseAction && !pollingPurchase) {
            pollCount += 1;
            if (!(await poll(current))) return;
        }
        schedulePoll(current);
    }, 1500);
}

async function poll(current) {
    pollingPurchase = current;
    syncOrderControls();
    try {
        const order = await api('/api/orders/' + encodeURIComponent(current.order.id), {
            headers: purchaseHeaders(current), token: current.token
        });
        if (purchase === current) {
            current.order = order;
            if (terminal(order.status)) stopPolling();
            renderPurchase();
        }
        return true;
    } catch (error) {
        if (purchase === current) {
            stopPolling();
            report('Order status could not be refreshed. ' + errorMessage(error, 'poll'), 'danger');
        }
        return false;
    } finally {
        pollingPurchase = undefined;
        syncOrderControls();
    }
}

async function runPurchaseAction(id, label, handler) {
    if (purchaseAction) return;
    purchaseAction = id;
    syncOrderControls();
    try {
        await busy(id, label, handler);
    } catch (error) {
        report(errorMessage(error, id), 'danger');
    } finally {
        purchaseAction = undefined;
        syncOrderControls();
    }
}

function updateBuyer(token) {
    if (buyer !== token) {
        buyer = token;
        reservationIntent = undefined;
        stopPolling();
        purchase = undefined;
        renderPurchase();
    }
    byId('token').value = '';
    catalogRevision += 1;
    setupModal.hide();
}

byId('setup-modal').addEventListener('show.bs.modal', () => {
    byId('seed-store').value = value('store');
    byId('seed-product').value = value('product');
    byId('setup-feedback').hidden = true;
});
byId('setup-modal').addEventListener('hidden.bs.modal', () => { byId('token').value = ''; });

byId('setup-form').addEventListener('submit', event => {
    event.preventDefault();
    if (byId('setup').disabled) return;
    const store = value('seed-store');
    const product = value('seed-product');
    busy('setup', 'Seeding…', async () => {
        byId('setup-feedback').hidden = true;
        byId('use-token').disabled = true;
        try {
            const seed = await api('/api/eval/setup', {
                body: { store_id: store, product_id: product, stock: Number(value('stock')), users: 1 }
            });
            byId('store').value = store;
            byId('product').value = product;
            updateBuyer(seed.users[0].token);
            catalogPlaceholder('Test stock seeded', 'The catalog may take a moment to reflect the new allocation.', 'Test buyer ready. Read the catalog to see projected stock.');
        } catch (error) {
            byId('setup-feedback').textContent = errorMessage(error, 'setup');
            byId('setup-feedback').hidden = false;
        } finally {
            byId('use-token').disabled = false;
        }
    });
});

byId('token-form').addEventListener('submit', event => {
    event.preventDefault();
    if (byId('use-token').disabled || !value('token')) return;
    updateBuyer(value('token'));
    catalogPlaceholder('Ready to browse', 'Read the catalog to see products at this store.', 'Buyer token set for this page.');
});

byId('store').addEventListener('input', () => {
    catalogRevision += 1;
    catalogPlaceholder('Store changed', 'Read the catalog for the current store ID.', 'Availability is scoped to the selected store.');
});
byId('product').addEventListener('input', refreshSelection);
byId('catalog-form').addEventListener('submit', event => {
    event.preventDefault();
    if (!byId('browse').disabled && value('store')) busy('browse', 'Reading…', browse);
});

byId('reserve-form').addEventListener('submit', event => {
    event.preventDefault();
    if (!value('store') || !value('product')) {
        report('Enter a store ID and a product ID to reserve stock.', 'danger');
        return;
    }
    runPurchaseAction('reserve', 'Reserving…', async () => {
        const request = { store_id: value('store'), product_id: value('product'), qty: Number(value('qty')) };
        const fingerprint = JSON.stringify(request);
        if (reservationIntent?.fingerprint !== fingerprint) {
            reservationIntent = { fingerprint, correlation: crypto.randomUUID(), key: crypto.randomUUID() };
        }
        const intent = reservationIntent;
        const token = buyer;
        const reservation = await api('/api/cart/reserve', {
            body: request, headers: purchaseHeaders(intent, intent.key), token
        });
        if (reservationIntent !== intent) return;
        stopPolling();
        purchase = { request, reservation, token, correlation: intent.correlation, key: crypto.randomUUID() };
        reservationIntent = undefined;
        renderPurchase();
    });
});

byId('checkout').addEventListener('click', () => {
    if (!purchase || pollingPurchase === purchase) return;
    runPurchaseAction('checkout', 'Submitting…', async () => {
        const current = purchase;
        const order = await api('/api/checkout', {
            body: current.reservation, headers: purchaseHeaders(current, current.key), token: current.token
        });
        if (purchase !== current) return;
        current.order = order;
        renderPurchase();
        stopPolling();
        pollCount = 0;
        schedulePoll(current);
    });
});

byId('poll').addEventListener('click', () => {
    if (!purchase?.order || pollingPurchase) return;
    runPurchaseAction('poll', 'Checking…', async () => {
        const current = purchase;
        stopPolling();
        if (await poll(current)) {
            pollCount = 0;
            schedulePoll(current);
        }
    });
});

byId('refresh-health').addEventListener('click', () => busy('refresh-health', 'Checking…', health));
busy('refresh-health', 'Checking…', health);
