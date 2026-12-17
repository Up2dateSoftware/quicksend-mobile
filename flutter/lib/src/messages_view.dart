import 'dart:async';
import 'dart:math';

import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';

import 'messages.dart';
import 'stage.dart';

/// The messages in the app, over everything it shows. Around the app itself:
///
/// ```dart
/// runApp(QuickSendMessages(onLink: (url) => router.go(url.path), child: const MagazinApp()));
/// ```
class QuickSendMessages extends StatefulWidget {
  const QuickSendMessages({required this.onLink, required this.child, super.key});

  /// Where a button leads: a page of the site, or a screen of the app by its own address (magazin://…).
  /// Open the screen for it, or the browser (url_launcher): Flutter can't by itself.
  final void Function(Uri url) onLink;

  final Widget child;

  @override
  State<QuickSendMessages> createState() => _QuickSendMessagesState();
}

class _QuickSendMessagesState extends State<QuickSendMessages>
    with WidgetsBindingObserver, SingleTickerProviderStateMixin {
  static const _imageWait = Duration(seconds: 8);

  late final AnimationController _enter = AnimationController(vsync: this, duration: const Duration(milliseconds: 240));
  Message? _message;
  ImageProvider? _picture;
  ImageProvider? _behind;
  double _ratio = 0;
  bool _copied = false;

  @override
  void initState() {
    super.initState();
    // Before the app's own: the back button closes the message first.
    WidgetsBinding.instance.addObserver(this);
    stage.enter(_prepare);
  }

  @override
  void dispose() {
    stage.enter(null);
    WidgetsBinding.instance.removeObserver(this);
    _enter.dispose();
    super.dispose();
  }

  @override
  Future<bool> didPopRoute() async {
    if (_message == null || _message?.shape == 'banner') return false;
    _close();

    return true;
  }

  /// The pictures first: a message doesn't grow under the customer's finger.
  void _prepare(Message message) => _load(message.image, (picture, ratio) {
        _load(message.style.backgroundImage, (behind, _) => _present(message, picture, behind, ratio));
      });

  void _load(String? image, void Function(ImageProvider? picture, double ratio) ready) {
    if (image == null) return ready(null, 0);
    final provider = NetworkImage(image);
    final stream = provider.resolve(ImageConfiguration.empty);
    late final ImageStreamListener listener;
    var over = false;
    Timer? late;
    void end(ImageProvider? picture, double ratio) {
      if (over) return;
      over = true;
      late?.cancel();
      stream.removeListener(listener);
      ready(picture, ratio);
    }

    listener = ImageStreamListener(
      (info, _) => end(provider, info.image.height / max(1, info.image.width)),
      onError: (_, __) => end(null, 0),
    );
    late = Timer(_imageWait, () => end(null, 0));
    stream.addListener(listener);
  }

  void _present(Message message, ImageProvider? picture, ImageProvider? behind, double ratio) {
    final active = WidgetsBinding.instance.lifecycleState ?? AppLifecycleState.resumed;
    // Nothing to say without its picture, or the app is not in front any more.
    if (!mounted || active != AppLifecycleState.resumed || (picture == null && message.title.isEmpty)) {
      return stage.tell((engine) => engine.dropped());
    }
    setState(() {
      _message = message;
      _picture = picture;
      _behind = behind;
      _ratio = ratio;
      _copied = false;
    });
    _enter.forward(from: 0);
    stage.tell((engine) => engine.shown());
  }

  void _leave() => setState(() => _message = _picture = _behind = null);

  void _close() {
    if (_message == null) return;
    _leave();
    stage.tell((engine) => engine.closed());
  }

  Future<void> _press(MessageButton button) async {
    final message = _message;
    if (message == null || _copied) return;
    if (button.action == 'close') return _close();
    if (button.action == 'copy') {
      setState(() => _copied = true);
      await Clipboard.setData(ClipboardData(text: message.code ?? ''));
      await Future<void>.delayed(const Duration(milliseconds: 900));
      if (!mounted) return;
    }
    _leave();
    stage.tell((engine) => engine.clicked(button.number));
    final url = button.action == 'link' ? Uri.tryParse(button.url ?? '') : null;
    if (url != null) widget.onLink(url);
  }

  @override
  Widget build(BuildContext context) {
    final message = _message;

    // The app keeps its place in the tree, with a message or without one.
    return Directionality(
      textDirection: TextDirection.ltr,
      child: Stack(
        children: [
          // Under a window, the app isn't read by the screen reader.
          ExcludeSemantics(excluding: message != null && message.shape != 'banner', child: widget.child),
          if (message != null)
            Positioned.fill(
              child: MediaQuery.fromView(
                view: View.of(context),
                child: _MessageView(
                  message: message,
                  picture: _picture,
                  behind: _behind,
                  ratio: _ratio,
                  copied: _copied,
                  enter: CurvedAnimation(parent: _enter, curve: Curves.easeOut),
                  onClose: _close,
                  onPress: _press,
                ),
              ),
            ),
        ],
      ),
    );
  }
}

