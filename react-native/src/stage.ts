import type { Client } from './client.ts';
import type { Engine } from './engine.ts';
import type { Message } from './messages.ts';

type Show = (message: Message) => void;

/**
 * Between the engine and <QuickSendMessages />: whichever comes first waits for the other. Without the
 * component there is nowhere to show a message, so none is asked for.
 */
class Stage {
    private client: Client | null = null;
    private show: Show | null = null;
    private front = true;

    /** The engine asks for a message to be shown. */
    present: Show = (message) => {
        if (this.show) {
            this.show(message);
        } else {
            this.tell((engine) => engine.dropped());
        }
    };

    open(client: Client): void {
        this.client = client;
        this.look();
    }

    /** The component is on the screen; gives what takes it off. */
    enter(show: Show): () => void {
        this.show = show;
        this.look();

        return () => {
            this.show = null;
            this.look();
        };
    }

    /** The app came to the front, or left it. */
    move(front: boolean): void {
        this.front = front;
        this.look();
    }

    tell(work: (engine: Engine) => void): void {
        this.client?.run(work);
    }

    private look(): void {
        const there = this.front && this.show !== null;
        this.tell((engine) => (there ? engine.foreground() : engine.background()));
    }
}

export const stage = new Stage();
