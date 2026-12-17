import { useEffect, useState } from 'react';
import { AppState, Image, Linking, Modal, Platform, Pressable, ScrollView, StatusBar, StyleSheet, Text, View, useWindowDimensions } from 'react-native';
import { edges } from './edges.ts';
import { stage } from './stage.ts';
import type { Message, MessageButton, MessageStyle } from './messages.ts';
import { heavy, mix, pictured, see } from './paint.ts';

export type QuickSendMessagesProps = {
    /** Where a button leads: open the screen for it and return true. Without it, the phone opens the link. */
    onLink?: (url: string) => boolean | void;
    /** React Native has no clipboard of its own: give it the app's. Without it, the buttons that copy the code are left out. */
    onCopy?: (code: string) => void;
};

/**
 * The messages in the app. Once, next to the app's navigation, as the last child of its root view:
 *
 *     <View style={{ flex: 1 }}>
 *         <Navigation />
 *         <QuickSendMessages onLink={open} onCopy={Clipboard.setString} />
 *     </View>
 */
export function QuickSendMessages({ onLink, onCopy }: QuickSendMessagesProps) {
    const [shown, setShown] = useState<{ message: Message; ratio: number | null; behind: boolean } | null>(null);

    useEffect(() => {
        // The pictures first: a message doesn't grow under the customer's finger.
        const size = (url: string) =>
            new Promise<number>((found, missing) => {
                Image.getSize(url, (width, height) => found(height / Math.max(1, width)), missing);
            });
        const off = stage.enter((message) => {
            void Promise.all([pictured(message.image, size), pictured(message.style.background_image, size)]).then(([ratio, behind]) => {
                if (AppState.currentState !== 'active' || (ratio === null && !message.title)) {
                    return stage.tell((engine) => engine.dropped());
                }
                setShown({ message, ratio, behind: behind !== null });
                stage.tell((engine) => engine.shown());
            });
        });

        return off;
    }, []);

    if (!shown) {
        return null;
    }
    const { message, ratio, behind } = shown;
    const close = () => {
        setShown(null);
        stage.tell((engine) => engine.closed());
    };
    const press = (button: MessageButton) => {
        if (button.action === 'close') {
            return close();
        }
        if (button.action === 'copy') {
            onCopy?.(message.code ?? '');
        }
        setShown(null);
        stage.tell((engine) => engine.clicked(button.n));
        if (button.action === 'link' && button.url && onLink?.(button.url) !== true) {
            Linking.openURL(button.url).catch(() => undefined);
        }
    };
    const parts = { message, ratio, behind, close, press, buttons: message.buttons.filter((b) => b.action !== 'copy' || onCopy) };

    return message.shape === 'banner' ? <Banner {...parts} /> : <Page {...parts} />;
}

type Parts = { message: Message; ratio: number | null; behind: boolean; buttons: MessageButton[]; close: () => void; press: (button: MessageButton) => void };

function useEdges(): { top: number; bottom: number } {
    const { width, height } = useWindowDimensions();

    return Platform.OS === 'ios'
        ? edges({ os: 'ios', width, height, pad: Platform.isPad })
        : edges({ os: Platform.OS, width, height, statusBar: StatusBar.currentHeight, version: Number(Platform.Version) });
}

const SIDES = { left: 'flex-start', center: 'center', right: 'flex-end' } as const;
const STRIPS = 48;

/** The words of a message in its own font; without one, in the phone's. */
const type = (style: MessageStyle, size: number, weight: number) => ({
    fontFamily: style.font ?? undefined,
    fontSize: size,
    fontWeight: heavy(style.font, weight, Platform.OS),
    textAlign: style.align,
});

/** What the message is written on. React Native has no gradient of its own on every version: narrow strips look the same. */
function Paper({ style, behind, radius }: { style: MessageStyle; behind: boolean; radius: number }) {
    return (
        <View style={[StyleSheet.absoluteFill, { borderRadius: radius, overflow: 'hidden', backgroundColor: style.background }]} pointerEvents="none">
            {style.background_to !== null &&
                // Each goes a little under the next one: side by side, a line would be seen between them.
                Array.from({ length: STRIPS }, (_, i) => (
                    <View
                        key={i}
                        style={{
                            position: 'absolute',
                            left: 0,
                            right: 0,
                            top: `${(i * 100) / STRIPS}%`,
                            height: `${200 / STRIPS}%`,
                            backgroundColor: mix(style.background_to!, style.background, i / (STRIPS - 1)),
                        }}
                    />
                ))}
            {behind && (
                <>
                    <Image source={{ uri: style.background_image! }} style={StyleSheet.absoluteFill} resizeMode="cover" accessible={false} />
                    <View style={[StyleSheet.absoluteFill, { backgroundColor: see(style.background, style.veil) }]} />
                </>
            )}
        </View>
    );
}

