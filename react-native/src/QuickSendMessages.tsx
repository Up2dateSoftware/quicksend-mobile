import { useEffect, useState } from 'react';
import { AppState, Image, Linking, Modal, Platform, Pressable, ScrollView, StatusBar, StyleSheet, Text, View, useWindowDimensions } from 'react-native';
import { edges } from './edges.ts';
import { stage } from './stage.ts';
import type { Message, MessageButton } from './messages.ts';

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
    const [shown, setShown] = useState<{ message: Message; ratio: number | null } | null>(null);

    useEffect(() => {
        // The picture first: a message doesn't grow under the customer's finger.
        const off = stage.enter((message) => {
            const ready = (ratio: number | null) => {
                if (AppState.currentState !== 'active' || (ratio === null && !message.title)) {
                    return stage.tell((engine) => engine.dropped());
                }
                setShown({ message, ratio });
                stage.tell((engine) => engine.shown());
            };
            if (message.image) {
                Image.getSize(message.image, (width, height) => ready(height / Math.max(1, width)), () => ready(null));
            } else {
                ready(null);
            }
        });

        return off;
    }, []);

    if (!shown) {
        return null;
    }
    const { message, ratio } = shown;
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
    const parts = { message, ratio, close, press, buttons: message.buttons.filter((b) => b.action !== 'copy' || onCopy) };

    return message.shape === 'banner' ? <Banner {...parts} /> : <Page {...parts} />;
}

type Parts = { message: Message; ratio: number | null; buttons: MessageButton[]; close: () => void; press: (button: MessageButton) => void };

function useEdges(): { top: number; bottom: number } {
    const { width, height } = useWindowDimensions();

    return Platform.OS === 'ios'
        ? edges({ os: 'ios', width, height, pad: Platform.isPad })
        : edges({ os: Platform.OS, width, height, statusBar: StatusBar.currentHeight, version: Number(Platform.Version) });
}

/** The window in the middle, and the whole screen. */
function Page({ message, ratio, buttons, close, press }: Parts) {
    const { width, height } = useWindowDimensions();
    const { top, bottom } = useEdges();
    const full = message.shape === 'full';
    const { background, text } = message.colors;
    const wide = full ? width : Math.min(width - 40, 380);
    const picture = ratio === null ? 0 : full ? height / 2 : wide * Math.min(1.1, Math.max(0.4, ratio));

    return (
        <Modal visible transparent={!full} animationType="fade" statusBarTranslucent onRequestClose={close} supportedOrientations={['portrait', 'landscape']}>
            <View style={full ? { flex: 1, backgroundColor: background } : styles.dim}>
                {!full && <Pressable style={StyleSheet.absoluteFill} onPress={close} accessibilityElementsHidden importantForAccessibility="no" />}
                <View style={full ? { flex: 1 } : [styles.card, { width: wide, maxHeight: height - 96, backgroundColor: background }]} accessibilityViewIsModal>
                    <ScrollView bounces={false} contentContainerStyle={full && styles.fill}>
                        {ratio !== null && <Image source={{ uri: message.image! }} style={{ width: wide, height: picture }} resizeMode="cover" accessible={false} />}
                        <View style={[styles.words, full && [styles.middle, { paddingBottom: 22 + bottom }], ratio === null && (full ? { paddingTop: top + 44 } : styles.under)]}>
                            {!!message.title && (
                                <Text style={[styles.title, { color: text }]} accessibilityRole="header">
                                    {message.title}
                                </Text>
                            )}
                            {!!message.body && <Text style={[styles.body, { color: text }]}>{message.body}</Text>}
                            <Code message={message} />
                            {buttons.map((button, i) => (
                                <Button key={button.n} button={button} message={message} main={i === 0} style={{ alignSelf: 'stretch', marginTop: i === 0 ? 18 : 10 }} onPress={() => press(button)} />
                            ))}
                        </View>
                    </ScrollView>
                    <View style={[styles.corner, full && { top }]}>
                        <Close color={ratio === null ? text : '#FFFFFF'} disc={ratio !== null} onPress={close} />
                    </View>
                </View>
            </View>
        </Modal>
    );
}

