import 'client.dart';
import 'engine.dart';
import 'messages.dart';

/// Between the engine and the QuickSendMessages widget: whichever comes first waits for the other.
/// Without the widget there is nowhere to show a message, so none is asked for.
class Stage {
  Client? _client;
  void Function(Message message)? _show;
  bool _front = true;

  /// The engine asks for a message to be shown.
  void present(Message message) {
    final show = _show;
    show == null ? tell((engine) => engine.dropped()) : show(message);
  }

  void open(Client client) {
    _client = client;
    _look();
  }

  /// The widget is on the screen, or with null it left it.
  void enter(void Function(Message message)? show) {
    _show = show;
    _look();
  }

  /// The app came to the front, or left it.
  void move({required bool front}) {
    _front = front;
    _look();
  }

  void tell(void Function(Engine engine) work) => _client?.run(work);

  void _look() {
    final there = _front && _show != null;
    tell((engine) => there ? engine.foreground() : engine.background());
  }
}

final stage = Stage();
