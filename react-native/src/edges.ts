/** What is known of the phone without a native module. */
export type Phone = {
    os: string;
    width: number;
    height: number;
    /** An iPad. */
    pad?: boolean;
    /** Android: how tall the status bar is. */
    statusBar?: number;
    /** Android: the API level. */
    version?: number;
};

/**
 * What the system draws over: the status bar, the island, the home line, Android's navigation. By the size of the
 * phone, because React Native gives it only through SafeAreaView, which is on its way out, or through a package the
 * app may not have.
 */
export function edges({ os, width, height, pad = false, statusBar = 0, version = 0 }: Phone): { top: number; bottom: number } {
    if (os !== 'ios') {
        // From Android 15 the app is drawn under the navigation too, 48 dp with its three buttons.
        return { top: statusBar, bottom: version >= 35 ? 48 : 0 };
    }
    if (pad) {
        return { top: 24, bottom: 20 };
    }
    if (Math.max(width, height) < 812) {
        return { top: width > height ? 0 : 20, bottom: 0 };
    }

    return width > height ? { top: 0, bottom: 21 } : { top: 59, bottom: 34 };
}