class _MessageView extends StatelessWidget {
  const _MessageView({
    required this.message,
    required this.picture,
    required this.behind,
    required this.ratio,
    required this.copied,
    required this.enter,
    required this.onClose,
    required this.onPress,
  });

  final Message message;
  final ImageProvider? picture;
  final ImageProvider? behind;
  final double ratio;
  final bool copied;
  final Animation<double> enter;
  final VoidCallback onClose;
  final void Function(MessageButton button) onPress;

  bool get _banner => message.shape == 'banner';
  bool get _full => message.shape == 'full';
  MessageStyle get _style => message.style;
  Color get _ink => _color(_style.text, const Color(0xFF111827));
  double get _corners => _full ? 0 : _style.radius;

  Color _color(String? hex, Color fallback) {
    final value =
        hex != null && RegExp(r'^#[0-9a-fA-F]{6}$').hasMatch(hex) ? int.parse(hex.substring(1), radix: 16) : null;

    return value == null ? fallback : Color(0xFF000000 | value);
  }

  Color _see(String hex, double percent) =>
      _color(hex, const Color(0xFF000000)).withAlpha((percent.clamp(0, 100) * 2.55).round());

  FontWeight _weight(double weight) => weight >= 700
      ? FontWeight.w700
      : weight >= 600
          ? FontWeight.w600
          : FontWeight.w400;

  TextAlign get _align => switch (_style.align) {
        'left' => TextAlign.left,
        'right' => TextAlign.right,
        _ => TextAlign.center,
      };

  CrossAxisAlignment get _side => switch (_style.align) {
        'left' => CrossAxisAlignment.start,
        'right' => CrossAxisAlignment.end,
        _ => CrossAxisAlignment.center,
      };

