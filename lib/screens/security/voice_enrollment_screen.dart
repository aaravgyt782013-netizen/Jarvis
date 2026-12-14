import 'dart:async';

import 'package:flutter/material.dart';
import 'package:permission_handler/permission_handler.dart';

import '../../services/voice_auth_service.dart';
import '../../theme/app_theme.dart';

/// First-run voice enrollment gate for DOOM Voice Lock.
///
/// Captures multiple challenge-phrase samples, verifies they are clear and real,
/// extracts a local voice fingerprint, and stores it for speaker verification.
class VoiceEnrollmentScreen extends StatefulWidget {
  final VoidCallback onEnrolled;
  final bool canSkip;

  const VoiceEnrollmentScreen({
    super.key,
    required this.onEnrolled,
    this.canSkip = false,
  });

  @override
  State<VoiceEnrollmentScreen> createState() => _VoiceEnrollmentScreenState();
}

class _VoiceEnrollmentScreenState extends State<VoiceEnrollmentScreen> {
  final VoiceAuthService _auth = VoiceAuthService.instance;

  static const int _requiredSamples = VoiceAuthService.defaultEnrollmentSamples;

  final List<List<double>> _acceptedFingerprints = [];
  final List<VoiceSampleResult> _results = [];

  String _challenge = '';
  bool _recording = false;
  bool _enrolling = false;
  String? _error;
  String _status = 'Read the phrase aloud so DOOM can learn your real voice.';
  int _secondsLeft = 0;
  Timer? _countdownTimer;

  @override
  void initState() {
    super.initState();
    _challenge = _auth.nextChallengePhrase();
    _auth.init();
  }

  @override
  void dispose() {
    _countdownTimer?.cancel();
    super.dispose();
  }

  Future<void> _recordSample() async {
    if (_recording || _enrolling) return;
    final mic = await Permission.microphone.request();
    if (!mic.isGranted) {
      setState(() {
        _error = 'Microphone permission is required for voice enrollment.';
        _status = 'Grant microphone access, then try again.';
      });
      return;
    }
    setState(() {
      _recording = true;
      _error = null;
      _status = 'Listening... speak clearly and naturally.';
      _secondsLeft = (VoiceAuthService.enrollmentRecordMs / 1000).ceil();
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

    final result = await _auth.captureSample(
      durationMs: VoiceAuthService.enrollmentRecordMs,
      fileName: 'enroll_${_acceptedFingerprints.length + 1}_${DateTime.now().millisecondsSinceEpoch}.wav',
    );

    _countdownTimer?.cancel();
    if (!mounted) return;

    setState(() {
      _recording = false;
      _secondsLeft = 0;
      _results.add(result);
    });

    if (result.accepted && result.fingerprint != null) {
      setState(() {
        _acceptedFingerprints.add(result.fingerprint!);
        _status = 'Voice sample accepted (${_acceptedFingerprints.length}/$_requiredSamples).';
        _error = null;
        _challenge = _auth.nextChallengePhrase(avoid: _challenge);
      });

      if (_acceptedFingerprints.length >= _requiredSamples) {
        await _finishEnrollment();
      }
    } else {
      setState(() {
        _error = result.message.isNotEmpty
            ? result.message
            : 'Voice sample was not clear/real enough. Please try again.';
        _status = 'Sample rejected. Try again in a quieter place.';
      });
    }
  }

  Future<void> _finishEnrollment() async {
    if (_enrolling) return;
    setState(() {
      _enrolling = true;
      _status = 'Securing your voiceprint...';
      _error = null;
    });
    try {
      await _auth.enrollWithFingerprints(_acceptedFingerprints);
      if (!mounted) return;
      setState(() {
        _status = 'Voice lock enabled. DOOM will only listen to you.';
      });
      await Future<void>.delayed(const Duration(milliseconds: 900));
      if (mounted) widget.onEnrolled();
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _enrolling = false;
        _error = 'Failed to save voice lock: $e';
        _status = 'Enrollment failed. Please retry.';
      });
    }
  }

