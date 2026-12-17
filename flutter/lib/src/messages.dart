/// A button of a message; [number] is from 1, as the server counts them, [action] is link, copy or close.
class MessageButton {
  const MessageButton(this.number, this.label, this.action, this.url);

  final int number;
  final String label;
  final String action;
  final String? url;
}

/// How a message looks, worked out by the server: colours as #RRGGBB, sizes in logical pixels.
class MessageStyle {
  MessageStyle(Object? json, {bool banner = false}) : this._(json is Map ? json : const {}, banner);

  MessageStyle._(Map<dynamic, dynamic> json, bool banner)
      : background = _text(json, 'background', '#FFFFFF'),
        backgroundTo = _optional(json, 'background_to'),
        backgroundImage = _optional(json, 'background_image'),
        veil = _number(json, 'veil', 0),
        title = _text(json, 'title', '#111827'),
        text = _text(json, 'text', '#111827'),
        font = _optional(json, 'font'),
        titleSize = _number(json, 'title_size', banner ? 15 : 20),
        bodySize = _number(json, 'body_size', banner ? 13 : 16),
        weight = _number(json, 'weight', 600),
        align = _text(json, 'align', banner ? 'left' : 'center'),
        radius = _number(json, 'radius', banner ? 16 : 20),
        border = _number(json, 'border', 0),
        borderColor = _text(json, 'border_color', '#CFD1D4'),
        shadow = _text(json, 'shadow', 'soft'),
        padding = _number(json, 'padding', banner ? 14 : 22),
        overlay = _text(json, 'overlay', '#000000'),
        overlayOpacity = _number(json, 'overlay_opacity', 45),
        close = _text(json, 'close', '#111827'),
        codeBorder = _text(json, 'code_border', '#94979E'),
        button = _text(json, 'button', '#111827'),
        buttonText = _text(json, 'button_text', '#FFFFFF'),
        buttonRadius = _number(json, 'button_radius', banner ? 9 : 12),
        secondBackground = _optional(json, 'second_background'),
        secondText = _text(json, 'second_text', '#111827'),
        // Left out, it has an outline; said to be null, it has none.
        secondBorder = json.containsKey('second_border') ? _optional(json, 'second_border') : '#CFD1D4';

  final String background;

  /// At the bottom, when it goes from one colour to another.
  final String? backgroundTo;
  final String? backgroundImage;

  /// How much of [background] is over the picture, in percent.
  final double veil;
  final String title;
  final String text;

  /// A family of the phone or of the app; null: the phone's own.
  final String? font;
  final double titleSize;
  final double bodySize;
  final double weight;

  /// left, center or right.
  final String align;
  final double radius;
  final double border;
  final String borderColor;

  /// Of a banner: none, soft or strong.
  final String shadow;
  final double padding;
  final String overlay;
  final double overlayOpacity;
  final String close;
  final String codeBorder;
  final String button;
  final String buttonText;

  /// 999: round.
  final double buttonRadius;
  final String? secondBackground;
  final String secondText;
  final String? secondBorder;

  static String? _optional(Map<dynamic, dynamic> json, String key) {
    final value = json[key];

    return value is String && value.isNotEmpty ? value : null;
  }

  static String _text(Map<dynamic, dynamic> json, String key, String otherwise) => _optional(json, key) ?? otherwise;

  static double _number(Map<dynamic, dynamic> json, String key, double otherwise) {
    final value = json[key];

    return value is num ? (value < 0 ? 0 : value.toDouble()) : otherwise;
  }
}

/// The few words of ours around a message, in the shop's language; in Romanian from a server that doesn't say them.
class MessageWords {
  MessageWords(Object? json)
      : close = _said(json, 'close', 'Închide'),
        copied = _said(json, 'copied', 'Copiat');

  /// The cross, for who hears the screen.
  final String close;

  /// On the button, once the code is copied.
  final String copied;

  static String _said(Object? json, String key, String otherwise) {
    final value = json is Map ? json[key] : null;

    return value is String && value.isNotEmpty ? value : otherwise;
  }
}

/// A message of the customer's, shown over the app: what it says and when.
class Message {
  Message._({
    required this.id,
    required this.shape,
    required this.position,
    required this.title,
    required this.body,
    required this.image,
    required this.code,
    required this.buttons,
    required this.style,
    required this.words,
    required this.on,
    required this.value,
    required this.delay,
    required this.left,
    required this.every,
    required this.next,
  });

