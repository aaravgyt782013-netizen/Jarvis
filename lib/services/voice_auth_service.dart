import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Result of a single voice sample capture + quality analysis.
class VoiceSampleResult {
  final String path;
  final int durationMs;
  final int sampleRate;
  final double rms;
  final int peak;
  final double silenceRatio;
  final double clippingRatio;
  final double voicedFrameRatio;
  final double energyVariance;
  final bool isClear;
  final bool isReal;
  final double qualityScore;
  final String message;
  final List<double>? fingerprint;

  const VoiceSampleResult({
    required this.path,
    required this.durationMs,
    required this.sampleRate,
    required this.rms,
    required this.peak,
    required this.silenceRatio,
    required this.clippingRatio,
    required this.voicedFrameRatio,
    required this.energyVariance,
    required this.isClear,
    required this.isReal,
    required this.qualityScore,
    required this.message,
    this.fingerprint,
  });

  bool get accepted =>
      fingerprint != null &&
      fingerprint!.isNotEmpty &&
      ((isClear && isReal) || qualityScore >= 0.45);

  VoiceSampleResult copyWithFingerprint(List<double>? fp) {
    return VoiceSampleResult(
      path: path,
      durationMs: durationMs,
      sampleRate: sampleRate,
      rms: rms,
      peak: peak,
      silenceRatio: silenceRatio,
      clippingRatio: clippingRatio,
      voicedFrameRatio: voicedFrameRatio,
      energyVariance: energyVariance,
      isClear: isClear,
      isReal: isReal,
      qualityScore: qualityScore,
      message: message,
      fingerprint: fp,
    );
  }

  factory VoiceSampleResult.fromMap(Map<dynamic, dynamic> map) {
    double d(String k) => (map[k] as num?)?.toDouble() ?? 0.0;
    int i(String k) => (map[k] as num?)?.toInt() ?? 0;
    bool b(String k) => map[k] == true;
    return VoiceSampleResult(
      path: (map['path'] ?? '').toString(),
      durationMs: i('durationMs'),
      sampleRate: i('sampleRate'),
      rms: d('rms'),
      peak: i('peak'),
      silenceRatio: d('silenceRatio'),
      clippingRatio: d('clippingRatio'),
      voicedFrameRatio: d('voicedFrameRatio'),
      energyVariance: d('energyVariance'),
      isClear: b('isClear'),
      isReal: b('isReal'),
      qualityScore: d('qualityScore'),
      message: (map['message'] ?? '').toString(),
    );
  }
}

/// Result of a voice verification attempt.
class VoiceVerifyResult {
  final bool matched;
  final double similarity;
  final double threshold;
  final String message;
  final VoiceSampleResult? sample;

  const VoiceVerifyResult({
    required this.matched,
    required this.similarity,
    required this.threshold,
    required this.message,
    this.sample,
  });
}

/// On-device voice enrollment + verification for DOOM Voice Lock.
///
/// Enrollment:
/// - captures multiple voice samples (user reads random challenge phrases)
/// - checks quality (clear) and liveness/realness heuristics
/// - extracts a local acoustic fingerprint per sample
/// - stores the averaged fingerprint
///
/// Verification:
/// - captures a short sample
/// - checks quality
/// - compares fingerprint similarity against enrolled fingerprint
/// - accepts only if similarity >= threshold
class VoiceAuthService extends ChangeNotifier {
  VoiceAuthService._();
  static final VoiceAuthService instance = VoiceAuthService._();

  static const MethodChannel _channel =
      MethodChannel('com.doom.agent/speech');

  static const String _kEnrolled = 'voice_lock_enrolled_v1';
  static const String _kFingerprint = 'voice_lock_fingerprint_v1';
  static const String _kEnrolledAt = 'voice_lock_enrolled_at_v1';
  static const String _kSampleCount = 'voice_lock_sample_count_v1';
  static const String _kEnabled = 'voice_lock_enabled_v1';
  static const String _kThreshold = 'voice_lock_threshold_v1';

  static const int defaultEnrollmentSamples = 3;
  static const int enrollmentRecordMs = 3800;
  static const int verifyRecordMs = 3200;
  static const double defaultThreshold = 0.72;
  static const Duration sessionTrustDuration = Duration(minutes: 30);