/** The bar: around it, the touches are the app's. */
function Banner({ message, ratio, buttons, close, press }: Parts) {
    const top = message.position === 'top';
    const edge = useEdges();
    const first = buttons[0];

    return (
        <View style={[StyleSheet.absoluteFill, { justifyContent: top ? 'flex-start' : 'flex-end' }]} pointerEvents="box-none">
            <Pressable
                style={[styles.banner, { backgroundColor: message.colors.background }, top ? { marginTop: edge.top + 8 } : { marginBottom: edge.bottom + 64 }]}
                onPress={() => first?.action === 'link' && press(first)}
                accessible={false}
                accessibilityLiveRegion="polite"
            >
                {ratio !== null && <Image source={{ uri: message.image! }} style={styles.thumb} resizeMode="cover" accessible={false} />}
                <View style={{ flex: 1 }}>
                    <Text style={[styles.bannerTitle, { color: message.colors.text }]} numberOfLines={3}>
                        {message.title}
                    </Text>
                    {!!message.body && (
                        <Text style={[styles.bannerBody, { color: message.colors.text }]} numberOfLines={4}>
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
                <Close color={message.colors.text} onPress={close} />
            </Pressable>
        </View>
    );
}

function Code({ message, small = false }: { message: Message; small?: boolean }) {
    return message.code ? (
        <View style={[styles.code, { borderColor: `${message.colors.text}66` }, small && styles.codeSmall]}>
            <Text selectable accessibilityLabel={`Cod de reducere: ${message.code}`} style={{ color: message.colors.text, fontWeight: '600', fontSize: small ? 13 : 17 }}>
                {message.code}
            </Text>
        </View>
    ) : null;
}

function Button({ button, message, main, small = false, style, onPress }: { button: MessageButton; message: Message; main: boolean; small?: boolean; style?: object; onPress: () => void }) {
    const { colors } = message;

    return (
        <Pressable
            accessibilityRole="button"
            onPress={onPress}
            style={({ pressed }) => [
                styles.button,
                small && styles.buttonSmall,
                main ? { backgroundColor: colors.button } : { borderWidth: 1, borderColor: `${colors.text}33` },
                pressed && { opacity: 0.75 },
                style,
            ]}
        >
            <Text numberOfLines={2} style={{ color: main ? colors.button_text : colors.text, fontWeight: '600', fontSize: small ? 13 : 16, textAlign: 'center' }}>
                {button.label}
            </Text>
        </Pressable>
    );
}

function Close({ color, disc = false, onPress }: { color: string; disc?: boolean; onPress: () => void }) {
    return (
        <Pressable accessibilityRole="button" accessibilityLabel="Închide" hitSlop={4} onPress={onPress} style={styles.close}>
            <View style={[styles.disc, disc && { backgroundColor: 'rgba(0,0,0,0.45)' }]}>
                <View style={[styles.arm, { backgroundColor: color, transform: [{ rotate: '45deg' }] }]} />
                <View style={[styles.arm, { backgroundColor: color, transform: [{ rotate: '-45deg' }] }]} />
            </View>
        </Pressable>
    );
}

const styles = StyleSheet.create({
    dim: { flex: 1, alignItems: 'center', justifyContent: 'center', backgroundColor: 'rgba(0,0,0,0.45)' },
    card: { borderRadius: 20, overflow: 'hidden' },
    fill: { flexGrow: 1 },
    words: { padding: 22, paddingTop: 18, alignItems: 'center' },
    middle: { flexGrow: 1, justifyContent: 'center' },
    under: { paddingTop: 44 },
    title: { fontSize: 20, fontWeight: '600', textAlign: 'center' },
    body: { marginTop: 8, fontSize: 16, lineHeight: 22, textAlign: 'center' },
    code: { marginTop: 14, paddingHorizontal: 16, paddingVertical: 8, borderWidth: 1, borderStyle: 'dashed', borderRadius: 10 },
    codeSmall: { marginTop: 8, paddingHorizontal: 10, paddingVertical: 4, alignSelf: 'flex-start' },
    button: { minHeight: 48, paddingHorizontal: 14, paddingVertical: 6, borderRadius: 12, alignItems: 'center', justifyContent: 'center' },
    buttonSmall: { minHeight: 36, borderRadius: 9 },
    row: { flexDirection: 'row', flexWrap: 'wrap', gap: 8, marginTop: 10 },
    banner: {
        flexDirection: 'row',
        width: '94%',
        maxWidth: 480,
        alignSelf: 'center',
        padding: 14,
        paddingRight: 0,
        gap: 12,
        borderRadius: 16,
        elevation: 6,
        shadowColor: '#000000',
        shadowOpacity: 0.18,
        shadowRadius: 14,
        shadowOffset: { width: 0, height: 4 },
    },
    bannerTitle: { fontSize: 15, fontWeight: '600' },
    bannerBody: { marginTop: 2, fontSize: 13, lineHeight: 18 },
    thumb: { width: 52, height: 52, borderRadius: 10 },
    corner: { position: 'absolute', top: 0, right: 0 },
    close: { width: 44, height: 44, marginTop: -2, alignItems: 'center', justifyContent: 'center' },
    disc: { width: 30, height: 30, borderRadius: 15, alignItems: 'center', justifyContent: 'center' },
    arm: { position: 'absolute', width: 15, height: 2, borderRadius: 1 },
});