  static Message? read(Object? value, int now) {
    if (value is! Map<String, dynamic>) return null;
    final id = value['id'];
    final shape = value['shape'];
    if (id is! int || !const ['modal', 'banner', 'full'].contains(shape)) return null;
    String? text(String key) => value[key] is String && (value[key] as String).isNotEmpty ? value[key] as String : null;
    int seconds(String key) => value[key] is num ? ((value[key] as num) * 1000).toInt() : 0;
    final buttons = value['buttons'];

    return Message._(
      id: id,
      shape: shape as String,
      position: text('position') ?? 'bottom',
      title: text('title') ?? '',
      body: text('body') ?? '',
      image: text('image'),
      code: text('code'),
      buttons: [
        for (final b in buttons is List ? buttons : const <Object?>[])
          if (b is Map && b['label'] is String && b['action'] is String)
            MessageButton(
              b['n'] is int ? b['n'] as int : 1,
              b['label'] as String,
              b['action'] as String,
              b['url'] is String ? b['url'] as String : null,
            ),
      ],
      style: MessageStyle(value['style'], banner: shape == 'banner'),
      words: MessageWords(value['words']),
      on: text('on') ?? 'open',
      value: Messages.same(text('value')),
      delay: seconds('delay'),
      left: value['left'] is int ? value['left'] as int : null,
      every: seconds('every'),
      next: now + seconds('wait'),
    );
  }

  final int id;

  /// modal, banner or full.
  final String shape;

  /// Of a banner: top or bottom.
  final String position;
  final String title;
  final String body;
  final String? image;
  final String? code;
  final List<MessageButton> buttons;

  final MessageStyle style;
  final MessageWords words;

  final String on; // open, screen or event
  final String value;
  final int delay;
  int? left; // how many times it may still show; null: until a click
  final int every;
  int next; // not before
}

/// Which message shows and when: one at a time, at its moment, as often as it may. It knows nothing of
/// the network or of the screen; the engine asks the server and tells it what happened to each.
class Messages {
  Messages(this._show);

  static const _maxMoments = 20;

  final void Function(Message message) _show;
  List<Message> _list = [];
  bool _loaded = false;

  /// What happened before the server answered, in order.
  List<(String, String)> _moments = [];
  (Message, int)? _planned;
  Message? _showing;
  bool held = false;

  Message? get showing => _showing;

  static String same(String? name) => (name ?? '').trim().toLowerCase();

  /// Someone else, or an opening that has to wait for what the server says now.
  void unload({required bool keepMoments}) {
    _loaded = false;
    _list = [];
    _planned = null;
    if (!keepMoments) _moments = [];
  }

  void load(List<Message> messages, int now) {
    _list = messages;
    _loaded = true;
    // A message planned before may be over, or someone else's.
    if (!messages.any((m) => m.id == _planned?.$1.id)) _planned = null;
    final before = _moments;
    _moments = [];
    for (final (on, value) in before) {
      if (_planned == null && _showing == null) happened(on, value, now);
    }
  }

  void happened(String on, String name, int now) {
    final value = same(name);
    // Gone from its screen before its time.
    final waiting = _planned?.$1;
    if (on == 'screen' && waiting != null && waiting.on == 'screen' && waiting.value != value) _planned = null;
    if (!_loaded) {
      _moments.add((on, value));
      if (_moments.length > _maxMoments) _moments.removeAt(0);

      return;
    }
    if (_planned != null || _showing != null) return;
    for (final m in _list) {
      if (m.on == on && (on == 'open' || m.value == value) && (m.left ?? 1) > 0 && now >= m.next) {
        _planned = (m, now + m.delay);

        return tick(now);
      }
    }
  }

  void tick(int now) {
    final planned = _planned;
    if (planned == null || held || _showing != null || now < planned.$2) return;
    _planned = null;
    _showing = planned.$1;
    _show(planned.$1);
  }

  /// It is on the screen.
  void shown(int now) {
    for (final m in _list) {
      if (m.id != _showing?.id) continue;
      final left = m.left;
      m.left = left == null ? null : left - 1;
      m.next = now + m.every;
    }
  }

  void gone({required bool clicked}) {
    final id = _showing?.id;
    if (clicked) _list = _list.where((m) => m.id != id).toList();
    _showing = null;
  }

  void background() => _planned = null;

  int? get wake => held || _showing != null ? null : _planned?.$2;
}
