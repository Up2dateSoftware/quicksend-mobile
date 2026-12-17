import { sha256, utf8 } from './hash.ts';
import { Messages, readMessage } from './messages.ts';
import type { Message } from './messages.ts';

export type Properties = Record<string, unknown>;
export type PushId = { fid: string; enabled?: boolean } | { token: string; enabled?: boolean };

/** The app the events come from. */
export type AppInfo = { id: string; version: string; platform: string; device: string };

/** What the server said; status 0 is no network, retryAfter is in seconds. */
export type Answer = { status: number; body?: string; retryAfter?: number };

/** Whom the shop's own server signed for, as for the loyalty widget. */
export type Customer = { email: string; at: number; signature: string };

/** Who comes in or leaves, and on what: `email`, `sms`, `whatsapp`, `push`. `text` is what they read and agreed to. */
export type Subscriber = {
    email?: string | null;
    phone?: string | null;
    firstName?: string | null;
    lastName?: string | null;
    channels?: string[];
    text?: string | null;
    customer?: Customer | null;
};

/**
 * What became of it. `channels` gives the status of each: `subscribed`, `pending` (a link to tap, in an email or an SMS),
 * `open` (WhatsApp, at `whatsappUrl`), `unsubscribed`, `none`, `unavailable`, `refused`, `denied`. `errors` has the words to
 * show, by field, in the shop's language; `network` and `server` are the SDK's own.
 */
export type Subscriptions = { ok: boolean; channels: Record<string, string>; whatsappUrl: string | null; errors: Record<string, string> };

type QueuedEvent = { visitor: string; id: string; at: number; json: string };
/** `sent` is what the server knows about it (deviceSignature). */
type Device = { kind: 'fid' | 'token'; id: string; enabled: boolean; sent?: string; sentAt?: number };

/** What became of a message shown in the app, until the server knows it. */
type Seen = { uid: string; visitor: string; id: number; did: 'shown' | 'clicked' | 'closed'; at: number; button?: number };

/** What stays on the disk between two openings of the app. */
export type Saved = {
    visitor: string;
    email?: string; // SHA-256, to notice another person
    phone?: string;
    lastEvent?: number;
    openedUrl?: string;
    queue: QueuedEvent[];
    device?: Device;
    /** They turned the notifications off in the app: the phone still allows them. */
    muted?: boolean;
    /** Missing in what the older versions kept. */
    seen?: Seen[];
};

type Call =
    | { do: 'event'; name: string; properties?: string; screen: string }
    | { do: 'identify'; email?: string; phone?: string }
    | { do: 'reset' }
    | { do: 'opened'; url: string }
    | { do: 'push'; kind: 'fid' | 'token'; id: string; enabled: boolean };

export type World = {
    key: string;
    app: AppInfo;
    consent: boolean;
    test: boolean;
    saved: Saved | null;
    now: () => number;
    save: (saved: Saved | null) => void;
    send: (path: string, body: string, done: (answer: Answer) => void) => void;
    log: (message: string) => void;
    /** Without it, the app shows no messages. */
    show?: (message: Message) => void;
};

const SDK = 'react-native/1.4.0';
const BATCH_EVENTS = 50;
const BATCH_BYTES = 240_000;
const MAX_PROPERTIES = 8000;
const MAX_EVENTS = 1000;
const FLUSH_COUNT = 20;
const FLUSH_AFTER = 3_000;
const KEEP_FOR = 7 * 86_400_000;
const VISIT_GAP = 30 * 60_000;
const DEVICE_REFRESH = 7 * 86_400_000;
const MAX_SEEN = 200;
const RETRIES = [5_000, 30_000, 120_000, 600_000];
const UNREADABLE = [400, 413, 422];
const NAME = /^[a-z][a-z0-9_]{0,63}$/;
const PUSH_ID = /^[A-Za-z0-9]{8,64}$/;

/**
 * The rules of the SDK (quicksend.ro/docs/api#aplicatii), the same on every platform
 * (cases.json): the queue, the visitor, the batches and their retries. No clock, timer, disk or
 * network of its own: the client gives them.
 */
