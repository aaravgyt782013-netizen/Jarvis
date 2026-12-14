import 'dart:async';

import 'package:flutter/material.dart';
import 'package:permission_handler/permission_handler.dart';

import '../../services/voice_auth_service.dart';
import '../../theme/app_theme.dart';

/// Quick voice verification screen used to unlock a trusted voice session.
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
  String _status = 'Speak the phrase to verify your voice.';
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
        _status = 'Voice verified. Welcome back.';
        _error = null;
      });
      await Future<void>.delayed(const Duration(milliseconds: 500));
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
    return Scaffold(
      backgroundColor: Colors.black,
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(24, 32, 24, 20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Container(
                    width: 56,
                    height: 56,
                    decoration: BoxDecoration(
                      color: const Color(0xFF5BE3A1).withValues(alpha: 0.12),
                      borderRadius: BorderRadius.circular(16),
                      border: Border.all(color: const Color(0xFF5BE3A1).withValues(alpha: 0.35)),
                    ),
                    child: const Icon(Icons.lock_open_rounded, color: Color(0xFF5BE3A1), size: 28),
                  ),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text('VOICE VERIFICATION',
                            style: theme.textTheme.titleLarge?.copyWith(
                              color: Colors.white,
                              fontWeight: FontWeight.w900,
                              letterSpacing: 1.2,
                            )),
                        const SizedBox(height: 4),
                        Text(
                          'DOOM only responds to your enrolled voice.',
                          style: theme.textTheme.bodyMedium?.copyWith(color: Colors.white70),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 28),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.all(20),
                decoration: BoxDecoration(
                  color: const Color(0xFF0A1A1F),
                  borderRadius: BorderRadius.circular(18),
                  border: Border.all(color: const Color(0xFF5BE3A1).withValues(alpha: 0.28)),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('READ ALOUD',
                        style: theme.textTheme.labelLarge?.copyWith(
                          color: const Color(0xFF5BE3A1),
                          fontWeight: FontWeight.w800,
                          letterSpacing: 1.1,
                        )),
                    const SizedBox(height: 10),
                    Text(
                      '"$_challenge"',
                      style: theme.textTheme.titleMedium?.copyWith(
                        color: Colors.white,
                        fontWeight: FontWeight.w600,
                        height: 1.45,
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 20),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: Colors.white.withValues(alpha: 0.05),
                  borderRadius: BorderRadius.circular(14),
                  border: Border.all(color: Colors.white.withValues(alpha: 0.10)),
                ),
                child: Row(
                  children: [
                    Icon(
                      _recording ? Icons.mic_rounded : Icons.shield_outlined,
                      color: _recording ? const Color(0xFF00E676) : const Color(0xFF5BE3A1),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        _recording ? '$_status ($_secondsLeft s)' : _status,
                        style: theme.textTheme.bodyMedium?.copyWith(color: Colors.white),
                      ),
                    ),
                  ],
                ),
              ),
              if (_error != null) ...[
                const SizedBox(height: 12),
                Text(_error!, style: theme.textTheme.bodySmall?.copyWith(color: const Color(0xFFFF6B6B))),
              ],
              const Spacer(),
              Row(
                children: [
                  TextButton(
                    onPressed: _recording
                        ? null
                        : () async {
                            await VoiceAuthService.instance.clearEnrollment();
                            // app.dart will route to enrollment automatically.
                          },
                    child: Text(widget.canCancel ? 'Re-enroll' : 'Reset & re-enroll'),
                  ),
                  const Spacer(),
                  FilledButton.icon(
                    onPressed: _recording ? null : _verify,
                    style: FilledButton.styleFrom(
                      backgroundColor: const Color(0xFF5BE3A1),
                      foregroundColor: Colors.black,
                      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 14),
                    ),
                    icon: _recording
                        ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.mic),
                    label: Text(_recording ? 'Listening...' : 'Verify voice'),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}
