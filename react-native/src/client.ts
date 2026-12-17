import { Engine, readPush } from './engine.ts';
import type { Answer, AppInfo, Saved, Subscriptions } from './engine.ts';
import type { Message } from './messages.ts';

/** AsyncStorage, or anything that keeps texts by a name. */
export type Storage = {
    getItem: (key: string) => Promise<string | null>;
    setItem: (key: string, value: string) => Promise<unknown>;
    removeItem: (key: string) => Promise<unknown>;
};

export type ClientOptions = { key: string; app: AppInfo; consent: boolean; test: boolean; server: string; storage: Storage; show?: (message: Message) => void };

/** The engine with a real clock, disk and network. What the app says before the disk is read waits. */
export class Client {
    private options: ClientOptions;
    private engine: Engine | null = null;
    private early: ((engine: Engine) => void)[] = [];
    private timer: ReturnType<typeof setTimeout> | null = null;
    private writing = false;
    private next: { saved: string | null } | null = null;

    constructor(options: ClientOptions) {
        this.options = options;
        void this.open();
    }

    private get name(): string {
        return `quicksend:${this.options.key}`;
    }

    private async open(): Promise<void> {
        let saved: Saved | null = null;
        try {
            const value = JSON.parse((await this.options.storage.getItem(this.name)) ?? 'null') as Saved | null;
            saved = value && typeof value.visitor === 'string' && Array.isArray(value.queue) ? value : null;
        } catch {
            // Nothing there, or not readable: a new visitor.
        }
        const { key, app, consent, test } = this.options;
        const engine = new Engine({
            key,
            app,
            consent,
            test,
            saved,
            now: Date.now,
            save: (state) => this.save(state === null ? null : JSON.stringify(state)),
            send: (path, body, done) => void this.post(path, body).then((answer) => this.safely(() => done(answer))),
            log: (message) => this.log(message),
            show: this.options.show,
        });
        this.engine = engine;
        const early = this.early;
        this.early = [];
        early.forEach((work) => this.safely(() => work(engine)));
        this.arm();
    }

    run(work: (engine: Engine) => void): void {
        const engine = this.engine;
        if (engine) {
            this.safely(() => work(engine));
        } else {
            this.early.push(work);
        }
    }

    /** What the app waits for: the answer always comes, also without a network. */
    asks(ask: (engine: Engine, done: (said: Subscriptions) => void) => void): Promise<Subscriptions> {
        return new Promise((done) => this.run((engine) => ask(engine, done)));
    }

    pushOpened(data: Record<string, unknown> | null | undefined): string | null {
        const push = readPush(data);
        if (push) {
            this.run((engine) => engine.pushOpened(data));
        }

        return push?.link ?? null;
    }

    /** For the tests: whether nothing waits. */
    get idle(): boolean {
        return this.engine !== null && this.engine.queued === 0 && !this.engine.busy && this.engine.nextWake === null && !this.writing;
    }

    close(): void {
        if (this.timer !== null) {
            clearTimeout(this.timer);
        }
    }

    /** Never the app's problem. */
    private safely(work: () => void): void {
        try {
            work();
        } catch (error) {
            this.log(`Error: ${String(error)}`);
        }
        this.arm();
    }

    private log(message: string): void {
        if (this.options.test) {
            console.info(`QuickSend: ${message}`);
        }
    }

    private arm(): void {
        if (this.timer !== null) {
            clearTimeout(this.timer);
            this.timer = null;
        }
        const wake = this.engine?.nextWake ?? null;
        if (wake !== null) {
            this.timer = setTimeout(() => this.run((engine) => engine.tick()), Math.max(0, wake - Date.now()) + 5);
        }
    }

    /** One write at a time, the last state wins. */
    private save(saved: string | null): void {
        this.next = { saved };
        if (!this.writing) {
            void this.write();
        }
    }

    private async write(): Promise<void> {
        this.writing = true;
        while (this.next) {
            const { saved } = this.next;
            this.next = null;
            try {
                await (saved === null ? this.options.storage.removeItem(this.name) : this.options.storage.setItem(this.name, saved));
            } catch (error) {
                this.log(`Can’t write to disk: ${String(error)}`);
            }
        }
        this.writing = false;
    }

    private async post(path: string, body: string): Promise<Answer> {
        const stop = new AbortController();
        const late = setTimeout(() => stop.abort(), 15_000);
        try {
            const response = await fetch(this.options.server + path, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
                credentials: 'omit',
                body,
                signal: stop.signal,
            });

            return { status: response.status, body: await response.text(), retryAfter: Number(response.headers.get('Retry-After')) || undefined };
        } catch {
            return { status: 0 };
        } finally {
            clearTimeout(late);
        }
    }
}
