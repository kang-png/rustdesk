import 'package:flutter/services.dart';
import 'package:flutter_hbb/mobile/widgets/android_game_input.dart';
import 'package:flutter_hbb/models/input_model.dart';
import 'package:flutter_test/flutter_test.dart';

class _Mouse extends Fake implements InputModel {
  @override
  bool keyboardInputAllowed = true;
  @override
  bool keyboardPerm = true;
  @override
  bool isViewOnly = false;
  @override
  bool isRelativeMouseModeSupported = true;
  final events = <String>[];

  @override
  Future<void> sendMobileRelativeMouseMove(double dx, double dy,
      {bool captured = false}) async {
    events.add('move $dx $dy $captured');
  }

  @override
  Future<void> sendMouse(String type, MouseButtons button) async {
    events.add('$type ${button.name}');
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = AndroidGameInput.channel;
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  test('a host cursor change is forwarded even when focus is unchanged', () async {
    final calls = <Map>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'session') calls.add(call.arguments as Map);
      return null;
    });
    final controller = AndroidGameInput(_Mouse(), () => true, (_) {})..ready = true;
    try {
      controller.sync();
      controller.sync(game: true);
      controller.sync(game: true);
      controller.sync();
      await Future<void>.delayed(Duration.zero);
      expect(calls.map((call) => call['game']), [false, true, false]);
      expect(calls.every((call) => call['active'] == true), isTrue);
    } finally {
      controller.dispose();
      messenger.setMockMethodCallHandler(channel, null);
    }
  });

  test('native capture follows session focus and releases held mouse buttons',
      () async {
    var focused = true;
    final mouse = _Mouse();
    final sessions = <bool>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'session') sessions.add(call.arguments['active']);
      return null;
    });
    final controller = AndroidGameInput(mouse, () => focused, (_) {});
    Future<void> event(String method, dynamic value) async {
      await messenger.handlePlatformMessage(channel.name,
          channel.codec.encodeMethodCall(MethodCall(method, value)), (_) {});
    }

    try {
      controller.sync();
      await event('move', [12.0, -8.0]);
      expect(mouse.events, isEmpty);
      controller.ready = true;
      controller.sync();
      controller.sync();
      await event('move', [12.0, -8.0]);
      await event('buttons', 3);
      focused = false;
      controller.sync();
      await event('move', [1.0, 1.0]);
      await event('buttons', 0);
      expect(mouse.events, [
        'move 12.0 -8.0 true',
        'down left',
        'down right',
        'up left',
        'up right'
      ]);
      expect(sessions, [false, true, false]);
    } finally {
      controller.dispose();
      messenger.setMockMethodCallHandler(channel, null);
    }
  });
}