export class Engine {
    private world: World;
    private state: Saved;
    private waiting: boolean; // for the consent: the calls stay in memory
    private refused = false;
    private held: { at: number; call: Call }[] = [];

    private inFlight = false;
    private halted = false; // the server doesn't know the app or the key: until the next start
    private hurry: boolean;
    private flushAt = 0;
    private retryAt = 0;
    private failures = 0;

    private deviceInFlight = false;
    private deviceHalted = false;
    private deviceRetryAt = 0;
    private deviceFailures = 0;

    private messages: Messages | null;
    private active = false; // the app is in front
    private away: number | null = null; // since when it isn't
    private asking = false;
    private askHalted = false;
    private asked: { at: number; whom: string } | null = null;
    private ttl = 0;
    private askRetryAt = 0;
    private askFailures = 0;
    private showingUid = '';
    private telling = false;
    private tellHalted = false;
    private tellRetryAt = 0;
    private tellFailures = 0;
    private changing = 0; // the subscriptions on their way

    constructor(world: World) {
        this.world = world;
        this.state = world.saved ?? { visitor: '', queue: [] };
        this.waiting = !world.consent;
        this.hurry = this.state.queue.length > 0;
        this.messages = world.show ? new Messages(world.show) : null;
        this.work();
    }

    get queued(): number {
        return this.state.queue.length;
    }

    /** A request is on its way. */
    get busy(): boolean {
        return this.inFlight || this.deviceInFlight || this.telling || this.changing > 0;
    }

    // What the app says

    track(name: string, properties: Properties = {}): void {
        if (name === 'identify' || !NAME.test(name)) {
            return this.world.log(`“${name}” can’t be an event’s name: lowercase letters, digits and “_”, starting with a letter.`);
        }
        const json = write(properties);
        if (json === undefined) {
            return this.world.log(`The properties of “${name}” can’t be written as JSON.`);
        }
        if (json.length > MAX_PROPERTIES) {
            return this.world.log(`The properties of “${name}” have more than 8,000 characters.`);
        }
        this.take({ do: 'event', name, properties: json === '{}' ? undefined : json, screen: typeof properties.screen === 'string' ? properties.screen : '' });
    }

    screen(name: string, properties: Properties = {}): void {
        this.track('screen_view', { ...properties, screen: name });
    }

    identify(who: { email?: string | null; phone?: string | null }): void {
        const email = filled(who.email);
        const phone = filled(who.phone);
        if (email || phone) {
            this.take({ do: 'identify', email, phone });
        }
    }

    reset(): void {
        this.take({ do: 'reset' });
    }

    openedUrl(url: string): void {
        this.take({ do: 'opened', url });
    }

    setPush(push: PushId): void {
        const [kind, id] = 'fid' in push ? (['fid', push.fid] as const) : (['token', push.token] as const);
        if (id) {
            this.take({ do: 'push', kind, id, enabled: push.enabled ?? true });
        }
    }

    subscribe(who: Subscriber, done: (said: Subscriptions) => void): void {
        this.change('subscribe', who, done);
    }

    unsubscribe(who: Subscriber, done: (said: Subscriptions) => void): void {
        this.change('unsubscribe', who, done);
    }

    /** What the customer the shop's server signed for is subscribed to. */
    subscriptions(customer: Customer, done: (said: Subscriptions) => void): void {
        this.change('state', { customer }, done);
    }

    /** Asked for at once and never again by itself: somebody looks at the screen and waits for the answer. */
    private change(action: 'subscribe' | 'unsubscribe' | 'state', who: Subscriber, done: (said: Subscriptions) => void): void {
        const channels = who.channels ?? [];
        const others = channels.filter((c) => c !== 'push');
        const push: Record<string, string> = channels.includes('push') ? { push: this.mute(action === 'unsubscribe') } : {};
        if (channels.length > 0 && others.length === 0) {
            return done({ ok: true, channels: push, whatsappUrl: null, errors: {} });
        }
        const email = filled(who.email);
        const phone = filled(who.phone);
        const { key, app } = this.world;
        this.changing++;
        this.world.send(
            `/api/app/subscriptions/${action}`,
            JSON.stringify({
                key,
                app_id: app.id,
                email,
                phone,
                first_name: filled(who.firstName),
                last_name: filled(who.lastName),
                channels: others.length > 0 ? others : undefined,
                text: filled(who.text),
                customer: who.customer ?? undefined,
            }),
            (answer) => {
                this.changing--;
                const said = readSubscriptions(answer);
                if (said.ok && action === 'subscribe') {
                    const on = (c: string) => others.includes(c);
                    this.identify({ email: on('email') ? email : undefined, phone: on('sms') || on('whatsapp') ? phone : undefined });
                }
                if (!said.ok && said.errors.server) {
                    this.world.log(`The subscription wasn’t taken (${said.errors.server}).`);
                }
                done({ ...said, channels: { ...said.channels, ...push } });
            },
        );
    }

