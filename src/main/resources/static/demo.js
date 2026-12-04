const form = document.querySelector('#run-form');
const start = form.querySelector('button');
const status = document.querySelector('#status');
const dashboard = document.querySelector('#dashboard');
const dashboardHome = dashboard.href;
const terminal = new Set(['SUCCEEDED', 'FAILED', 'DELETED']);
const stateNames = {
    ENQUEUED: 'In der Queue',
    PROCESSING: 'In Ausführung',
    SCHEDULED: 'Retry eingeplant',
    SUCCEEDED: 'Abgeschlossen',
    FAILED: 'Fehlgeschlagen',
    DELETED: 'Entfernt',
};

function show(id, text) {
    const element = document.getElementById(id);
    if (element.textContent !== String(text)) {
        element.textContent = text;
    }
}

async function readJson(url, options) {
    const response = await fetch(url, { ...options, signal: AbortSignal.timeout(5000) });
    if (!response.ok) {
        throw new Error(`HTTP ${response.status}`);
    }
    return response.json();
}

function render({ state, failedAttempts, ticket }) {
    const { preparations, requests, issuedTicket, assignedTicket, loseResponse } = ticket;
    status.dataset.state = state;
    show('status', stateNames[state] ?? state);
    show('prepare', failedAttempts > 0 && requests > 1 && preparations === 1
        ? 'Beim Retry übersprungen (Skipped)'
        : preparations > 0 ? 'Vorbereitet' : 'Offen');
    show('issue', issuedTicket !== null && assignedTicket === null && loseResponse && requests === 1
        ? 'Ticketnummer gespeichert, HTTP-Antwort fehlt'
        : issuedTicket !== null ? `Ticketnummer ${issuedTicket}` : 'Offen');
    show('assign', assignedTicket !== null ? `Ticketnummer ${assignedTicket} zugeordnet` : 'Offen');
    show('preparations', preparations);
    show('requests', requests);
    show('failures', failedAttempts);
    show('tickets', issuedTicket === null ? 0 : 1);
}

async function watch(id) {
    const deadline = Date.now() + 30000;
    while (Date.now() < deadline) {
        const run = await readJson(`/api/runs/${encodeURIComponent(id)}`, { cache: 'no-store' });
        render(run);
        if (terminal.has(run.state)) return;
        await new Promise(resolve => setTimeout(resolve, 250));
    }
    throw new Error('Die Wartezeit ist abgelaufen. Der Job lässt sich im JobRunr-Dashboard verfolgen.');
}

form.addEventListener('submit', async event => {
    event.preventDefault();
    if (start.getAttribute('aria-disabled') === 'true') return;
    start.setAttribute('aria-disabled', 'true');
    status.removeAttribute('data-state');
    dashboard.href = dashboardHome;
    dashboard.textContent = 'JobRunr-Dashboard öffnen';
    show('error', '');
    show('status', 'Job wird eingereiht');
    for (const field of ['prepare', 'issue', 'assign']) show(field, 'Offen');
    for (const field of ['preparations', 'requests', 'failures', 'tickets']) show(field, '–');
    document.querySelector('#job-row').hidden = true;
    try {
        const scenario = new FormData(form).get('scenario');
        const { id } = await readJson(`/api/runs?loseResponse=${encodeURIComponent(scenario)}`, { method: 'POST' });
        dashboard.href = new URL(`jobs/${encodeURIComponent(id)}`, `${dashboardHome}/`);
        dashboard.textContent = 'Job im Dashboard öffnen';
        show('job-id', id);
        document.querySelector('#job-row').hidden = false;
        await watch(id);
    } catch (error) {
        show('status', 'Status unbekannt');
        show('error', `Die Anwendung konnte den Job-Status nicht abrufen. ${error.message}`);
    } finally {
        start.setAttribute('aria-disabled', 'false');
    }
});
