import AsyncStorage from '@react-native-async-storage/async-storage';
import { AppState, Dimensions, Linking, Platform } from 'react-native';
import { Client } from './client.ts';
import type { Storage } from './client.ts';
import type { Customer, Engine, Properties, PushId, Subscriber, Subscriptions } from './engine.ts';
import { stage } from './stage.ts';

export { QuickSendMessages } from './QuickSendMessages.tsx';
export type { QuickSendMessagesProps } from './QuickSendMessages.tsx';
export type { Customer, Properties, PushId, Storage, Subscriber, Subscriptions };

export type StartOptions = {
    /** The tracking key, from Settings › Technical setup & API. Never the REST key (sk_live_…). */
    key: string;
    /** The app's ID, as it is in Settings: the bundle ID on iOS, the applicationId on Android. */
    appId: string;
    /** The app's version, for the reports and the push. */
    version?: string;
    /** `wait`: nothing is kept or sent until `QuickSend.consent(true)`. */
    consent?: 'given' | 'wait';
    /** The events don't count in the reports, and the refusals are written to the console. */
    test?: boolean;
    /** Instead of AsyncStorage. */
    storage?: Storage;
    server?: string;
};

let client: Client | null = null;

function run(work: Parameters<Client['run']>[0]): void {
    if (client) {
        client.run(work);
    } else {
        console.warn('QuickSend: call QuickSend.start({ key, appId }) first.');
    }
}

function asks(ask: (engine: Engine, done: (said: Subscriptions) => void) => void): Promise<Subscriptions> {
    run(() => undefined); // says in the console when nothing started

    return client?.asks(ask) ?? Promise.resolve({ ok: false, channels: {}, whatsappUrl: null, errors: { server: 'QuickSend.start was not called.' } });
}

function tablet(): boolean {
    if (Platform.OS === 'ios') {
        return Platform.isPad;
    }
    const { width, height } = Dimensions.get('window');

    return Math.min(width, height) >= 600;
}

/** A copy: the app may change its object later. Undefined when it can't be JSON. */
function copy(properties: Properties | undefined): Properties | undefined {
    try {
        return JSON.parse(JSON.stringify(properties ?? {})) as Properties;
    } catch {
        return undefined;
    }
}

/**
 * QuickSend in a React Native app: the same events as on the site, who the customer is, the phone's
 * registration for push, and, with <QuickSendMessages />, the messages shown in the app. Nothing here
 * throws; only the subscriptions have an answer to wait for.
 *
 *     QuickSend.start({ key: 'CHEIA_DE_TRACKING', appId: 'ro.magazin.app', version: '3.2.0' });
 *     QuickSend.screen('Produs', { product_id: '755' });
 *     QuickSend.track('add_to_cart', { product_id: '755', price: 49.9, quantity: 1 });
 *     QuickSend.identify({ email: 'ana@exemplu.ro' });
 */
export const QuickSend = {
    /** Once, when the app starts. */
    start(options: StartOptions): void {
        if (client) {
            return;
        }
        const started = new Client({
            key: options.key,
            app: { id: options.appId, version: options.version ?? '', platform: Platform.OS === 'ios' ? 'ios' : 'android', device: tablet() ? 'tablet' : 'mobile' },
            consent: options.consent !== 'wait',
            test: options.test ?? false,
            server: (options.server ?? 'https://quicksend.ro').replace(/\/$/, ''),
            storage: options.storage ?? AsyncStorage,
            show: stage.present,
        });
        client = started;
        stage.open(started);
        // The app goes to the background or comes back: what waits leaves now.
        AppState.addEventListener('change', (state) => {
            if (state === 'background' || state === 'active') {
                started.run((engine) => engine.flush());
                stage.move(state === 'active');
            }
        });
    },

    /** The answer of the consent window. `false` deletes the visitor and what wasn't sent yet. */
    consent(given: boolean): void {
        run((engine) => engine.consent(given));
    },

    /** A screen of the app: `screen_view`. */
    screen(name: string, properties?: Properties): void {
        const kept = copy(properties);
        if (kept) {
            run((engine) => engine.screen(name, kept));
        }
    },

    /** An event: the standard ones (product_view, add_to_cart, order…) or one of your own. */
    track(name: string, properties?: Properties): void {
        const kept = copy(properties);
        if (kept) {
            run((engine) => engine.track(name, kept));
        }
    },

    /** Who the customer is, at login or at an order. */
    identify(who: { email?: string | null; phone?: string | null }): void {
        run((engine) => engine.identify(who));
    },

    /** At logout: what follows is someone else's, and so are this phone's notifications. */
    reset(): void {
        run((engine) => engine.reset());
    },

    /** A link opened the app: a visit starts, with the source in its UTM. */
    openedUrl(url: string): void {
        run((engine) => engine.openedUrl(url));
    },

    /**
     * The phone's Firebase Installation ID (`onRegistered`) or its old registration token, and
     * whether the user allows notifications.
     */
    setPush(push: PushId): void {
        run((engine) => engine.setPush(push));
    },

    /**
     * Somebody subscribes, from a screen of the app: `channels` are email, sms, whatsapp and push, `text` is what they read
     * and agreed to, kept as the proof. The email may ask for a click, an SMS always does, and for WhatsApp the chat opens
     * with the word already written (`open: false` leaves `whatsappUrl` to you).
     */
    async subscribe({ open = true, ...who }: Subscriber & { channels: string[]; open?: boolean }): Promise<Subscriptions> {
        const said = await asks((engine, done) => engine.subscribe(who, done));
        if (open && said.whatsappUrl) {
            Linking.openURL(said.whatsappUrl).catch(() => undefined);
        }

        return said;
    },

    /** Somebody leaves, at once: from the `channels` named, or from all of the email or the phone given. */
    unsubscribe(who: Subscriber): Promise<Subscriptions> {
        return asks((engine, done) => engine.unsubscribe(who, done));
    },

    /** What the customer your server signed for is subscribed to, for a screen of preferences. */
    subscriptions(customer: Customer): Promise<Subscriptions> {
        return asks((engine, done) => engine.subscriptions(customer, done));
    },

    /**
     * A notification was opened: the click is counted. Gives the link to show in the app, or null
     * when the notification isn't from QuickSend.
     */
    pushOpened(data: Record<string, unknown> | null | undefined): string | null {
        return client?.pushOpened(data) ?? null;
    },

    /** While the customer pays or films, for example: the message that would show waits for `holdMessages(false)`. */
    holdMessages(on: boolean): void {
        run((engine) => engine.hold(on));
    },

    /** Sends what waits now. The SDK does it by itself; useful in tests. */
    flush(): void {
        run((engine) => engine.flush());
    },
};