    /** The notifications of this phone, which only the app can turn off without its settings. */
    private mute(muted: boolean): string {
        this.state.muted = muted || undefined;
        const device = this.state.device;
        if (device) {
            this.world.save(this.state);
            this.work();
        }

        return muted ? 'unsubscribed' : !device ? 'unavailable' : device.enabled ? 'subscribed' : 'denied';
    }

    /** Counts the click and gives the link of the notification; null when it isn't one of ours. */
    pushOpened(data: Record<string, unknown> | null | undefined): string | null {
        const push = readPush(data);
        if (!push) {
            return null;
        }
        this.world.send(`/push/c/${push.id}`, '{}', () => undefined);
        if (push.link) {
            this.openedUrl(push.link);
        }

        return push.link;
    }

    consent(given: boolean): void {
        const calls = this.held;
        this.held = [];
        this.waiting = false;
        this.refused = !given;
        this.messages?.unload(given);
        if (given) {
            calls.forEach(({ at, call }) => this.perform(call, at));

            return this.work();
        }
        // Only the phone's registration stays, tied to nobody: the notifications have their own permission.
        let device = this.state.device;
        for (const { call } of calls) {
            if (call.do === 'push') {
                device = { kind: call.kind, id: call.id, enabled: call.enabled };
            }
        }
        this.state = { visitor: device ? newVisitor() : '', queue: [], device, muted: device ? this.state.muted : undefined };
        this.hurry = false;
        this.flushAt = this.retryAt = this.failures = 0;
        this.world.save(device ? this.state : null);
        this.work();
    }

    /** Sends what waits now, even after a failure. */
    flush(): void {
        this.hurry = this.state.queue.length > 0;
        this.retryAt = this.deviceRetryAt = this.askRetryAt = this.tellRetryAt = 0;
        this.work();
    }

    /** The moment when there is something to do (milliseconds), for the timer. */
    get nextWake(): number | null {
        const times: number[] = [];
        if (!this.waiting && !this.refused && !this.inFlight && !this.halted && this.state.queue.length > 0) {
            times.push(Math.max(this.hurry ? 0 : this.flushAt, this.retryAt));
        }
        if (!this.waiting && !this.deviceInFlight && !this.deviceHalted && this.deviceDue) {
            times.push(this.deviceRetryAt);
        }
        if (this.canTell) {
            times.push(this.tellRetryAt);
        }
        if (this.canAsk) {
            times.push(Math.max(this.askRetryAt, this.askDue));
        }
        const wake = this.messages?.wake ?? null;
        if (wake !== null) {
            times.push(wake);
        }

        return times.length > 0 ? Math.min(...times) : null;
    }

    tick(): void {
        this.messages?.tick(this.world.now());
        this.work();
    }

    // The messages in the app

    /** The app is in front. The first time, and after half an hour away, it was opened. */
    foreground(): void {
        if (!this.messages || this.active) {
            return;
        }
        const now = this.world.now();
        this.active = true;
        if (this.away === null || now - this.away >= VISIT_GAP) {
            // What shows now is decided by what the server says now.
            if (this.canAsk && now >= this.askDue) {
                this.messages.unload(false);
            }
            this.messages.happened('open', '', now);
        }
        this.work();
    }

    background(): void {
        if (this.active) {
            this.active = false;
            this.away = this.world.now();
            this.messages?.background();
        }
    }

    /** While the customer pays, for example: what would show waits. */
    hold(on: boolean): void {
        if (this.messages) {
            this.messages.held = on;
            this.tick();
        }
    }