/** The window in the middle, and the whole screen. */
function Page({ message, ratio, behind, buttons, close, press }: Parts) {
    const { width, height } = useWindowDimensions();
    const { top, bottom } = useEdges();
    const full = message.shape === 'full';
    const { style } = message;
    const wide = full ? width : Math.min(width - 40, 380);
    const picture = ratio === null ? 0 : full ? height / 2 : wide * Math.min(1.1, Math.max(0.4, ratio));

    return (
        <Modal visible transparent={!full} animationType="fade" statusBarTranslucent onRequestClose={close} supportedOrientations={['portrait', 'landscape']}>
            <View style={full ? { flex: 1 } : [styles.dim, { backgroundColor: see(style.overlay, style.overlay_opacity) }]}>
                {!full && <Pressable style={StyleSheet.absoluteFill} onPress={close} accessibilityElementsHidden importantForAccessibility="no" />}
                <View
                    style={full ? { flex: 1 } : [styles.card, { width: wide, maxHeight: height - 96, borderRadius: style.radius }]}
                    accessibilityViewIsModal
                >
                    <Paper style={style} behind={behind} radius={full ? 0 : style.radius} />
                    <ScrollView bounces={false} contentContainerStyle={full && styles.fill}>
                        {ratio !== null && <Image source={{ uri: message.image! }} style={{ width: wide, height: picture }} resizeMode="cover" accessible={false} />}
                        <View
                            style={[
                                { padding: style.padding, alignItems: SIDES[style.align] },
                                full && [styles.middle, { paddingBottom: style.padding + bottom }],
                                ratio === null && { paddingTop: Math.max(44, style.padding) + (full ? top : 0) },
                            ]}
                        >
                            {!!message.title && (
                                <Text style={[type(style, style.title_size, style.weight), { color: style.title }]} accessibilityRole="header">
                                    {message.title}
                                </Text>
                            )}
                            {!!message.body && (
                                <Text style={[type(style, style.body_size, 400), { marginTop: 8, lineHeight: Math.round(style.body_size * 1.4), color: style.text }]}>{message.body}</Text>
                            )}
                            <Code message={message} />
                            {buttons.map((button, i) => (
                                <Button key={button.n} button={button} message={message} main={i === 0} style={{ alignSelf: 'stretch', marginTop: i === 0 ? 18 : 10 }} onPress={() => press(button)} />
                            ))}
                        </View>
                    </ScrollView>
                    {!full && <Edge style={style} />}
                    <View style={[styles.corner, full && { top }]}>
                        <Close label={message.close} color={ratio === null ? style.close : '#FFFFFF'} disc={ratio !== null} onPress={close} />
                    </View>
                </View>
            </View>
        </Modal>
    );
}

/** The bar: around it, the touches are the app's. */
function Banner({ message, ratio, behind, buttons, close, press }: Parts) {
    const top = message.position === 'top';
    const edge = useEdges();
    const { style } = message;
    const first = buttons[0];

    return (
        <View style={[StyleSheet.absoluteFill, { justifyContent: top ? 'flex-start' : 'flex-end' }]} pointerEvents="box-none">
            <Pressable
                style={[
                    styles.banner,
                    { padding: style.padding, paddingRight: 0, borderRadius: style.radius, backgroundColor: style.background },
                    SHADOWS[style.shadow],
                    top ? { marginTop: edge.top + 8 } : { marginBottom: edge.bottom + 64 },
                ]}
                onPress={() => first?.action === 'link' && press(first)}
                accessible={false}
                accessibilityLiveRegion="polite"
            >
                <Paper style={style} behind={behind} radius={style.radius} />
                <Edge style={style} />
                {ratio !== null && <Image source={{ uri: message.image! }} style={styles.thumb} resizeMode="cover" accessible={false} />}
                <View style={{ flex: 1, alignItems: SIDES[style.align] }}>
                    <Text style={[type(style, style.title_size, style.weight), { color: style.title }]} numberOfLines={3}>
                        {message.title}
                    </Text>
                    {!!message.body && (
                        <Text style={[type(style, style.body_size, 400), { marginTop: 2, lineHeight: Math.round(style.body_size * 1.4), color: style.text }]} numberOfLines={4}>
                            {message.body}
                        </Text>
                    )}
                    <Code message={message} small />
                    {buttons.length > 0 && (
                        <View style={styles.row}>
                            {buttons.map((button, i) => (
                                <Button key={button.n} button={button} message={message} main={i === 0} small onPress={() => press(button)} />
                            ))}
                        </View>
                    )}
                </View>
                <Close label={message.close} color={style.close} onPress={close} />
            </Pressable>
        </View>
    );
}

