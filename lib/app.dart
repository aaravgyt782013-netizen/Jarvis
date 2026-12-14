import 'package:flutter/material.dart';

import 'screens/home/home_screen.dart';
import 'screens/onboarding/onboarding_screen.dart';
import 'screens/security/voice_enrollment_screen.dart';
import 'screens/security/voice_unlock_screen.dart';
import 'services/charging_telemetry_service.dart';
import 'services/settings_service.dart';
import 'services/voice_auth_service.dart';
import 'theme/app_theme.dart';
import 'widgets/doom_reactor_charging_dialog.dart';

/// Root application widget with theme + onboarding + voice-lock routing.
class DoomAgentApp extends StatefulWidget {
  const DoomAgentApp({super.key});

  /// Global key for overlay dialogs and system-level screen pushes.
  static final GlobalKey<NavigatorState> navigatorKey =
      GlobalKey<NavigatorState>();

  @override
  State<DoomAgentApp> createState() => _DoomAgentAppState();
}

class _DoomAgentAppState extends State<DoomAgentApp> with WidgetsBindingObserver {
  final _settings = SettingsService.instance;
  final _voiceAuth = VoiceAuthService.instance;
  bool _chargingHudModalOpen = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _settings.addListener(_onSettingsChanged);
    _voiceAuth.addListener(_onSettingsChanged);
    ChargingTelemetryService.instance.showCinematicHud
        .addListener(_onChargingHudTriggered);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    ChargingTelemetryService.instance.showCinematicHud
        .removeListener(_onChargingHudTriggered);
    _settings.removeListener(_onSettingsChanged);
    _voiceAuth.removeListener(_onSettingsChanged);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // Intentionally no lock on pause/background.
    // Locking on pause caused the app to demand voice unlock every time the
    // user briefly switched apps. Session trust expiry handles re-verification.
  }

  void _onChargingHudTriggered() {
    if (ChargingTelemetryService.instance.showCinematicHud.value &&
        !_chargingHudModalOpen) {
      ChargingTelemetryService.instance.showCinematicHud.value = false;
      final nav = DoomAgentApp.navigatorKey.currentState;
      if (nav != null) {
        _chargingHudModalOpen = true;
        showDialog(
          context: nav.context,
          barrierColor: Colors.black.withValues(alpha: 0.7),
          builder: (_) => const DoomReactorChargingDialog(),
        ).whenComplete(() {
          _chargingHudModalOpen = false;
        });
      }
    }
  }

  void _onSettingsChanged() {
    if (mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    final needsOnboarding = !_settings.onboardingComplete;
    final needsVoiceEnrollment = _settings.onboardingComplete && !_voiceAuth.isEnrolled;
    final needsVoiceUnlock = _settings.onboardingComplete &&
        _voiceAuth.isVoiceLockActive &&
        !_voiceAuth.hasRecentVerification;

    return MaterialApp(
      navigatorKey: DoomAgentApp.navigatorKey,
      title: 'DOOM',
      debugShowCheckedModeBanner: false,
      theme: AppTheme.light(),
      darkTheme: AppTheme.dark(),
      themeMode: _settings.themeMode,
      home: needsOnboarding
          ? OnboardingScreen(onFinished: () => setState(() {}))
          : needsVoiceEnrollment
              ? VoiceEnrollmentScreen(onEnrolled: () => setState(() {}))
              : needsVoiceUnlock
                  ? VoiceUnlockScreen(onUnlocked: () => setState(() {}))
                  : const HomeScreen(),
    );
  }
}