    shown(): void {
        const message = this.messages?.showing;
        if (message) {
            this.messages!.shown(this.world.now());
            this.showingUid = uuid();
            this.tell(message.id, 'shown');
        }
    }

    clicked(button: number): void {
        const message = this.messages?.showing;
        if (message) {
            this.messages!.gone(true);
            // The page or the screen it leads to is a visit that started here.
            const link = message.buttons.find((b) => b.n === button && b.action === 'link')?.url;
            if (link) {
                this.openedUrl(link);
            }
            this.tell(message.id, 'clicked', button);
        }
    }

    closed(): void {
        const message = this.messages?.showing;
        if (message) {
            this.messages!.gone(false);
            this.tell(message.id, 'closed');
        }
    }

    /** It could not be shown: nothing to tell, it waits for its next moment. */
    dropped(): void {
        this.messages?.gone(false);
    }

    private tell(id: number, did: Seen['did'], button?: number): void {
        if (this.refused) {
            return;
        }
        this.state.seen = [...(this.state.seen ?? []), { uid: this.showingUid, visitor: this.state.visitor, id, did, at: this.world.now(), button }].slice(-MAX_SEEN);
        this.world.save(this.state);
        this.work();
    }

    /** Whom the messages are for: another person, or this one once they said who they are, has others. */
    private get whom(): string {
        return `${this.state.visitor}|${this.state.email ?? ''}|${this.state.phone ?? ''}`;
    }

    private get askDue(): number {
        return this.asked?.whom === this.whom ? this.asked.at + this.ttl : 0;
    }

    /** What was shown is told first, and who they are too: the answer depends on both. */
    private get canAsk(): boolean {
        return (
            this.messages !== null &&
            this.active &&
            !this.waiting &&
            !this.refused &&
            !this.asking &&
            !this.askHalted &&
            !this.state.seen?.length &&
            !this.state.queue.some((e) => e.json.includes('"e":"identify"'))
        );
    }

    private ask(): void {
        const now = this.world.now();
        if (!this.canAsk || now < this.askRetryAt || now < this.askDue) {
            return;
        }
        if (!this.state.visitor) {
            this.state.visitor = newVisitor();
            this.world.save(this.state);
        }
        const about = this.whom;
        if (this.asked && this.asked.whom !== about) {
            this.messages?.unload(true);
        }
        this.asking = true;
        this.world.send('/api/app/messages', JSON.stringify(this.phone(this.state.visitor)), (answer) => this.askAnswered(answer, about));
    }

    private askAnswered(answer: Answer, about: string): void {
        this.asking = false;
        const reply = read(answer.body);
        if (answer.status === 200 && Array.isArray(reply?.messages)) {
            this.askFailures = this.askRetryAt = 0;
            // Someone else took the phone meanwhile: theirs are asked for now.
            if (about === this.whom && !this.refused) {
                const now = this.world.now();
                this.asked = { at: now, whom: about };
                this.ttl = Math.max(60, Number(reply.ttl) || 900) * 1000;
                this.messages?.load(reply.messages.map((m: unknown) => readMessage(m, now)).filter((m) => m !== null), now);
            }
        } else if (UNREADABLE.includes(answer.status) || answer.status === 403 || answer.status === 404) {
            this.askHalted = true;
            this.world.log(`The in-app messages couldn’t be asked for (${answer.status}).`);
        } else {
            this.askRetryAt = this.world.now() + delay(this.askFailures++, answer.retryAfter);
        }
        this.work();
    }

    private get canTell(): boolean {
        return !this.waiting && !this.telling && !this.tellHalted && !!this.state.seen?.length;
    }

    private sendSeen(): void {
        const { state, world } = this;
        const now = world.now();
        if (!this.canTell || now < this.tellRetryAt) {
            return;
        }
        const fresh = (state.seen ?? []).filter((s) => now - s.at <= KEEP_FOR);
        // A request is one visitor's.
        const visitor = fresh[0]?.visitor;
        if (visitor === undefined) {
            state.seen = undefined;

            return world.save(state);
        }
        const other = fresh.findIndex((s) => s.visitor !== visitor);
        const batch = fresh.slice(0, Math.min(BATCH_EVENTS, other < 0 ? fresh.length : other));
        this.telling = true;
        world.send(
            '/api/app/messages/seen',
            JSON.stringify({ ...this.phone(visitor), seen: batch.map(({ uid, id, did, at, button }) => ({ uid, id, did, at: new Date(at).toISOString(), button })) }),
            (answer) => this.told(answer, new Set(batch)),
        );
    }