/** The line around it, over the pictures too. */
function Edge({ style }: { style: MessageStyle }) {
    return style.border > 0 ? (
        <View style={[StyleSheet.absoluteFill, { borderRadius: style.radius, borderWidth: style.border, borderColor: style.border_color }]} pointerEvents="none" />
    ) : null;
}

function Code({ message, small = false }: { message: Message; small?: boolean }) {
    const { style } = message;

    return message.code ? (
        <View style={[styles.code, { borderColor: style.code_border }, small && styles.codeSmall]}>
            <Text selectable accessibilityLabel={`Cod de reducere: ${message.code}`} style={[type(style, small ? 13 : 17, 600), { color: style.text }]}>
                {message.code}
            </Text>
        </View>
    ) : null;
}

function Button({ button, message, main, small = false, style, onPress }: { button: MessageButton; message: Message; main: boolean; small?: boolean; style?: object; onPress: () => void }) {
    const { style: look } = message;

    return (
        <Pressable
            accessibilityRole="button"
            onPress={onPress}
            style={({ pressed }) => [
                styles.button,
                small && styles.buttonSmall,
                { borderRadius: look.button_radius, backgroundColor: main ? look.button : (look.second_background ?? undefined) },
                !main && look.second_border !== null && { borderWidth: 1, borderColor: look.second_border },
                pressed && { opacity: 0.75 },
                style,
            ]}
        >
            <Text numberOfLines={2} style={[type(look, small ? 13 : 16, 600), { color: main ? look.button_text : look.second_text, textAlign: 'center' }]}>
                {button.label}
            </Text>
        </Pressable>
    );
}

function Close({ label, color, disc = false, onPress }: { label: string; color: string; disc?: boolean; onPress: () => void }) {
    return (
        <Pressable accessibilityRole="button" accessibilityLabel={label} hitSlop={4} onPress={onPress} style={styles.close}>
            <View style={[styles.disc, disc && { backgroundColor: 'rgba(0,0,0,0.45)' }]}>
                <View style={[styles.arm, { backgroundColor: color, transform: [{ rotate: '45deg' }] }]} />
                <View style={[styles.arm, { backgroundColor: color, transform: [{ rotate: '-45deg' }] }]} />
            </View>
        </Pressable>
    );
}

const SHADOWS = {
    none: {},
    soft: { elevation: 6, shadowColor: '#000000', shadowOpacity: 0.18, shadowRadius: 14, shadowOffset: { width: 0, height: 4 } },
    strong: { elevation: 14, shadowColor: '#000000', shadowOpacity: 0.35, shadowRadius: 24, shadowOffset: { width: 0, height: 10 } },
};

const styles = StyleSheet.create({
    dim: { flex: 1, alignItems: 'center', justifyContent: 'center' },
    card: { overflow: 'hidden' },
    fill: { flexGrow: 1 },
    middle: { flexGrow: 1, justifyContent: 'center' },
    code: { marginTop: 14, paddingHorizontal: 16, paddingVertical: 8, borderWidth: 1, borderStyle: 'dashed', borderRadius: 10 },
    codeSmall: { marginTop: 8, paddingHorizontal: 10, paddingVertical: 4 },
    button: { minHeight: 48, paddingHorizontal: 14, paddingVertical: 6, alignItems: 'center', justifyContent: 'center' },
    buttonSmall: { minHeight: 36 },
    row: { flexDirection: 'row', flexWrap: 'wrap', gap: 8, marginTop: 10 },
    banner: {
        flexDirection: 'row',
        width: '94%',
        maxWidth: 480,
        alignSelf: 'center',
        gap: 12,
    },
    thumb: { width: 52, height: 52, borderRadius: 10 },
    corner: { position: 'absolute', top: 0, right: 0 },
    close: { width: 44, height: 44, marginTop: -2, alignItems: 'center', justifyContent: 'center' },
    disc: { width: 30, height: 30, borderRadius: 15, alignItems: 'center', justifyContent: 'center' },
    arm: { position: 'absolute', width: 15, height: 2, borderRadius: 1 },
});