  final Random _random = Random();

  bool _initialized = false;
  bool _enrolled = false;
  bool _enabled = true;
  double _threshold = defaultThreshold;
  List<double> _fingerprint = const [];
  DateTime? _enrolledAt;
  DateTime? _lastVerifiedAt;
  int _enrolledSampleCount = 0;
  bool _busy = false;

  bool get isInitialized => _initialized;
  bool get isEnrolled => _enrolled;
  bool get isEnabled => _enabled;
  bool get isBusy => _busy;
  double get threshold => _threshold;
  DateTime? get enrolledAt => _enrolledAt;
  DateTime? get lastVerifiedAt => _lastVerifiedAt;
  int get enrolledSampleCount => _enrolledSampleCount;
  bool get isVoiceLockActive => _enabled && _enrolled && _fingerprint.isNotEmpty;
  bool get hasRecentVerification {
    final t = _lastVerifiedAt;
    if (t == null) return false;
    return DateTime.now().difference(t) <= sessionTrustDuration;
  }

  /// Random challenge phrases for liveness during enrollment.
  static const List<String> challengePhrases = [
    'Doom, recognize my voice and secure this device.',
    'My voice is my key and only I command Doom.',
    'Access granted only when Doom hears my real voice.',
    'This is my command voice for Doom assistant.',
    'Doom, listen carefully, this voice belongs to me.',
    'I am authorizing Doom to respond only to me.',
    'Secure mode active, Doom will follow my voice only.',
    'Doom, lock the system and obey my command voice.',
    'My real voice is the password for this device.',
    'Doom, verify me and protect my commands.',
  ];

  Future<void> init() async {
    if (_initialized) return;
    final prefs = await SharedPreferences.getInstance();
    _enrolled = prefs.getBool(_kEnrolled) ?? false;
    _enabled = prefs.getBool(_kEnabled) ?? true;
    _threshold = prefs.getDouble(_kThreshold) ?? defaultThreshold;
    _enrolledSampleCount = prefs.getInt(_kSampleCount) ?? 0;
    final enrolledAtStr = prefs.getString(_kEnrolledAt);
    if (enrolledAtStr != null && enrolledAtStr.isNotEmpty) {
      _enrolledAt = DateTime.tryParse(enrolledAtStr);
    }
    _fingerprint = _decodeFingerprint(prefs.getString(_kFingerprint));
    _initialized = true;
    notifyListeners();
  }

  Future<void> setEnabled(bool value) async {
    _enabled = value;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(_kEnabled, value);
    notifyListeners();
  }

  Future<void> setThreshold(double value) async {
    _threshold = value.clamp(0.60, 0.95).toDouble();
    final prefs = await SharedPreferences.getInstance();
    await prefs.setDouble(_kThreshold, _threshold);
    notifyListeners();
  }

  String nextChallengePhrase({String? avoid}) {
    if (challengePhrases.isEmpty) return 'My voice is my key.';
    String pick = challengePhrases[_random.nextInt(challengePhrases.length)];
    if (avoid != null && challengePhrases.length > 1) {
      var attempts = 0;
      while (pick == avoid && attempts < 6) {
        pick = challengePhrases[_random.nextInt(challengePhrases.length)];
        attempts++;
      }
    }
    return pick;
  }