    private told(answer: Answer, batch: Set<Seen>): void {
        this.telling = false;
        const reply = read(answer.body);
        if ((answer.status === 200 && reply && 'ok' in reply) || UNREADABLE.includes(answer.status)) {
            this.tellFailures = this.tellRetryAt = 0;
            const left = (this.state.seen ?? []).filter((s) => !batch.has(s));
            this.state.seen = left.length > 0 ? left : undefined;
            if (!this.refused) {
                this.world.save(this.state);
            }
        } else if (answer.status === 403 || answer.status === 404) {
            this.tellHalted = true;
        } else {
            this.tellRetryAt = this.world.now() + delay(this.tellFailures++, answer.retryAfter);
        }
        this.work();
    }

    private phone(visitor: string): Record<string, unknown> {
        const { key, app, test } = this.world;

        return { key, app_id: app.id, app_version: app.version, platform: app.platform, visitor, test, sdk: SDK };
    }

    // The calls

    private take(call: Call): void {
        if (this.waiting) {
            this.held.push({ at: this.world.now(), call });
            if (this.held.length > MAX_EVENTS) {
                this.held.shift();
            }

            return;
        }
        if (this.refused && call.do !== 'push') {
            return;
        }
        this.perform(call, this.world.now());
        this.work();
    }

    private perform(call: Call, at: number): void {
        const state = this.state;
        switch (call.do) {
            case 'event':
                this.add(call.name, call.properties, {}, at);
                this.hurry = this.hurry || call.name === 'order';
                if (call.name === 'screen_view') {
                    this.messages?.happened('screen', call.screen, this.world.now());
                } else {
                    this.messages?.happened('event', call.name, this.world.now());
                }
                break;
            case 'identify': {
                const email = call.email && sha256(call.email.toLowerCase());
                const phone = call.phone && sha256(call.phone.replace(/\D/g, '').slice(-9));
                // A visitor is one contact: someone else on this phone is another visitor.
                if ((email && state.email && email !== state.email) || (phone && state.phone && phone !== state.phone)) {
                    this.newPerson();
                }
                state.email = email ?? state.email;
                state.phone = phone ?? state.phone;
                this.add('identify', undefined, { email: call.email, phone: call.phone }, at);
                this.hurry = true;
                break;
            }
            case 'reset':
                this.newPerson();
                this.world.save(state);
                break;
            case 'opened':
                state.openedUrl = call.url.slice(0, 2000);
                this.world.save(state);
                break;
            case 'push':
                this.deviceHalted = this.deviceHalted && state.device?.id === call.id;
                state.device = { kind: call.kind, id: call.id, enabled: call.enabled, sent: state.device?.sent, sentAt: state.device?.sentAt };
                state.visitor = state.visitor || newVisitor();
                this.world.save(state);
        }
    }

    private add(name: string, properties: string | undefined, fields: Record<string, string | undefined>, at: number): void {
        const state = this.state;
        state.visitor = state.visitor || newVisitor();
        const id = uuid();
        let json = `{"id":"${id}","e":"${name}","at":"${new Date(at).toISOString()}"`;
        if (properties) {
            json += `,"p":${properties}`;
        }
        for (const [field, value] of Object.entries(fields)) {
            json += value === undefined ? '' : `,"${field}":${JSON.stringify(value)}`;
        }
        // identify isn't a visit: the next event starts it.
        if (name !== 'identify') {
            if (state.openedUrl !== undefined) {
                json += `,"u":${JSON.stringify(state.openedUrl)}`;
            }
            if (state.openedUrl !== undefined || state.lastEvent === undefined || at - state.lastEvent >= VISIT_GAP) {
                json += ',"start":true';
            }
            state.openedUrl = undefined;
            state.lastEvent = at;
        }
        state.queue.push({ visitor: state.visitor, id, at, json: json + '}' });
        if (state.queue.length > MAX_EVENTS) {
            state.queue = state.queue.slice(-MAX_EVENTS);
        }
        // From the first one that waits: those after it don't put the sending off, nor does a clock set back.
        const latest = this.world.now() + FLUSH_AFTER;
        this.flushAt = state.queue.length === 1 ? latest : Math.min(this.flushAt, latest);
        this.world.save(state);
    }

