import 'package:flutter/widgets.dart';
import 'package:quicksend/quicksend.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  QuickSend.start(key: 'CHEIA_DE_TRACKING', appId: 'ro.magazin.app', version: '1.0.0', test: true);
  QuickSend.screen('Produs', {'product_id': '755'});
  runApp(
    Center(
      child: GestureDetector(
        onTap: () => QuickSend.track('add_to_cart', {'product_id': '755', 'price': 49.9, 'quantity': 1}),
        child: const Text('Adaugă în coș', textDirection: TextDirection.ltr),
      ),
    ),
  );
}
