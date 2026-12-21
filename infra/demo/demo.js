const byId = id => document.getElementById(id);
const value = id => byId(id).value.trim();
let reservation, order, checkoutKey, correlation, reserveIntent;
let pollTimer;

function show(message) {
    byId('result').textContent = typeof message === 'string' ? message : JSON.stringify(message, null, 2);
}

async function api(path, body, extra = {}, authenticate = true) {
    const headers = { ...extra };
    if (authenticate) headers.Authorization = 'Bearer ' + value('token');
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const response = await fetch(path, {
        method: body === undefined ? 'GET' : 'POST', headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: AbortSignal.timeout(7000)
    });
    const json = await response.json();
    if (!response.ok) throw new Error('HTTP ' + response.status +
        (response.headers.has('Retry-After') ? ' — retry in ' + response.headers.get('Retry-After') + 's' : ''));
    return json;
}

function action(id, handler) {
    byId(id).addEventListener('click', async () => {
        const button = byId(id);
        button.disabled = true;
        try { await handler(); }
        catch (error) { show(error.message); }
        finally { button.disabled = false; }
    });
}

async function health() {
    const names = ['catalog', 'inventory', 'checkout', 'payment', 'notification'];
    const states = await Promise.all(names.map(async name => {
        try { return [name, (await api('/health/' + name, undefined, {}, false)).status]; }
        catch { return [name, 'Unavailable']; }
    }));
    byId('health').replaceChildren(...states.map(([name, state]) => {
        const item = document.createElement('li'); item.textContent = name + ' — ' + state; return item;
    }));
}

async function browse() {
    const products = await api('/api/stores/' + encodeURIComponent(value('store')) + '/products');
    byId('products').replaceChildren(...products.map(product => {
        const row = document.createElement('tr');
        for (const field of [product.product_id, product.available]) {
            const cell = document.createElement('td'); cell.textContent = field; row.append(cell);
        }
        row.addEventListener('click', () => { byId('product').value = product.product_id; });
        return row;
    }));
}

action('refresh-health', health);
action('setup', async () => {
    const seed = await api('/api/eval/setup', {
        store_id: value('store'), product_id: value('product'), stock: Number(value('stock')), users: 1
    }, {}, false);
    byId('token').value = seed.users[0].token;
    show('Test buyer issued. Wait briefly for the catalog projection, then read the catalog.');
});
action('browse', browse);
action('reserve', async () => {
    clearInterval(pollTimer);
    const body = { store_id: value('store'), product_id: value('product'), qty: Number(value('qty')) };
    const fingerprint = JSON.stringify(body);
    if (!reserveIntent || reserveIntent.fingerprint !== fingerprint) {
        reserveIntent = { fingerprint, key: crypto.randomUUID() };
        correlation = crypto.randomUUID();
    }
    reservation = await api('/api/cart/reserve', body, {
        'X-Correlation-ID': correlation, 'Idempotency-Key': reserveIntent.key
    });
    reserveIntent = undefined;
    order = undefined;
    checkoutKey = crypto.randomUUID();
    byId('checkout').disabled = false;
    byId('poll').disabled = true;
    show(reservation);
});
action('checkout', async () => {
    order = await api('/api/checkout', reservation, {
        'X-Correlation-ID': correlation, 'Idempotency-Key': checkoutKey
    });
    byId('poll').disabled = false;
    show(order);
    clearInterval(pollTimer);
    let remaining = 30;
    pollTimer = setInterval(async () => {
        if (--remaining <= 0) clearInterval(pollTimer);
        try { await poll(); } catch (error) { show(error.message); clearInterval(pollTimer); }
    }, 1500);
});
async function poll() {
    if (!order) return;
    order = await api('/api/orders/' + encodeURIComponent(order.id), undefined, {'X-Correlation-ID': correlation});
    show({...order, correlation_id: correlation});
    if (['CONFIRMED','FAILED'].includes(order.status)) clearInterval(pollTimer);
}
action('poll', poll);
health();