  /// Records one voice sample and returns quality metrics.
  /// Does not enroll by itself.
  Future<VoiceSampleResult> captureSample({
    int durationMs = enrollmentRecordMs,
    String? fileName,
  }) async {
    _busy = true;
    notifyListeners();
    try {
      final raw = await _channel.invokeMethod<dynamic>('recordVoiceSample', {
        'durationMs': durationMs,
        'fileName': fileName ?? 'voice_${DateTime.now().millisecondsSinceEpoch}.wav',
      });
      if (raw is! Map) {
        throw Exception('Invalid voice sample response');
      }
      final map = raw.map((k, v) => MapEntry('$k', v));
      var result = VoiceSampleResult.fromMap(map);

      final shouldExtract = (result.isClear && result.isReal) ||
          (result.qualityScore >= 0.35 && result.rms > 0.01 && result.durationMs >= 1200);
      if (shouldExtract) {
        final fp = await extractFingerprint(result.path);
        result = result.copyWithFingerprint(fp);
        if (fp == null || fp.isEmpty) {
          return VoiceSampleResult(
            path: result.path,
            durationMs: result.durationMs,
            sampleRate: result.sampleRate,
            rms: result.rms,
            peak: result.peak,
            silenceRatio: result.silenceRatio,
            clippingRatio: result.clippingRatio,
            voicedFrameRatio: result.voicedFrameRatio,
            energyVariance: result.energyVariance,
            isClear: result.isClear,
            isReal: result.isReal,
            qualityScore: result.qualityScore,
            message: 'Could not extract voice fingerprint. Please try again.',
            fingerprint: null,
          );
        }
        // If native flags were too strict but we got a usable fingerprint and decent quality,
        // accept the sample so real users are not blocked.
        if (!(result.isClear && result.isReal) && result.qualityScore >= 0.45) {
          result = VoiceSampleResult(
            path: result.path,
            durationMs: result.durationMs,
            sampleRate: result.sampleRate,
            rms: result.rms,
            peak: result.peak,
            silenceRatio: result.silenceRatio,
            clippingRatio: result.clippingRatio,
            voicedFrameRatio: result.voicedFrameRatio,
            energyVariance: result.energyVariance,
            isClear: true,
            isReal: true,
            qualityScore: result.qualityScore,
            message: 'Voice sample accepted (borderline quality).',
            fingerprint: fp,
          );
        }
      }
      return result;
    } on PlatformException catch (e) {
      return VoiceSampleResult(
        path: '',
        durationMs: 0,
        sampleRate: 16000,
        rms: 0,
        peak: 0,
        silenceRatio: 1,
        clippingRatio: 0,
        voicedFrameRatio: 0,
        energyVariance: 0,
        isClear: false,
        isReal: false,
        qualityScore: 0,
        message: e.message ?? e.code,
      );
    } catch (e) {
      return VoiceSampleResult(
        path: '',
        durationMs: 0,
        sampleRate: 16000,
        rms: 0,
        peak: 0,
        silenceRatio: 1,
        clippingRatio: 0,
        voicedFrameRatio: 0,
        energyVariance: 0,
        isClear: false,
        isReal: false,
        qualityScore: 0,
        message: 'Voice capture failed: $e',
      );
    } finally {
      _busy = false;
      notifyListeners();
    }
  }

  Future<List<double>?> extractFingerprint(String path) async {
    if (path.isEmpty) return null;
    try {
      final raw = await _channel.invokeMethod<dynamic>('extractVoiceFingerprint', {
        'path': path,
      });
      if (raw is! List) return null;
      final values = raw.map((e) => (e as num).toDouble()).toList();
      if (values.isEmpty) return null;
      return values;
    } catch (_) {
      return null;
    }
  }

  Future<double> compareFingerprints(List<double> a, List<double> b) async {
    if (a.isEmpty || b.isEmpty) return 0.0;
    try {
      final raw = await _channel.invokeMethod<dynamic>('compareVoiceFingerprints', {
        'a': a,
        'b': b,
      });
      return (raw as num?)?.toDouble() ?? 0.0;
    } catch (_) {
      return _cosineSimilarityFallback(a, b);
    }
  }

  /// Completes enrollment from accepted sample fingerprints.
  Future<void> enrollWithFingerprints(List<List<double>> fingerprints) async {
    if (fingerprints.isEmpty) {
      throw Exception('No fingerprints provided');
    }
    final averaged = _averageFingerprints(fingerprints);
    final normalized = _l2Normalize(averaged);
    final prefs = await SharedPreferences.getInstance();
    _fingerprint = normalized;
    _enrolled = true;
    _enabled = true;
    _enrolledAt = DateTime.now();
    _lastVerifiedAt = DateTime.now();
    _enrolledSampleCount = fingerprints.length;
    await prefs.setBool(_kEnrolled, true);
    await prefs.setBool(_kEnabled, true);
    await prefs.setString(_kFingerprint, jsonEncode(_fingerprint));
    await prefs.setString(_kEnrolledAt, _enrolledAt!.toIso8601String());
    await prefs.setInt(_kSampleCount, _enrolledSampleCount);
    notifyListeners();
  }

  void markSessionVerified() {
    _lastVerifiedAt = DateTime.now();
    notifyListeners();
  }

