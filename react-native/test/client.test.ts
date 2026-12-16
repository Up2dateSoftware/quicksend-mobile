import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, test } from 'node:test';
import { Client } from '../src/client.ts';
import type { Storage } from '../src/client.ts';

/* The client around the engine: a real server, the storage, the timer. */
const app = { id: 'ro.magazin.app', version: '3.2.0', platform: 'ios', device: 'mobile' };
let seen: { url?: string; type?: string; body: any }[] = [];
let status = 200;
let kept = new Map<string, string>();
let clients: Client[] = [];
const server = createServer((request, response) => {
    let body = '';
    request.on('data', (part) => (body += part));
    request.on('end', () => {
        seen.push({ url: request.url, type: request.headers['content-type'], body: JSON.parse(body) });
        response.writeHead(status, { 'Content-Type': 'application/json' }).end('{"accepted":1,"refused":[]}');
    });
});
const storage: Storage = {
    getItem: async (key) => kept.get(key) ?? null,
    setItem: async (key, value) => void kept.set(key, value),
    removeItem: async (key) => void kept.delete(key),
};

beforeEach(async () => {
    seen = [];
    status = 200;
    kept = new Map();
    clients = [];
    await new Promise<void>((done) => server.listen(0, '127.0.0.1', done));
});
afterEach(async () => {
    clients.forEach((c) => c.close());
    server.closeAllConnections();
    await new Promise((done) => server.close(done));
});

function client(at = `http://127.0.0.1:${(server.address() as AddressInfo).port}`, key = 'cheie'): Client {
    const made = new Client({ key, app, consent: true, test: false, server: at, storage });
    clients.push(made);

    return made;
}

async function until(what: string, check: () => boolean, seconds = 5): Promise<void> {
    const end = Date.now() + seconds * 1000;
    while (!check()) {
        assert.ok(Date.now() < end, `timp depășit: ${what}`);
        await new Promise((done) => setTimeout(done, 10));
    }
}

test('an order said before the disk is read reaches the server and leaves the disk', async () => {
    const c = client();
    c.run((e) => e.track('order', { order_id: '1001', total: 249.9, items: [{ product_id: '7', name: 'Șosete „calde”' }] }));
    await until('trimis', () => seen.length === 1 && c.idle);

    assert.equal(seen[0]!.url, '/t/cheie/app');
    assert.equal(seen[0]!.type, 'application/json');
    assert.equal(seen[0]!.body.events[0].p.items[0].name, 'Șosete „calde”');
    assert.deepEqual(JSON.parse(kept.get('quicksend:cheie')!).queue, []);
});

test('who keeps tapping is seen in about 3 seconds', async () => {
    const c = client();
    const start = Date.now();
    while (seen.length === 0) {
        assert.ok(Date.now() - start < 5000, 'timp depășit');
        c.run((e) => e.track('product_view', { product_id: '7' }));
        await new Promise((done) => setTimeout(done, 400));
    }
    assert.ok(Date.now() - start > 2500);
    assert.ok(seen[0]!.body.events.length > 3);
});

test('the queue survives the app and the visitor stays; a refused consent empties the disk', async () => {
    status = 403;
    const first = client();
    first.run((e) => e.track('order', { order_id: '1', total: 10 }));
    await until('refuzat', () => seen.length === 1);
    await new Promise((done) => setTimeout(done, 50));
    first.close();

    status = 200;
    const second = client();
    await until('a doua oară', () => seen.length === 2 && second.idle);
    assert.equal(seen[1]!.body.v, seen[0]!.body.v);
    assert.equal(seen[1]!.body.events[0].id, seen[0]!.body.events[0].id);
    second.run((e) => e.consent(false));
    await until('șters', () => kept.size === 0);
});

test('without a server, or with a broken disk, the app goes on', async () => {
    kept.set('quicksend:cheie', '{"visitor": 5');
    const c = client('http://127.0.0.1:1');
    let left = 0;
    c.run((e) => e.track('order', { order_id: '1', total: 10 }));
    await new Promise((done) => setTimeout(done, 200));
    c.run((e) => (left = e.queued));
    assert.equal(left, 1);
    const circle: Record<string, unknown> = {};
    circle.self = circle;
    c.run((e) => e.track('nota', circle));
    c.run(() => {
        throw new Error('never the app\'s');
    });
    c.run((e) => (left = e.queued));
    assert.equal(left, 1);
});

test('a notification gives its link at once', () => {
    const c = client();
    assert.equal(c.pushOpened({ qs_id: 'abcdefgh12345678', qs_url: 'https://magazin.ro/oferte' }), 'https://magazin.ro/oferte');
    assert.equal(c.pushOpened({ altceva: '1' }), null);
    assert.equal(c.pushOpened(undefined), null);
});

// Against a running QuickSend: QUICKSEND_URL, QUICKSEND_KEY and QUICKSEND_EMAIL (a contact's), with
// ro.magazin.app among the account's apps.
const { QUICKSEND_URL: url, QUICKSEND_KEY: key, QUICKSEND_EMAIL: email } = process.env;
test('a real server takes everything', { skip: !url || !key || !email }, async () => {
    const c = client(url!, key!);
    c.run((e) => e.screen('Produs', { product_id: '755' }));
    c.run((e) => e.track('add_to_cart', { product_id: '755', name: 'Șosete calde', price: 49.9, quantity: 2 }));
    c.run((e) => e.identify({ email }));
    c.run((e) => e.setPush({ fid: `fid-rn-${randomUUID()}` }));
    await until('totul trimis', () => c.idle, 20);
});