  void _reset() {
    if (_recording || _enrolling) return;
    setState(() {
      _acceptedFingerprints.clear();
      _results.clear();
      _error = null;
      _status = 'Read the phrase aloud so DOOM can learn your real voice.';
      _challenge = _auth.nextChallengePhrase();
    });
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final progress = (_acceptedFingerprints.length / _requiredSamples).clamp(0.0, 1.0).toDouble();
    final last = _results.isNotEmpty ? _results.last : null;

    return Scaffold(
      body: SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(24, 24, 24, 16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Container(
                    width: 56,
                    height: 56,
                    decoration: BoxDecoration(
                      color: theme.colorScheme.primary.withValues(alpha: 0.14),
                      borderRadius: BorderRadius.circular(16),
                    ),
                    child: Icon(Icons.fingerprint_rounded,
                        color: theme.colorScheme.primary, size: 30),
                  ),
                  const SizedBox(width: 14),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'DOOM Voice Lock',
                          style: theme.textTheme.headlineSmall?.copyWith(
                            fontWeight: FontWeight.w800,
                            letterSpacing: -0.4,
                          ),
                        ),
                        const SizedBox(height: 4),
                        Text(
                          'Enroll your voice so DOOM only listens to you.',
                          style: theme.textTheme.bodyMedium?.copyWith(
                            color: theme.colorScheme.onSurfaceVariant,
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 20),
              ClipRRect(
                borderRadius: BorderRadius.circular(999),
                child: LinearProgressIndicator(
                  value: progress,
                  minHeight: 8,
                  backgroundColor: theme.colorScheme.outline.withValues(alpha: 0.2),
                ),
              ),
              const SizedBox(height: 10),
              Text(
                'Sample ${_acceptedFingerprints.length}/$_requiredSamples accepted',
                style: theme.textTheme.labelLarge?.copyWith(
                  color: theme.colorScheme.primary,
                  fontWeight: FontWeight.w700,
                ),
              ),
              const SizedBox(height: 20),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.all(18),
                decoration: BoxDecoration(
                  color: theme.colorScheme.surfaceContainerHighest.withValues(alpha: 0.45),
                  borderRadius: BorderRadius.circular(18),
                  border: Border.all(
                    color: theme.colorScheme.primary.withValues(alpha: 0.25),
                  ),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'Read this phrase aloud',
                      style: theme.textTheme.labelLarge?.copyWith(
                        color: theme.colorScheme.onSurfaceVariant,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    const SizedBox(height: 10),
                    Text(
                      '"$_challenge"',
                      style: theme.textTheme.titleMedium?.copyWith(
                        fontWeight: FontWeight.w700,
                        height: 1.4,
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 16),
              _statusCard(theme, last),
              const Spacer(),
              if (_error != null) ...[
                Container(
                  width: double.infinity,
                  padding: const EdgeInsets.all(12),
                  margin: const EdgeInsets.only(bottom: 12),
                  decoration: BoxDecoration(
                    color: AppTheme.danger.withValues(alpha: 0.12),
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(color: AppTheme.danger.withValues(alpha: 0.35)),
                  ),
                  child: Text(
                    _error!,
                    style: theme.textTheme.bodySmall?.copyWith(color: AppTheme.danger),
                  ),
                ),
              ],
              Row(
                children: [
                  if (widget.canSkip)
                    TextButton(
                      onPressed: (_recording || _enrolling) ? null : widget.onEnrolled,
                      child: const Text('Skip for now'),
                    )
                  else
                    TextButton(
                      onPressed: (_recording || _enrolling) ? null : _reset,
                      child: const Text('Reset'),
                    ),
                  const Spacer(),
                  FilledButton.icon(
                    onPressed: (_recording || _enrolling) ? null : _recordSample,
                    icon: _recording
                        ? const SizedBox(
                            width: 18,
                            height: 18,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          )
                        : const Icon(Icons.mic_rounded),
                    label: Text(
                      _enrolling
                          ? 'Saving...'
                          : _recording
                              ? 'Recording... ${_secondsLeft}s'
                              : _acceptedFingerprints.isEmpty
                                  ? 'Record voice sample'
                                  : 'Record next sample',
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              Text(
                'DOOM checks that your voice is clear and real, creates a local voiceprint, and uses it to verify commands.',
                style: theme.textTheme.bodySmall?.copyWith(
                  color: theme.colorScheme.onSurfaceVariant,
                  height: 1.4,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _statusCard(ThemeData theme, VoiceSampleResult? last) {
    final isGood = last?.accepted == true;
    final color = isGood ? AppTheme.success : theme.colorScheme.primary;
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.08),
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: color.withValues(alpha: 0.25)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(
                _recording
                    ? Icons.hearing_rounded
                    : isGood
                        ? Icons.verified_user_rounded
                        : Icons.shield_moon_outlined,
                color: color,
                size: 20,
              ),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  _status,
                  style: theme.textTheme.bodyMedium?.copyWith(
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            ],
          ),
          if (last != null && !_recording) ...[
            const SizedBox(height: 10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                _chip(theme, 'Clear', last.isClear),
                _chip(theme, 'Real', last.isReal),
                _chip(theme, 'Quality ${(last.qualityScore * 100).round()}%', last.qualityScore >= 0.6),
              ],
            ),
          ],
        ],
      ),
    );
  }

  Widget _chip(ThemeData theme, String label, bool ok) {
    final color = ok ? AppTheme.success : AppTheme.warning;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(999),
        border: Border.all(color: color.withValues(alpha: 0.35)),
      ),
      child: Text(
        label,
        style: theme.textTheme.labelSmall?.copyWith(
          color: color,
          fontWeight: FontWeight.w700,
        ),
      ),
    );
  }
}