  void clearSessionVerification() {
    _lastVerifiedAt = null;
    notifyListeners();
  }

  /// Captures a sample and verifies it against the enrolled fingerprint.
  Future<VoiceVerifyResult> verifyCurrentSpeaker({
    int durationMs = verifyRecordMs,
  }) async {
    if (!isVoiceLockActive) {
      return const VoiceVerifyResult(
        matched: true,
        similarity: 1.0,
        threshold: 0.0,
        message: 'Voice lock not active',
      );
    }

    final sample = await captureSample(
      durationMs: durationMs,
      fileName: 'voice_verify_${DateTime.now().millisecondsSinceEpoch}.wav',
    );

    // Cleanup sample file (best-effort)
    unawaited(_deleteSampleFile(sample.path));

    if (!sample.accepted || sample.fingerprint == null) {
      return VoiceVerifyResult(
        matched: false,
        similarity: 0.0,
        threshold: _threshold,
        message: sample.message.isNotEmpty
            ? sample.message
            : 'Voice sample was not clear enough to verify.',
        sample: sample,
      );
    }

    final similarity = await compareFingerprints(sample.fingerprint!, _fingerprint);
    final matched = similarity >= _threshold;
    if (matched) {
      _lastVerifiedAt = DateTime.now();
      notifyListeners();
    }
    return VoiceVerifyResult(
      matched: matched,
      similarity: similarity,
      threshold: _threshold,
      message: matched
          ? 'Voice verified.'
          : 'Voice does not match enrolled speaker.',
      sample: sample,
    );
  }

  /// Quick check used by DoomService. Returns true when command should proceed.
  /// If voice lock is inactive, always returns true.
  Future<bool> verifyCommandAllowed({bool speakOnFail = false}) async {
    if (!isVoiceLockActive) return true;
    final result = await verifyCurrentSpeaker();
    return result.matched;
  }

  Future<void> clearEnrollment() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.remove(_kEnrolled);
    await prefs.remove(_kFingerprint);
    await prefs.remove(_kEnrolledAt);
    await prefs.remove(_kSampleCount);
    _enrolled = false;
    _fingerprint = const [];
    _enrolledAt = null;
    _lastVerifiedAt = null;
    _enrolledSampleCount = 0;
    notifyListeners();
  }

  Future<void> _deleteSampleFile(String path) async {
    if (path.isEmpty) return;
    try {
      await _channel.invokeMethod<dynamic>('deleteVoiceSample', {'path': path});
    } catch (_) {}
  }

  List<double> _decodeFingerprint(String? raw) {
    if (raw == null || raw.isEmpty) return const [];
    try {
      final decoded = jsonDecode(raw);
      if (decoded is! List) return const [];
      return decoded.map((e) => (e as num).toDouble()).toList();
    } catch (_) {
      return const [];
    }
  }

  List<double> _averageFingerprints(List<List<double>> fingerprints) {
    if (fingerprints.isEmpty) return const [];
    final length = fingerprints.first.length;
    final sums = List<double>.filled(length, 0.0);
    int count = 0;
    for (final fp in fingerprints) {
      if (fp.length != length) continue;
      for (int i = 0; i < length; i++) {
        sums[i] += fp[i];
      }
      count++;
    }
    if (count == 0) return fingerprints.first;
    return sums.map((v) => v / count).toList();
  }

  List<double> _l2Normalize(List<double> values) {
    double norm = 0.0;
    for (final v in values) {
      norm += v * v;
    }
    norm = sqrt(norm);
    if (norm <= 1e-9) return values;
    return values.map((v) => v / norm).toList();
  }

  double _cosineSimilarityFallback(List<double> a, List<double> b) {
    if (a.isEmpty || b.isEmpty || a.length != b.length) return 0.0;
    double dot = 0.0;
    double na = 0.0;
    double nb = 0.0;
    for (int i = 0; i < a.length; i++) {
      dot += a[i] * b[i];
      na += a[i] * a[i];
      nb += b[i] * b[i];
    }
    final denom = sqrt(na) * sqrt(nb);
    if (denom <= 1e-9) return 0.0;
    final cosine = dot / denom;
    return ((cosine + 1.0) / 2.0).clamp(0.0, 1.0).toDouble();
  }
}
