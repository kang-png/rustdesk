import 'dart:convert';

import 'package:flutter/services.dart';

import '../../consts.dart';
import '../../models/input_model.dart';
import '../../models/platform_model.dart';

class AndroidGameInput {
  static const channel = MethodChannel('rustdesk/game-input');
  final InputModel input;
  final bool Function() focused;
  final void Function(bool) captureChanged;
  bool ready = false;
  int _buttons = 0;
  bool? _lastActive;
  bool? _lastMouse;
  bool? _lastGame;
  final _pressed = <int, String>{};

  AndroidGameInput(this.input, this.focused, this.captureChanged) {
    channel.setMethodCallHandler(_event);
  }

  bool get active =>
      ready &&
      focused() &&
      input.keyboardInputAllowed &&
      input.keyboardPerm &&
      !input.isViewOnly;

  void sync({bool game = false}) {
    final enable = active;
    final mouse = ready && input.isRelativeMouseModeSupported;
    if (_lastActive == enable && _lastMouse == mouse && _lastGame == game) return;
    _lastActive = enable;
    _lastMouse = mouse;
    _lastGame = game;
    channel.invokeMethod<void>('session', {'active': enable, 'mouse': mouse, 'game': game});
  }

  Future<void> _event(MethodCall call) async {
    switch (call.method) {
      case 'captured':
        captureChanged(call.arguments == true);
        break;
      case 'move':
        if (!active) return;
        final xy = call.arguments as List;
        await input.sendMobileRelativeMouseMove(xy[0], xy[1], captured: true);
        break;
      case 'buttons':
        final next = call.arguments as int;
        final changed = _buttons ^ next;
        _buttons = next;
        for (final button in MouseButtons.values) {
          final bit = 1 << button.index;
          final down = (next & bit) != 0;
          if ((changed & bit) != 0 && (!down || active)) {
            await input.sendMouse(down ? 'down' : 'up', button);
          }
        }
        break;
      case 'wheel':
        if (!active) return;
        final axes = call.arguments as List;
        await bind.sessionSendMouse(
            sessionId: input.sessionId,
            msg: jsonEncode(input.modify({
              'type': 'wheel',
              'x': (-axes[0]).round().toString(),
              'y': axes[1].round().toString()
            })));
        break;
      case 'key':
        final args = call.arguments as List;
        final int code = args[0];
        final bool down = args[2];
        String? key;
        if (down) {
          if (!active) return;
          final data = RawKeyEventDataAndroid(keyCode: code, scanCode: args[1]);
          key = physicalKeyMap[data.physicalKey.usbHidUsage] ??
              logicalKeyMap[data.logicalKey.keyId];
          // Some Android keyboards omit scan codes on modifier events.
          key ??= const {
            117: 'Meta',
            118: 'RWin',
            57: 'VK_MENU',
            58: 'RAlt',
            61: 'VK_TAB'
          }[code];
          if (key == null && code >= 29 && code <= 54) {
            key = 'VK_${String.fromCharCode(65 + code - 29)}';
          }
          if (key != null) _pressed[code] = key;
        } else {
          key = _pressed.remove(code);
        }
        if (key != null) _sendKey(key, down);
        break;
    }
  }

  void _sendKey(String key, bool down) {
    bind.sessionInputKey(
        sessionId: input.sessionId,
        name: key,
        down: down,
        press: false,
        alt: input.alt || _pressed.containsKey(57) || _pressed.containsKey(58),
        ctrl: input.ctrl,
        shift: input.shift,
        command: input.command ||
            _pressed.containsKey(117) ||
            _pressed.containsKey(118));
  }

  void dispose() {
    ready = false;
    sync();
    for (final code in _pressed.keys.toList().reversed) {
      _sendKey(_pressed.remove(code)!, false);
    }
    for (final button in MouseButtons.values) {
      if ((_buttons & (1 << button.index)) != 0) input.sendMouse('up', button);
    }
    channel.setMethodCallHandler(null);
  }
}