    private newPerson(): void {
        this.messages?.unload(true);
        this.state.visitor = newVisitor();
        this.state.email = this.state.phone = this.state.openedUrl = undefined;
        this.state.lastEvent = undefined;
    }

    // The sending

    private work(): void {
        this.sendEvents();
        this.sendDevice();
        this.sendSeen();
        this.ask();
    }

    private sendEvents(): void {
        const { state, world } = this;
        if (this.waiting || this.refused || this.inFlight || this.halted || state.queue.length === 0) {
            return;
        }
        const now = world.now();
        if (now < this.retryAt || !(this.hurry || state.queue.length >= FLUSH_COUNT || now >= this.flushAt)) {
            return;
        }
        const fresh = state.queue.filter((e) => now - e.at <= KEEP_FOR);
        if (fresh.length < state.queue.length) {
            state.queue = fresh;
            world.save(state);
        }
        // A batch is one visitor's.
        const visitor = state.queue[0]?.visitor;
        if (visitor === undefined) {
            return;
        }
        const batch: QueuedEvent[] = [];
        let size = 0;
        for (const event of state.queue.slice(0, BATCH_EVENTS)) {
            size += utf8(event.json).length + 1;
            if (event.visitor !== visitor || (batch.length > 0 && size > BATCH_BYTES)) {
                break;
            }
            batch.push(event);
        }
        this.hurry = true; // until the queue is empty
        this.inFlight = true;
        const ids = new Set(batch.map((e) => e.id));
        world.send(
            `/t/${world.key}/app`,
            `{"app":${JSON.stringify({ ...world.app, sdk: SDK })},"v":"${visitor}","sent_at":"${new Date(now).toISOString()}","test":${world.test},"events":[${batch.map((e) => e.json).join(',')}]}`,
            (answer) => this.eventsAnswered(answer, ids),
        );
    }

    private eventsAnswered(answer: Answer, ids: Set<string>): void {
        this.inFlight = false;
        const { log, app, now } = this.world;
        const reply = read(answer.body);
        if (answer.status === 200 && reply && 'accepted' in reply) {
            for (const refusal of Array.isArray(reply.refused) ? reply.refused : []) {
                log(`Event refused: ${refusal?.reason}`);
            }
            this.done(ids);
        } else if (UNREADABLE.includes(answer.status)) {
            log(`The server couldn’t read the batch (${answer.status}): its events are lost.`);
            this.done(ids);
        } else if (answer.status === 403 || answer.status === 404) {
            this.halted = true;
            log(answer.status === 403 ? `The app ${app.id} isn’t in Settings › Technical setup & API.` : 'The tracking key is wrong or the account is stopped.');
        } else {
            this.retryAt = now() + delay(this.failures++, answer.retryAfter);
        }
        this.work();
    }

    private done(ids: Set<string>): void {
        this.failures = this.retryAt = 0;
        const left = this.state.queue.filter((e) => !ids.has(e.id));
        if (left.length < this.state.queue.length) {
            this.state.queue = left;
            this.world.save(this.state);
        }
        this.hurry = left.length > 0;
    }

    private get deviceSignature(): string {
        const device = this.state.device;

        return device ? `${device.kind}:${device.id}|${this.reachable}|${this.world.app.version}|${this.state.visitor}` : '';
    }

    private get reachable(): boolean {
        return this.state.device?.enabled === true && !this.state.muted;
    }

    private get deviceDue(): boolean {
        const device = this.state.device;

        return device !== undefined && (device.sent !== this.deviceSignature || this.world.now() - (device.sentAt ?? 0) >= DEVICE_REFRESH);
    }

