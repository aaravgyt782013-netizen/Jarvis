import 'dart:async';

import 'package:flutter/material.dart';
import 'package:permission_handler/permission_handler.dart';

import '../../services/voice_auth_service.dart';
import '../../theme/app_theme.dart';

/// Voice verification gate.
class VoiceUnlockScreen extends StatefulWidget {
  final VoidCallback onUnlocked;
  final bool canCancel;

  const VoiceUnlockScreen({
    super.key,
    required this.onUnlocked,
    this.canCancel = false,
  });

  @override
  State<VoiceUnlockScreen> createState() => _VoiceUnlockScreenState();
}

class _VoiceUnlockScreenState extends State<VoiceUnlockScreen> {
  final VoiceAuthService _auth = VoiceAuthService.instance;
  String _challenge = '';
  bool _recording = false;
  String _status = 'Speak the phrase to unlock DOOM.';
  String? _error;
  int _secondsLeft = 0;
  Timer? _countdownTimer;

  @override
  void initState() {
    super.initState();
    _challenge = _auth.nextChallengePhrase();
  }

  @override
  void dispose() {
    _countdownTimer?.cancel();
    super.dispose();
  }

  Future<void> _verify() async {
    if (_recording) return;
    final mic = await Permission.microphone.request();
    if (!mic.isGranted) {
      setState(() {
        _error = 'Microphone permission is required for voice verification.';
      });
      return;
    }

    setState(() {
      _recording = true;
      _error = null;
      _status = 'Listening... speak now.';
      _secondsLeft = (VoiceAuthService.verifyRecordMs / 1000).ceil();
    });

    _countdownTimer?.cancel();
    _countdownTimer = Timer.periodic(const Duration(seconds: 1), (t) {
      if (!mounted) {
        t.cancel();
        return;
      }
      setState(() {
        _secondsLeft = (_secondsLeft - 1).clamp(0, 999).toInt();
      });
      if (_secondsLeft <= 0) t.cancel();
    });

    final result = await _auth.verifyCurrentSpeaker(
      durationMs: VoiceAuthService.verifyRecordMs,
    );

    _countdownTimer?.cancel();
    if (!mounted) return;

    setState(() {
      _recording = false;
      _secondsLeft = 0;
    });

    if (result.matched) {
      setState(() {
        _status = 'Voice verified.';
        _error = null;
      });
      await Future<void>.delayed(const Duration(milliseconds: 450));
      if (mounted) widget.onUnlocked();
      return;
    }

    setState(() {
      _status = 'Voice not recognized. Try again.';
      _error = result.message.isNotEmpty
          ? result.message
          : 'Voice did not match the enrolled speaker.';
      _challenge = _auth.nextChallengePhrase(avoid: _challenge);
    });
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final accent = _recording ? AppTheme.doomGreenBright : AppTheme.doomGold;
    return Scaffold(
      backgroundColor: AppTheme.doomBg,
      body: Stack(
        children: [
          Positioned(
            top: -80,
            right: -40,
            child: Container(
              width: 220,
              height: 220,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: AppTheme.doomGreen.withValues(alpha: 0.10),
              ),
            ),
          ),
          SafeArea(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(24, 28, 24, 20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const SizedBox(height: 10),
                  Center(
                    child: Container(
                      width: 96,
                      height: 96,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        color: AppTheme.doomSurface2,
                        border: Border.all(color: accent.withValues(alpha: 0.5), width: 1.5),
                        boxShadow: [
                          BoxShadow(color: accent.withValues(alpha: 0.18), blurRadius: 30, spreadRadius: 2),
                        ],
                      ),
                      child: Icon(
                        _recording ? Icons.graphic_eq_rounded : Icons.lock_outline_rounded,
                        color: accent,
                        size: 40,
                      ),
                    ),
                  ),
                  const SizedBox(height: 24),
                  const Center(
                    child: Text(
                      'DOOM',
                      style: TextStyle(
                        color: AppTheme.doomGold,
                        fontSize: 28,
                        fontWeight: FontWeight.w900,
                        letterSpacing: 6,
                      ),
                    ),
                  ),
                  const SizedBox(height: 8),
                  Center(
                    child: Text(
                      'VOICE LOCK',
                      style: TextStyle(
                        color: AppTheme.doomGreenBright.withValues(alpha: 0.9),
                        fontSize: 12,
                        fontWeight: FontWeight.w800,
                        letterSpacing: 2.4,
                      ),
                    ),
                  ),
                  const SizedBox(height: 28),
                  Container(
                    width: double.infinity,
                    padding: const EdgeInsets.all(20),
                    decoration: BoxDecoration(
                      color: AppTheme.doomSurface,
                      borderRadius: BorderRadius.circular(20),
                      border: Border.all(color: AppTheme.doomGreen.withValues(alpha: 0.28)),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Text(
                          'READ ALOUD',
                          style: TextStyle(
                            color: AppTheme.doomGreenBright,
                            fontSize: 11,
                            fontWeight: FontWeight.w800,
                            letterSpacing: 1.4,
                          ),
                        ),
                        const SizedBox(height: 10),
                        Text(
                          '"$_challenge"',
                          style: const TextStyle(
                            color: AppTheme.doomText,
                            fontSize: 18,
                            fontWeight: FontWeight.w600,
                            height: 1.45,
                          ),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 16),
                  Container(
                    width: double.infinity,
                    padding: const EdgeInsets.all(14),
                    decoration: BoxDecoration(
                      color: AppTheme.doomSurface2.withValues(alpha: 0.7),
                      borderRadius: BorderRadius.circular(14),
                      border: Border.all(color: Colors.white.withValues(alpha: 0.06)),
                    ),
                    child: Row(
                      children: [
                        Icon(_recording ? Icons.mic_rounded : Icons.shield_outlined, color: accent, size: 18),
                        const SizedBox(width: 10),
                        Expanded(
                          child: Text(
                            _recording ? '$_status ($_secondsLeft s)' : _status,
                            style: const TextStyle(color: AppTheme.doomText, fontSize: 13),
                          ),
                        ),
                      ],
                    ),
                  ),
                  if (_error != null) ...[
                    const SizedBox(height: 10),
                    Text(_error!, style: const TextStyle(color: AppTheme.doomDanger, fontSize: 12)),
                  ],
                  const Spacer(),
                  SizedBox(
                    width: double.infinity,
                    child: FilledButton.icon(
                      onPressed: _recording ? null : _verify,
                      style: FilledButton.styleFrom(
                        backgroundColor: AppTheme.doomGreenBright,
                        foregroundColor: Colors.black,
                        padding: const EdgeInsets.symmetric(vertical: 16),
                        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                      ),
                      icon: _recording
                          ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.mic),
                      label: Text(_recording ? 'Listening...' : 'Unlock with voice'),
                    ),
                  ),
                  const SizedBox(height: 10),
                  Center(
                    child: TextButton(
                      onPressed: _recording
                          ? null
                          : () async {
                              await VoiceAuthService.instance.clearEnrollment();
                            },
                      child: const Text('Reset & re-enroll voice'),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }
}
