import 'package:flutter/material.dart';
import 'package:flutter_overlay_window/flutter_overlay_window.dart';

import '../../services/doom_service.dart';
import '../../services/screen_automation_service.dart';
import '../../services/settings_service.dart';
import '../../services/task_executor.dart';
import '../../services/voice_service.dart';
import '../../theme/app_theme.dart';
import '../../widgets/chat_bubble.dart';
import '../../widgets/doom_hud_widget.dart';
import '../settings/settings_screen.dart';

/// DOOM Command Center — unified JARVIS-style home.
class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  final _executor = TaskExecutor.instance;
  final _automation = ScreenAutomationService.instance;
  final _voice = VoiceService.instance;
  final _doom = DoomService.instance;
  final _inputController = TextEditingController();
  final _scrollController = ScrollController();
  final _inputFocus = FocusNode();

  bool _serviceEnabled = false;
  bool _overlayActive = false;
  bool _listening = false;
  bool _showHistory = false;

  bool get _busy => _executor.isBusy || _executor.isChatBusy || _doom.phase == DoomPhase.executing || _doom.phase == DoomPhase.thinking;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _executor.addListener(_onUpdate);
    _doom.addListener(_onUpdate);
    _voice.listeningNotifier.addListener(_onVoiceListeningChanged);

    // Wake word should surface the app in DOOM mode.
    DoomService.instance.onWakeWordTriggered = () {
      if (mounted) setState(() {});
    };

    DoomService.instance.onEnterDoomMode();
    if (SettingsService.instance.doomAlwaysOn) {
      DoomService.instance.ensureAlwaysOnRunning();
    }
    WidgetsBinding.instance.addPostFrameCallback((_) {
      DoomService.instance.speakGreeting();
    });
    _refreshStates();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _executor.removeListener(_onUpdate);
    _doom.removeListener(_onUpdate);
    _voice.listeningNotifier.removeListener(_onVoiceListeningChanged);
    DoomService.instance.onWakeWordTriggered = null;
    if (!SettingsService.instance.doomAlwaysOn) {
      DoomService.instance.onExitDoomMode();
    }
    _inputController.dispose();
    _scrollController.dispose();
    _inputFocus.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refreshStates();
  }

  void _onUpdate() {
    if (!mounted) return;
    setState(() {});
    if (_showHistory) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (_scrollController.hasClients) {
          _scrollController.animateTo(
            _scrollController.position.maxScrollExtent,
            duration: const Duration(milliseconds: 220),
            curve: Curves.easeOut,
          );
        }
      });
    }
  }

  void _onVoiceListeningChanged() {
    if (!mounted) return;
    final v = _voice.listeningNotifier.value;
    if (v != _listening) setState(() => _listening = v);
  }

  Future<void> _refreshStates() async {
    final enabled = await _automation.isServiceEnabled();
    var overlay = false;
    try {
      overlay = await FlutterOverlayWindow.isActive();
    } catch (_) {}
    if (mounted) {
      setState(() {
        _serviceEnabled = enabled;
        _overlayActive = overlay;
      });
    }
  }

  Future<void> _submit(String text) async {
    final goal = text.trim();
    if (goal.isEmpty) return;
    _inputController.clear();
    _inputFocus.unfocus();
    await _doom.processCommand(goal);
  }

  Future<void> _toggleListening() async {
    await _doom.toggleListening();
  }

  Future<void> _toggleOverlay() async {
    try {
      if (await FlutterOverlayWindow.isActive()) {
        await FlutterOverlayWindow.closeOverlay();
      } else {
        final granted = await FlutterOverlayWindow.isPermissionGranted();
        if (!granted) {
          final ok = await FlutterOverlayWindow.requestPermission() ?? false;
          if (!ok) return;
        }
        await FlutterOverlayWindow.showOverlay(
          height: 120,
          width: 120,
          alignment: OverlayAlignment.centerRight,
          flag: OverlayFlag.defaultFlag,
          overlayTitle: 'DOOM',
          overlayContent: 'DOOM bubble active',
          enableDrag: true,
          positionGravity: PositionGravity.auto,
        );
      }
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Overlay error: $e')),
        );
      }
    }
    await _refreshStates();
  }

  Color _phaseColor() {
    switch (_doom.phase) {
      case DoomPhase.listening:
        return AppTheme.doomGreenBright;
      case DoomPhase.thinking:
        return AppTheme.doomGold;
      case DoomPhase.executing:
        return AppTheme.doomGreenBright;
      case DoomPhase.speaking:
        return const Color(0xFF7DD3FC);
      case DoomPhase.idle:
      default:
        return _listening ? AppTheme.doomGreenBright : AppTheme.doomSteel;
    }
  }

  String _phaseLabel() {
    switch (_doom.phase) {
      case DoomPhase.listening:
        return 'LISTENING';
      case DoomPhase.thinking:
        return 'THINKING';
      case DoomPhase.executing:
        return 'EXECUTING';
      case DoomPhase.speaking:
        return 'SPEAKING';
      case DoomPhase.idle:
      default:
        return _listening ? 'STANDBY • LISTENING' : 'STANDBY';
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final color = _phaseColor();

    return Scaffold(
      backgroundColor: AppTheme.doomBg,
      body: Stack(
        children: [
          // Ambient glow
          Positioned(
            top: -120,
            left: -60,
            child: Container(
              width: 260,
              height: 260,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: AppTheme.doomGreen.withValues(alpha: 0.12),
              ),
            ),
          ),
          Positioned(
            top: 120,
            right: -80,
            child: Container(
              width: 220,
              height: 220,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: AppTheme.doomGold.withValues(alpha: 0.08),
              ),
            ),
          ),
          SafeArea(
            child: Column(
              children: [
                _topBar(theme, color),
                if (!_serviceEnabled) _serviceBanner(theme),
                Expanded(
                  child: _showHistory ? _historyView(theme) : _commandCenter(theme, color),
                ),
                _commandDock(theme, color),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _topBar(ThemeData theme, Color color) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 10, 8, 6),
      child: Row(
        children: [
          Container(
            width: 40,
            height: 40,
            decoration: BoxDecoration(
              color: AppTheme.doomSurface2,
              borderRadius: BorderRadius.circular(12),
              border: Border.all(color: AppTheme.doomGreen.withValues(alpha: 0.25)),
            ),
            child: const Icon(Icons.shield_moon_rounded, color: AppTheme.doomGreenBright, size: 20),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Text(
                      'DOOM',
                      style: TextStyle(
                        color: AppTheme.doomGold,
                        fontSize: 22,
                        fontWeight: FontWeight.w900,
                        letterSpacing: 3,
                      ),
                    ),
                    const SizedBox(width: 10),
                    Container(
                      width: 8,
                      height: 8,
                      decoration: BoxDecoration(
                        color: _serviceEnabled ? AppTheme.doomGreenBright : AppTheme.doomDanger,
                        shape: BoxShape.circle,
                        boxShadow: [
                          BoxShadow(color: (_serviceEnabled ? AppTheme.doomGreenBright : AppTheme.doomDanger).withValues(alpha: 0.6), blurRadius: 8),
                        ],
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 2),
                Text(
                  _phaseLabel(),
                  style: TextStyle(color: color, fontSize: 10, fontWeight: FontWeight.w700, letterSpacing: 1.6),
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: _showHistory ? 'Command center' : 'History',
            onPressed: () => setState(() => _showHistory = !_showHistory),
            icon: Icon(_showHistory ? Icons.center_focus_strong_rounded : Icons.history_rounded, color: AppTheme.doomTextMuted),
          ),
          IconButton(
            tooltip: _overlayActive ? 'Hide bubble' : 'Show bubble',
            onPressed: _toggleOverlay,
            icon: Icon(_overlayActive ? Icons.bubble_chart : Icons.bubble_chart_outlined, color: AppTheme.doomTextMuted),
          ),
          IconButton(
            tooltip: 'Settings',
            onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const SettingsScreen())),
            icon: const Icon(Icons.tune_rounded, color: AppTheme.doomTextMuted),
          ),
        ],
      ),
    );
  }

  Widget _serviceBanner(ThemeData theme) {
    return Container(
      margin: const EdgeInsets.fromLTRB(16, 0, 16, 10),
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
      decoration: BoxDecoration(
        color: AppTheme.doomDanger.withValues(alpha: 0.10),
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: AppTheme.doomDanger.withValues(alpha: 0.35)),
      ),
      child: Row(
        children: [
          const Icon(Icons.warning_amber_rounded, color: AppTheme.doomDanger, size: 18),
          const SizedBox(width: 10),
          const Expanded(
            child: Text(
              'Accessibility service is off. Enable it for device control.',
              style: TextStyle(color: AppTheme.doomText, fontSize: 12),
            ),
          ),
          TextButton(
            onPressed: () => _automation.openAccessibilitySettings(),
            child: const Text('Enable'),
          ),
        ],
      ),
    );
  }

  Widget _commandCenter(ThemeData theme, Color color) {
    final lastUser = _doom.lastUserSpeech.trim();
    final lastDoom = _doom.lastDoomSpeech.trim();
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
      children: [
        _heroCard(theme, color),
        const SizedBox(height: 14),
        _sectionLabel('LAST EXCHANGE'),
        const SizedBox(height: 8),
        _exchangeCard(theme, lastUser, lastDoom),
        const SizedBox(height: 16),
        _sectionLabel('QUICK COMMANDS'),
        const SizedBox(height: 10),
        _quickActionsGrid(theme),
        const SizedBox(height: 16),
        _sectionLabel('SYSTEM'),
        const SizedBox(height: 10),
        _systemRow(theme),
        const SizedBox(height: 8),
      ],
    );
  }

  Widget _heroCard(ThemeData theme, Color color) {
    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        gradient: LinearGradient(
          colors: [
            AppTheme.doomSurface2,
            AppTheme.doomSurface,
          ],
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
        ),
        borderRadius: BorderRadius.circular(24),
        border: Border.all(color: color.withValues(alpha: 0.25)),
        boxShadow: [
          BoxShadow(color: color.withValues(alpha: 0.08), blurRadius: 24, offset: const Offset(0, 8)),
        ],
      ),
      child: Column(
        children: [
          SizedBox(
            height: 220,
            child: ClipRRect(
              borderRadius: BorderRadius.circular(18),
              child: const DoomHudWidget(),
            ),
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              _statusPill(color, _phaseLabel()),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  _doom.statusMessage,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: AppTheme.doomTextMuted, fontSize: 11),
                ),
              ),
              TextButton.icon(
                onPressed: _busy ? null : _toggleListening,
                icon: Icon(_listening ? Icons.mic : Icons.mic_none_rounded, size: 18),
                label: Text(_listening ? 'Stop' : 'Listen'),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _statusPill(Color color, String label) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(999),
        border: Border.all(color: color.withValues(alpha: 0.35)),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Container(width: 7, height: 7, decoration: BoxDecoration(color: color, shape: BoxShape.circle)),
          const SizedBox(width: 8),
          Text(label, style: TextStyle(color: color, fontSize: 10, fontWeight: FontWeight.w800, letterSpacing: 1)),
        ],
      ),
    );
  }

  Widget _sectionLabel(String text) {
    return Text(
      text,
      style: const TextStyle(
        color: AppTheme.doomTextMuted,
        fontSize: 11,
        fontWeight: FontWeight.w800,
        letterSpacing: 1.6,
      ),
    );
  }

  Widget _exchangeCard(ThemeData theme, String user, String doom) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: AppTheme.doomSurface,
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: AppTheme.doomSteelDark.withValues(alpha: 0.6)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _exchangeLine('YOU', user.isEmpty ? 'Say "Hey Doom" or type a command.' : user, AppTheme.doomTextMuted),
          const SizedBox(height: 10),
          Divider(color: Colors.white.withValues(alpha: 0.06), height: 1),
          const SizedBox(height: 10),
          _exchangeLine('DOOM', doom.isEmpty ? 'Ready.' : doom, AppTheme.doomGreenBright),
        ],
      ),
    );
  }

  Widget _exchangeLine(String label, String text, Color color) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(label, style: TextStyle(color: color, fontSize: 10, fontWeight: FontWeight.w800, letterSpacing: 1.2)),
        const SizedBox(height: 4),
        Text(text, style: const TextStyle(color: AppTheme.doomText, fontSize: 13, height: 1.4)),
      ],
    );
  }

  Widget _quickActionsGrid(ThemeData theme) {
    final actions = [
      _QuickAction('Open app', Icons.apps_rounded, 'Open YouTube'),
      _QuickAction('Message', Icons.chat_bubble_outline_rounded, 'Open WhatsApp'),
      _QuickAction('Call', Icons.call_outlined, 'Open phone dialer'),
      _QuickAction('Music', Icons.music_note_rounded, 'Play music'),
      _QuickAction('Flashlight', Icons.flashlight_on_rounded, 'Turn on flashlight'),
      _QuickAction('Wi-Fi', Icons.wifi_rounded, 'Open Wi-Fi settings'),
      _QuickAction('Screenshot', Icons.screenshot_monitor_rounded, 'Take a screenshot'),
      _QuickAction('Battery', Icons.battery_charging_full_rounded, 'What is my battery level?'),
      _QuickAction('Time', Icons.schedule_rounded, 'What time is it?'),
      _QuickAction('Web search', Icons.travel_explore_rounded, 'Search the web for latest tech news'),
      _QuickAction('Multi task', Icons.auto_awesome_motion_rounded, 'Open YouTube and then search relaxing music'),
      _QuickAction('Help', Icons.help_outline_rounded, 'What can you do?'),
    ];

    return GridView.builder(
      itemCount: actions.length,
      shrinkWrap: true,
      physics: const NeverScrollableScrollPhysics(),
      gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
        crossAxisCount: 4,
        mainAxisSpacing: 10,
        crossAxisSpacing: 10,
        childAspectRatio: 0.88,
      ),
      itemBuilder: (context, i) {
        final a = actions[i];
        return InkWell(
          onTap: _busy ? null : () => _submit(a.command),
          borderRadius: BorderRadius.circular(16),
          child: Container(
            decoration: BoxDecoration(
              color: AppTheme.doomSurface,
              borderRadius: BorderRadius.circular(16),
              border: Border.all(color: AppTheme.doomSteelDark.withValues(alpha: 0.7)),
            ),
            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 10),
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Icon(a.icon, color: AppTheme.doomGreenBright, size: 22),
                const SizedBox(height: 8),
                Text(
                  a.label,
                  textAlign: TextAlign.center,
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: AppTheme.doomText, fontSize: 10, fontWeight: FontWeight.w600),
                ),
              ],
            ),
          ),
        );
      },
    );
  }

  Widget _systemRow(ThemeData theme) {
    return Row(
      children: [
        Expanded(child: _systemCard('Voice lock', _doomVoiceLockLabel(), Icons.lock_outline_rounded)),
        const SizedBox(width: 10),
        Expanded(child: _systemCard('Service', _serviceEnabled ? 'Enabled' : 'Off', Icons.accessibility_new_rounded)),
      ],
    );
  }

  String _doomVoiceLockLabel() {
    // VoiceAuthService is used internally by DoomService; reflect simple status.
    return 'Protected';
  }

  Widget _systemCard(String title, String value, IconData icon) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: AppTheme.doomSurface,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: AppTheme.doomSteelDark.withValues(alpha: 0.7)),
      ),
      child: Row(
        children: [
          Icon(icon, color: AppTheme.doomGold, size: 18),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title, style: const TextStyle(color: AppTheme.doomTextMuted, fontSize: 10, fontWeight: FontWeight.w700)),
                const SizedBox(height: 2),
                Text(value, style: const TextStyle(color: AppTheme.doomText, fontSize: 13, fontWeight: FontWeight.w700)),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _historyView(ThemeData theme) {
    if (_executor.logs.isEmpty) {
      return Center(
        child: Text(
          'No history yet.\nYour commands and DOOM responses will appear here.',
          textAlign: TextAlign.center,
          style: TextStyle(color: AppTheme.doomTextMuted, fontSize: 13, height: 1.5),
        ),
      );
    }
    return ListView.builder(
      controller: _scrollController,
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      itemCount: _executor.logs.length,
      itemBuilder: (_, i) => ChatBubble(message: _executor.logs[i]),
    );
  }

  Widget _commandDock(ThemeData theme, Color color) {
    return SafeArea(
      top: false,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 10),
        child: Container(
          padding: const EdgeInsets.fromLTRB(14, 6, 6, 6),
          decoration: BoxDecoration(
            color: AppTheme.doomSurface2.withValues(alpha: 0.95),
            borderRadius: BorderRadius.circular(22),
            border: Border.all(color: color.withValues(alpha: 0.25)),
            boxShadow: [
              BoxShadow(color: Colors.black.withValues(alpha: 0.25), blurRadius: 18, offset: const Offset(0, 8)),
            ],
          ),
          child: Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _inputController,
                  focusNode: _inputFocus,
                  style: const TextStyle(color: AppTheme.doomText, fontSize: 14),
                  textInputAction: TextInputAction.send,
                  onSubmitted: _submit,
                  minLines: 1,
                  maxLines: 4,
                  decoration: const InputDecoration(
                    hintText: 'Give DOOM a command...',
                    hintStyle: TextStyle(color: AppTheme.doomTextMuted, fontSize: 13),
                    border: InputBorder.none,
                    enabledBorder: InputBorder.none,
                    focusedBorder: InputBorder.none,
                    filled: false,
                    isDense: true,
                    contentPadding: EdgeInsets.symmetric(horizontal: 4, vertical: 10),
                  ),
                ),
              ),
              const SizedBox(width: 6),
              _dockButton(
                icon: _listening ? Icons.mic : Icons.mic_none_rounded,
                color: _listening ? AppTheme.doomDanger : AppTheme.doomGreenBright,
                onTap: _toggleListening,
                tooltip: 'Voice',
              ),
              const SizedBox(width: 6),
              _dockButton(
                icon: Icons.arrow_upward_rounded,
                color: AppTheme.doomGold,
                filled: true,
                onTap: () => _submit(_inputController.text),
                tooltip: 'Send',
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _dockButton({
    required IconData icon,
    required Color color,
    required VoidCallback onTap,
    required String tooltip,
    bool filled = false,
  }) {
    return Tooltip(
      message: tooltip,
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(14),
        child: Container(
          width: 42,
          height: 42,
          decoration: BoxDecoration(
            color: filled ? color : color.withValues(alpha: 0.12),
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: color.withValues(alpha: filled ? 0.0 : 0.35)),
          ),
          child: Icon(icon, color: filled ? Colors.black : color, size: 20),
        ),
      ),
    );
  }
}

class _QuickAction {
  final String label;
  final IconData icon;
  final String command;
  const _QuickAction(this.label, this.icon, this.command);
}