    private sendDevice(): void {
        const { state, world } = this;
        const device = state.device;
        if (!device || this.waiting || this.deviceInFlight || this.deviceHalted || world.now() < this.deviceRetryAt || !this.deviceDue) {
            return;
        }
        const signature = this.deviceSignature;
        this.deviceInFlight = true;
        world.send(
            '/api/push/devices',
            JSON.stringify({
                key: world.key,
                [device.kind]: device.id,
                platform: world.app.platform,
                enabled: this.reachable,
                app_id: world.app.id,
                app_version: world.app.version,
                visitor: state.visitor,
                test: world.test,
            }),
            (answer) => this.deviceAnswered(answer, signature),
        );
    }

    private deviceAnswered(answer: Answer, signature: string): void {
        this.deviceInFlight = false;
        const reply = read(answer.body);
        if (answer.status === 200 && reply && 'ok' in reply) {
            this.deviceFailures = this.deviceRetryAt = 0;
            if (this.state.device) {
                this.state.device.sent = signature;
                this.state.device.sentAt = this.world.now();
            }
            this.world.save(this.state);
        } else if (UNREADABLE.includes(answer.status) || answer.status === 403 || answer.status === 404) {
            this.deviceHalted = true;
            this.world.log(`The phone wasn’t registered for push (${answer.status}).`);
        } else {
            this.deviceRetryAt = this.world.now() + delay(this.deviceFailures++, answer.retryAfter);
        }
        this.work();
    }
}

/** The ID and the link of one of our notifications, from its data; null when it isn't ours. */
export function readPush(data: Record<string, unknown> | null | undefined): { id: string; link: string | null } | null {
    const id = data?.qs_id;

    return typeof id === 'string' && PUSH_ID.test(id) ? { id, link: filled(data?.qs_url) ?? filled(data?.url) ?? null } : null;
}

function readSubscriptions(answer: Answer): Subscriptions {
    const reply = read(answer.body);
    const channels = reply?.channels;
    if (answer.status === 200 && typeof channels === 'object' && channels !== null) {
        const said = Object.entries(channels as Record<string, { status?: unknown; url?: unknown } | null>);

        return {
            ok: true,
            channels: Object.fromEntries(said.map(([channel, of]) => [channel, String(of?.status ?? '')])),
            whatsappUrl: said.map(([, of]) => filled(of?.url)).find((url) => url) ?? null,
            errors: {},
        };
    }
    const errors = Object.entries(typeof reply?.errors === 'object' && reply.errors !== null ? reply.errors : {}).filter(([, words]) => typeof words === 'string') as [string, string][];

    return {
        ok: false,
        channels: {},
        whatsappUrl: null,
        errors: errors.length > 0 ? Object.fromEntries(errors) : answer.status === 0 ? { network: 'No internet connection.' } : { server: `HTTP ${answer.status}` },
    };
}

function delay(failures: number, retryAfter = 0): number {
    return Math.max(RETRIES[Math.min(failures, RETRIES.length - 1)]!, Math.min(retryAfter || 0, 86_400) * 1000);
}

function filled(value: unknown): string | undefined {
    return (typeof value === 'string' && value.trim()) || undefined;
}

function write(value: unknown): string | undefined {
    try {
        return JSON.stringify(value);
    } catch {
        return undefined;
    }
}

function read(body: string | undefined): Record<string, unknown> | null {
    try {
        const value: unknown = JSON.parse(body ?? '');

        return typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : null;
    } catch {
        return null;
    }
}

/** Hermes may have no crypto: these IDs only have to be different, not secret. */
function random(count: number): number[] {
    const source = (globalThis as { crypto?: { getRandomValues?: (a: Uint8Array) => Uint8Array } }).crypto;
    if (source?.getRandomValues) {
        return Array.from(source.getRandomValues(new Uint8Array(count)));
    }

    return Array.from({ length: count }, () => Math.floor(Math.random() * 256));
}

const hex = (bytes: number[]) => bytes.map((b) => b.toString(16).padStart(2, '0')).join('');

const newVisitor = () => hex(random(16));

function uuid(): string {
    const b = random(16);
    b[6] = (b[6]! & 0x0f) | 0x40;
    b[8] = (b[8]! & 0x3f) | 0x80;

    return hex(b).replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5');
}
