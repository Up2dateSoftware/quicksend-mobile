/** `n` is from 1, as the server counts them. */
export type MessageButton = { n: number; label: string; action: 'link' | 'copy' | 'close'; url?: string };

/** A message of the customer's, shown over the app: what it says and when. */
export type Message = {
    id: number;
    shape: 'modal' | 'banner' | 'full';
    /** Of a banner. */
    position: 'top' | 'bottom';
    title: string;
    body: string;
    image: string | null;
    code: string | null;
    buttons: MessageButton[];
    colors: { background: string; text: string; button: string; button_text: string };
};

type Timed = Message & {
    on: string; // open, screen or event
    value: string;
    delay: number;
    left: number | null; // how many times it may still show; null: until a click
    every: number;
    next: number; // not before
};

const MAX_MOMENTS = 20;

const same = (name: unknown) => (typeof name === 'string' ? name.trim().toLowerCase() : '');
const text = (value: unknown) => (typeof value === 'string' ? value : '');

export function readMessage(value: unknown, now: number): Timed | null {
    const json = (typeof value === 'object' && value !== null ? value : {}) as Record<string, any>;
    if (typeof json.id !== 'number' || !['modal', 'banner', 'full'].includes(json.shape)) {
        return null;
    }
    const color = (key: string, fallback: string) => text(json.colors?.[key]) || fallback;

    return {
        id: json.id,
        shape: json.shape,
        position: json.position === 'top' ? 'top' : 'bottom',
        title: text(json.title),
        body: text(json.body),
        image: text(json.image) || null,
        code: text(json.code) || null,
        buttons: (Array.isArray(json.buttons) ? json.buttons : []).filter((b) => text(b?.label) && ['link', 'copy', 'close'].includes(b?.action)),
        colors: { background: color('background', '#FFFFFF'), text: color('text', '#111827'), button: color('button', '#111827'), button_text: color('button_text', '#FFFFFF') },
        on: text(json.on) || 'open',
        value: same(json.value),
        delay: (Number(json.delay) || 0) * 1000,
        left: typeof json.left === 'number' ? json.left : null,
        every: (Number(json.every) || 0) * 1000,
        next: now + (Number(json.wait) || 0) * 1000,
    };
}

/**
 * Which message shows and when: one at a time, at its moment, as often as it may. It knows nothing of
 * the network or of the screen; the engine asks the server and tells it what happened to each.
 */
export class Messages {
    private show: (message: Message) => void;
    private list: Timed[] = [];
    private loaded = false;
    /** What happened before the server answered, in order. */
    private moments: { on: string; value: string }[] = [];
    private planned: { message: Timed; at: number } | null = null;
    showing: Timed | null = null;
    held = false;

    constructor(show: (message: Message) => void) {
        this.show = show;
    }

    /** Someone else, or an opening that has to wait for what the server says now. */
    unload(keepMoments: boolean): void {
        this.loaded = false;
        this.list = [];
        this.planned = null;
        this.moments = keepMoments ? this.moments : [];
    }

    load(messages: Timed[], now: number): void {
        this.list = messages;
        this.loaded = true;
        // A message planned before may be over, or someone else's.
        if (this.planned && !messages.some((m) => m.id === this.planned!.message.id)) {
            this.planned = null;
        }
        const before = this.moments;
        this.moments = [];
        for (const { on, value } of before) {
            if (!this.planned && !this.showing) {
                this.happened(on, value, now);
            }
        }
    }

    happened(on: string, name: string, now: number): void {
        const value = same(name);
        // Gone from its screen before its time.
        if (on === 'screen' && this.planned?.message.on === 'screen' && this.planned.message.value !== value) {
            this.planned = null;
        }
        if (!this.loaded) {
            this.moments = [...this.moments, { on, value }].slice(-MAX_MOMENTS);

            return;
        }
        if (this.planned || this.showing) {
            return;
        }
        const message = this.list.find((m) => m.on === on && (on === 'open' || m.value === value) && (m.left ?? 1) > 0 && now >= m.next);
        if (message) {
            this.planned = { message, at: now + message.delay };
            this.tick(now);
        }
    }

    tick(now: number): void {
        const planned = this.planned;
        if (planned && !this.held && !this.showing && now >= planned.at) {
            this.planned = null;
            this.showing = planned.message;
            this.show(planned.message);
        }
    }

    /** It is on the screen. */
    shown(now: number): void {
        const message = this.list.find((m) => m.id === this.showing?.id);
        if (message) {
            message.left = message.left === null ? null : message.left - 1;
            message.next = now + message.every;
        }
    }

    gone(clicked: boolean): void {
        if (clicked) {
            this.list = this.list.filter((m) => m.id !== this.showing?.id);
        }
        this.showing = null;
    }

    background(): void {
        this.planned = null;
    }

    get wake(): number | null {
        return this.held || this.showing ? null : (this.planned?.at ?? null);
    }
}
