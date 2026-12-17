import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { Engine } from '../src/engine.ts';
import type { Answer, Properties, Subscriptions } from '../src/engine.ts';
import { sha256 } from '../src/hash.ts';
import type { Message } from '../src/messages.ts';

/* cases.json: what every mobile SDK does, step by step. */
type Json = Record<string, any>;
type Request = { path: string; body: Json; done: (answer: Answer) => void };

/** In the project it is next to the SDKs (sdk/cases.json); in the published code, at its root. */
function file(): string {
    let folder = dirname(fileURLToPath(import.meta.url));
    while (!existsSync(join(folder, 'cases.json'))) {
        assert.notEqual(folder, dirname(folder), 'cases.json');
        folder = dirname(folder);
    }

    return join(folder, 'cases.json');
}

function runCase(item: Json): void {
    let step = 0;
    let clock = Date.parse('2026-12-14T10:00:00.000Z');
    let saved: string | null = null;
    let requests: Request[] = [];
    let looked: Request | undefined;
    let ids: string[] = [];
    const visitors = new Map<string, string>();
    const uids = new Map<string, string>();
    const shows: Message[] = [];
    const heard: Subscriptions[] = [];
    const options: Json = item.start ?? {};
    const equal = (actual: unknown, wanted: unknown, what: string) => assert.deepEqual(actual, wanted, `step ${step}: ${what}`);

    const open = () => {
        requests = [];

        return new Engine({
            key: 'qstestkey000000000000001',
            app: { id: 'ro.magazin.app', version: '3.2.0', platform: 'ios', device: 'mobile' },
            consent: options.consent !== 'wait',
            test: options.test ?? false,
            saved: saved === null ? null : JSON.parse(saved),
            now: () => clock,
            save: (state) => (saved = state === null ? null : JSON.stringify(state)),
            send: (path, body, done) => requests.push({ path, body: JSON.parse(body), done }),
            log: () => undefined,
            show: options.messages ? (message) => void shows.push(message) : undefined,
        });
    };
    let engine = open();

    const fields = (wanted: Json, actual: Json, what: string) => {
        for (const [key, value] of Object.entries(wanted)) {
            if (value === null) {
                assert.ok(!(key in actual), `step ${step}: ${what} has ${key}`);
            } else if (key === 'app') {
                fields(value, actual.app ?? {}, 'app');
            } else {
                equal(actual[key], value, `${what}.${key}`);
            }
        }
    };

    const sent = (expected: Json | null) => {
        if (expected === null) {
            return equal(requests.map((r) => r.path), [], 'nothing sent');
        }
        const request = requests.shift();
        assert.ok(request, `step ${step}: nothing was sent`);
        looked = request;
        if (expected.path) {
            equal(request.path, expected.path, 'path');
        }
        if (expected.visitor) {
            const actual = String(request.body.v ?? request.body.visitor);
            assert.match(actual, /^[0-9a-f]{32}$/);
            if (visitors.has(expected.visitor)) {
                equal(actual, visitors.get(expected.visitor), `visitor ${expected.visitor}`);
            } else {
                assert.ok(![...visitors.values()].includes(actual), `step ${step}: ${expected.visitor} is not a new visitor`);
                visitors.set(expected.visitor, actual);
            }
        }
        fields(expected.body ?? {}, request.body, 'body');
        const told: Json[] = request.body.seen ?? [];
        const tell: Json[] = expected.seen ?? [];
        equal(told.length, tell.length, 'seen');
        tell.forEach(({ uid, ...want }, i) => {
            const actual = told[i]!.uid as string;
            equal(actual, uids.get(uid) ?? actual, `uid ${uid}`);
            equal([...uids].find(([, v]) => v === actual)?.[0] ?? uid, uid, `uid ${uid} is another one`);
            uids.set(uid, actual);
            fields(want, told[i]!, 'seen');
        });
        const events: Json[] | undefined = request.body.events;
        if (!events) {
            return assert.ok(!expected.events, `step ${step}: no events`);
        }
        const now = events.map((e) => e.id as string);
        equal(new Set(now).size, now.length, 'different IDs');
        if (expected.same) {
            equal(now, ids, 'the same events');
        }
        ids = now;
        const wanted: Json[] | undefined = expected.events;
        const count = expected.count ?? wanted?.length;
        if (count !== undefined) {
            equal(events.length, count, 'count');
        }
        wanted?.forEach((want, i) => fields(want, events[i]!, `event ${i + 1}`));
    };

    const call = (name: string, of: Json) => {
        const args: Json = of.args ?? {};
        const properties: Properties = Object.fromEntries(
            Object.entries(args.properties ?? {}).map(([k, v]) => [k, typeof v === 'string' && v.startsWith('REPEAT:') ? 'a'.repeat(Number(v.slice(7))) : v]),
        );
        const calls: Record<string, () => void> = {
            track: () => engine.track(args.name, properties),
            screen: () => engine.screen(args.name, properties),
            identify: () => engine.identify(args),
            reset: () => engine.reset(),
            openedUrl: () => engine.openedUrl(args.url),
            consent: () => engine.consent(args.given),
            flush: () => engine.flush(),
            foreground: () => engine.foreground(),
            background: () => engine.background(),
            hold: () => engine.hold(args.on),
            shown: () => engine.shown(),
            clicked: () => engine.clicked(args.button),
            closed: () => engine.closed(),
            dropped: () => engine.dropped(),
            setPush: () => engine.setPush(args as { fid: string }),
            subscribe: () => engine.subscribe({ ...args, firstName: args.first_name, lastName: args.last_name }, (said) => void heard.push(said)),
            unsubscribe: () => engine.unsubscribe(args, (said) => void heard.push(said)),
            subscriptions: () => engine.subscriptions(args.customer, (said) => void heard.push(said)),
            pushOpened: () => equal(engine.pushOpened(args.data), of.returns, 'returns'),
        };
        assert.ok(calls[name], `step ${step}: unknown call ${name}`);
        calls[name]();
    };

    for (const of of item.steps as Json[]) {
        step++;
        if (of.call) {
            for (let i = 0; i < (of.times ?? 1); i++) {
                call(of.call, of);
            }
        } else if (of.advance) {
            clock += of.advance * 1000;
            engine.tick();
        } else if ('queue' in of) {
            equal(engine.queued, of.queue, 'queue');
        } else if ('stored' in of) {
            equal(saved !== null, of.stored, 'stored');
        } else if (of.restart) {
            engine = open();
        } else if (of.answer) {
            const { status, body, retryAfter } = of.answer;
            looked!.done({ status, body: body ?? (status === 200 ? '{"accepted":1,"refused":[]}' : ''), retryAfter });
        } else if ('shows' in of) {
            if (of.shows === null) {
                equal(shows, [], 'nothing shown');
            } else {
                const message = shows.shift();
                assert.ok(message, `step ${step}: nothing was shown`);
                fields(of.shows, message, 'shows');
                equal(shows.length, 0, 'one at a time');
            }
        } else if ('heard' in of) {
            const all = heard.splice(0).map(({ whatsappUrl, ...said }) => ({ ...said, whatsapp_url: whatsappUrl }));
            equal(all, of.heard === null ? [] : [of.heard], 'heard');
        } else if ('sent' in of) {
            sent(of.sent);
        } else {
            assert.fail(`step ${step}: unknown`);
        }
    }
}

const { cases } = JSON.parse(readFileSync(file(), 'utf8')) as { cases: Json[] };
assert.ok(cases.length > 30);
for (const item of cases) {
    test(item.name, () => runCase(item));
}

test('the hash is SHA-256', () => {
    for (const text of ['', 'abc', 'ana@exemplu.ro', 'șosete „calde” 🧦', 'a'.repeat(55), 'a'.repeat(56), 'a'.repeat(64), 'x'.repeat(1000)]) {
        assert.equal(sha256(text), createHash('sha256').update(text).digest('hex'), text.slice(0, 20));
    }
});