  /// What the message is written on: a colour, or two, or a picture under a veil of the colour.
  BoxDecoration _paper({List<BoxShadow>? shadow}) {
    final top = _color(_style.background, const Color(0xFFFFFFFF));
    final image = behind;

    return BoxDecoration(
      color: top,
      gradient: _style.backgroundTo == null
          ? null
          : LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [top, _color(_style.backgroundTo, top)],
            ),
      image: image == null
          ? null
          : DecorationImage(
              image: image,
              fit: BoxFit.cover,
              colorFilter: ColorFilter.mode(_see(_style.background, _style.veil), BlendMode.srcOver),
            ),
      borderRadius: BorderRadius.circular(_corners),
      boxShadow: shadow,
    );
  }

  /// Over the pictures too, so not a part of the background.
  BoxDecoration get _edge => BoxDecoration(
        borderRadius: BorderRadius.circular(_corners),
        border: _full || _style.border == 0
            ? null
            : Border.all(color: _color(_style.borderColor, _ink), width: _style.border),
      );

  @override
  Widget build(BuildContext context) => DefaultTextStyle(
        style: TextStyle(
          color: _ink,
          fontFamily: _style.font,
          fontSize: _style.bodySize,
          height: 1.35,
          decoration: TextDecoration.none,
        ),
        child: _banner ? _bar(context) : _page(context),
      );

  // The window in the middle, and the whole screen

  Widget _page(BuildContext context) {
    final media = MediaQuery.of(context);
    final size = media.size;
    final wide = _full ? size.width : min(size.width - 40, 380.0);
    final shown = picture;
    final words = Padding(
      padding: EdgeInsets.fromLTRB(
        _style.padding,
        shown == null ? max(44, _style.padding) : _style.padding,
        _style.padding,
        _style.padding + (_full ? media.padding.bottom : 0),
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        mainAxisAlignment: MainAxisAlignment.center,
        crossAxisAlignment: _side,
        children: [
          if (message.title.isNotEmpty)
            Semantics(
              header: true,
              child: Text(
                message.title,
                textAlign: _align,
                style: _title,
              ),
            ),
          if (message.body.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: Text(message.body, textAlign: _align),
            ),
          if (message.code case final String code) Padding(padding: const EdgeInsets.only(top: 14), child: _code(code)),
          for (final (i, button) in message.buttons.indexed)
            Padding(
              padding: EdgeInsets.only(top: i == 0 ? 18 : 10),
              child: SizedBox(width: double.infinity, child: _button(button, main: i == 0)),
            ),
        ],
      ),
    );
    final page = Stack(
      children: [
        LayoutBuilder(
          builder: (context, box) {
            final tall = shown == null ? 0.0 : (_full ? size.height / 2 : wide * ratio.clamp(0.4, 1.1));
            final column = Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (shown != null)
                  Image(image: shown, width: wide, height: tall, fit: BoxFit.cover, excludeFromSemantics: true),
                // Over the whole screen, the words stay in the middle of what is left of it.
                ConstrainedBox(
                  constraints: BoxConstraints(minHeight: _full ? max(0, size.height - tall) : 0),
                  child: Center(heightFactor: 1, child: SizedBox(width: wide, child: words)),
                ),
              ],
            );

            return SingleChildScrollView(physics: const ClampingScrollPhysics(), child: column);
          },
        ),
        Positioned(
          top: _full ? media.padding.top : 0,
          right: 0,
          child: _close(onPicture: shown != null),
        ),
      ],
    );
    final semantics = Semantics(scopesRoute: true, explicitChildNodes: true, child: page);
    if (_full) {
      return FadeTransition(
          opacity: enter, child: DecoratedBox(decoration: _paper(), child: SizedBox.expand(child: semantics)));
    }

    return FadeTransition(
      opacity: enter,
      child: Stack(
        children: [
          Positioned.fill(
            child: GestureDetector(
              behavior: HitTestBehavior.opaque,
              excludeFromSemantics: true,
              onTap: onClose,
              child: ColoredBox(color: _see(_style.overlay, _style.overlayOpacity)),
            ),
          ),
          SafeArea(
            minimum: const EdgeInsets.all(16),
            child: Center(
              child: ScaleTransition(
                scale: Tween<double>(begin: 0.96, end: 1).animate(enter),
                child: SizedBox(
                  width: wide,
                  child: GestureDetector(
                    onTap: () {}, // inside, a touch doesn't close it
                    child: DecoratedBox(
                      position: DecorationPosition.foreground,
                      decoration: _edge,
                      child: ClipRRect(
                        borderRadius: BorderRadius.circular(_corners),
                        child: DecoratedBox(decoration: _paper(), child: semantics),
                      ),
                    ),
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }

  // The bar: around it, the touches are the app's

  Widget _bar(BuildContext context) {
    final top = message.position == 'top';
    final first = message.buttons.firstOrNull;
    final shown = picture;

    return SafeArea(
      minimum: const EdgeInsets.all(8),
      child: Align(
        alignment: top ? Alignment.topCenter : Alignment.bottomCenter,
        child: Padding(
          padding: EdgeInsets.fromLTRB(4, top ? 8 : 0, 4, top ? 0 : 64),
          child: SlideTransition(
            position: Tween<Offset>(begin: Offset(0, top ? -1 : 1), end: Offset.zero).animate(enter),
            child: GestureDetector(
              onTap: () => first?.action == 'link' ? onPress(first!) : null,
              onVerticalDragEnd: (drag) {
                final speed = drag.primaryVelocity ?? 0;
                if (top ? speed < -200 : speed > 200) onClose();
              },
              child: Container(
                constraints: const BoxConstraints(maxWidth: 480),
                padding: EdgeInsets.fromLTRB(_style.padding, _style.padding, 0, _style.padding),
                decoration: _paper(
                  shadow: switch (_style.shadow) {
                    'none' => null,
                    'strong' => const [BoxShadow(color: Color(0x59000000), blurRadius: 30, offset: Offset(0, 10))],
                    _ => const [BoxShadow(color: Color(0x2E000000), blurRadius: 18, offset: Offset(0, 4))],
                  },
                ),
                foregroundDecoration: _edge,
                child: Semantics(
                  liveRegion: true,
                  explicitChildNodes: true,
                  child: Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      if (shown != null)
                        Padding(
                          padding: const EdgeInsets.only(right: 12),
                          child: ClipRRect(
                            borderRadius: BorderRadius.circular(10),
                            child: Image(
                                image: shown, width: 52, height: 52, fit: BoxFit.cover, excludeFromSemantics: true),
                          ),
                        ),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: _side,
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              message.title,
                              maxLines: 3,
                              overflow: TextOverflow.ellipsis,
                              textAlign: _align,
                              style: _title,
                            ),
                            if (message.body.isNotEmpty)
                              Text(
                                message.body,
                                maxLines: 4,
                                overflow: TextOverflow.ellipsis,
                                textAlign: _align,
                              ),
                            if (message.code case final String code)
                              Padding(padding: const EdgeInsets.only(top: 8), child: _code(code)),
                            if (message.buttons.isNotEmpty)
                              Padding(
                                padding: const EdgeInsets.only(top: 10),
                                child: Wrap(
                                  spacing: 8,
                                  runSpacing: 8,
                                  children: [
                                    for (final (i, button) in message.buttons.indexed) _button(button, main: i == 0),
                                  ],
                                ),
                              ),
                          ],
                        ),
                      ),
                      Transform.translate(
                          offset: Offset(0, -min(12.0, _style.padding)), child: _close(onPicture: false)),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }

  // The parts

  TextStyle get _title => TextStyle(
        color: _color(_style.title, _ink),
        fontSize: _style.titleSize,
        fontWeight: _weight(_style.weight),
        height: 1.25,
      );

  Widget _code(String code) => CustomPaint(
        painter: _Dashed(_color(_style.codeBorder, _ink)),
        child: Padding(
          padding: EdgeInsets.symmetric(horizontal: _banner ? 10 : 16, vertical: _banner ? 4 : 8),
          child: Text(
            code,
            semanticsLabel: 'Cod de reducere: $code',
            style: TextStyle(fontSize: _banner ? 13 : 17, fontWeight: FontWeight.w600),
          ),
        ),
      );

  Widget _button(MessageButton button, {required bool main}) => Semantics(
        button: true,
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: () => onPress(button),
          child: Container(
            constraints: BoxConstraints(minHeight: _banner ? 36 : 48),
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
            decoration: BoxDecoration(
              color: main
                  ? _color(_style.button, const Color(0xFF111827))
                  : _style.secondBackground == null
                      ? null
                      : _color(_style.secondBackground, const Color(0x00000000)),
              border: main || _style.secondBorder == null ? null : Border.all(color: _color(_style.secondBorder, _ink)),
              borderRadius: BorderRadius.circular(_style.buttonRadius),
            ),
            child: Center(
              widthFactor: 1,
              heightFactor: 1,
              child: Text(
                copied && button.action == 'copy' ? message.words.copied : button.label,
                maxLines: 2,
                textAlign: TextAlign.center,
                style: TextStyle(
                  color: main ? _color(_style.buttonText, const Color(0xFFFFFFFF)) : _color(_style.secondText, _ink),
                  fontSize: _banner ? 13 : 16,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ),
          ),
        ),
      );

  Widget _close({required bool onPicture}) => Semantics(
        button: true,
        label: message.words.close,
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: onClose,
          child: SizedBox.square(
            dimension: 46,
            child: CustomPaint(
              painter: _Cross(onPicture ? const Color(0xFFFFFFFF) : _color(_style.close, _ink),
                  disc: onPicture, arm: _banner ? 5 : 6),
            ),
          ),
        ),
      );
}

class _Dashed extends CustomPainter {
  const _Dashed(this.color);

  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    final line = Paint()
      ..color = color
      ..style = PaintingStyle.stroke;
    final edge = Path()
      ..addRRect(RRect.fromRectAndRadius((Offset.zero & size).deflate(0.5), const Radius.circular(10)));
    for (final part in edge.computeMetrics()) {
      for (var at = 0.0; at < part.length; at += 9) {
        canvas.drawPath(part.extractPath(at, min(at + 5, part.length)), line);
      }
    }
  }

  @override
  bool shouldRepaint(_Dashed old) => old.color != color;
}

class _Cross extends CustomPainter {
  const _Cross(this.color, {required this.disc, required this.arm});

  final Color color;
  final bool disc;
  final double arm;

  @override
  void paint(Canvas canvas, Size size) {
    final center = size.center(Offset.zero);
    if (disc) canvas.drawCircle(center, 15, Paint()..color = const Color(0x73000000));
    final line = Paint()
      ..color = color
      ..strokeWidth = 2
      ..strokeCap = StrokeCap.round;
    canvas
      ..drawLine(center - Offset(arm, arm), center + Offset(arm, arm), line)
      ..drawLine(center - Offset(arm, -arm), center + Offset(arm, -arm), line);
  }

  @override
  bool shouldRepaint(_Cross old) => old.color != color || old.disc != disc;
}
