(() => {
    const panel = document.getElementById('reference-panel');
    const title = document.getElementById('reference-title');
    const raw = document.getElementById('reference-raw');
    const status = document.getElementById('reference-status');
    const endpoints = document.getElementById('reference-endpoints');
    const buttons = [...document.querySelectorAll('#reference-controls button')];
    const allowedPaths = new Set([
        '/api/stores/{storeId}/products', '/api/eval/setup', '/api/cart/reserve',
        '/api/checkout', '/api/orders/{id}', '/api/payments/webhook'
    ]);
    const specs = new Map();
    let selected;
    let request;

    function node(tag, text, className) {
        const result = document.createElement(tag);
        if (text) result.textContent = text;
        if (className) result.className = className;
        return result;
    }

    function resolve(spec, definition) {
        const ref = definition?.$ref;
        if (!ref) return definition;
        if (!ref.startsWith('#/components/')) return undefined;
        return ref.slice(2).split('/').reduce((parent, key) =>
            parent && Object.hasOwn(parent, key) ? parent[key] : undefined, spec);
    }

    function describeType(definition) {
        if (!definition) return '';
        if (definition.$ref) return definition.$ref.split('/').at(-1);
        return [definition.type, definition.format].filter(Boolean).join(' / ');
    }

    function formatOperation(spec, path, method, operation, commonParameters) {
        const details = node('details', '', 'reference-operation');
        const heading = node('summary', '', 'reference-operation-title');
        const verb = node('span', method.toUpperCase(), 'badge ' + (method === 'get' ? 'badge-up' : 'badge-issue'));
        heading.append(verb, node('code', path));
        details.append(heading);

        const body = node('div', '', 'small reference-operation-body');
        body.append(node('p', operation.summary || operation.description || operation.operationId));
        const security = operation.security ?? spec.security;
        const auth = (security || []).flatMap(group => Object.keys(group).map(name => {
            const scheme = spec.components?.securitySchemes?.[name];
            return scheme?.scheme === 'bearer' ? 'Bearer token' : scheme?.name || name;
        }));
        body.append(node('p', 'Authentication · ' + ([...new Set(auth)].join(', ') || 'No security scheme declared')));
        const parameters = new Map();
        for (const definition of [...(commonParameters || []), ...(operation.parameters || [])]) {
            const parameter = resolve(spec, definition);
            if (parameter) parameters.set(parameter.in + ':' + parameter.name, parameter);
        }
        if (parameters.size) {
            const list = node('ul');
            for (const parameter of parameters.values()) {
                list.append(node('li', [parameter.name, parameter.in, describeType(parameter.schema),
                    parameter.required ? 'required' : 'optional'].filter(Boolean).join(' · ')));
            }
            body.append(node('h5', 'Parameters', 'h6'), list);
        }
        const content = resolve(spec, operation.requestBody)?.content || {};
        for (const [mediaType, media] of Object.entries(content)) {
            const schema = resolve(spec, media.schema);
            body.append(node('h5', 'Request body · ' + mediaType, 'h6'));
            if (schema?.properties) {
                const list = node('ul');
                for (const [name, field] of Object.entries(schema.properties)) {
                    list.append(node('li', [name, describeType(field), schema.required?.includes(name) ? 'required' : 'optional']
                        .filter(Boolean).join(' · ')));
                }
                body.append(list);
            } else if (schema) body.append(node('p', describeType(schema)));
        }
        const responses = node('ul', '', 'mb-0');
        for (const [code, definition] of Object.entries(operation.responses || {})) {
            responses.append(node('li', code + ' · ' + (resolve(spec, definition)?.description || 'Response')));
        }
        body.append(node('h5', 'Responses', 'h6'), responses);
        details.append(body);
        return details;
    }

    for (const button of buttons) {
        button.addEventListener('click', async () => {
            request?.abort();
            const close = selected === button;
            selected = close ? undefined : button;
            for (const control of buttons) {
                control.setAttribute('aria-expanded', String(control === selected));
                control.classList.toggle('active', control === selected);
            }
            panel.hidden = close;
            if (close) return;

            const service = button.dataset.reference;
            const url = '/docs/' + service;
            title.textContent = button.textContent + ' API';
            raw.href = url;
            endpoints.replaceChildren();
            status.textContent = 'Loading OpenAPI…';
            const controller = new AbortController();
            request = controller;
            try {
                let spec = specs.get(service);
                if (!spec) {
                    const response = await fetch(url, {
                        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(7000)])
                    });
                    if (!response.ok) throw new Error();
                    spec = await response.json();
                    if (!spec.openapi || !spec.paths) throw new Error();
                    specs.set(service, spec);
                }
                if (controller.signal.aborted) return;
                for (const [path, item] of Object.entries(spec.paths)) {
                    if (!allowedPaths.has(path)) continue;
                    for (const method of ['get', 'post', 'put', 'patch', 'delete']) {
                        if (item[method]) endpoints.append(formatOperation(spec, path, method, item[method], item.parameters));
                    }
                }
                status.textContent = endpoints.childElementCount ? 'Select an endpoint to expand its contract.' : 'No public endpoints found.';
            } catch {
                if (!controller.signal.aborted) status.textContent = 'Could not load the reference. Reopen this panel or use the raw JSON link.';
            }
        });
    }
})();
