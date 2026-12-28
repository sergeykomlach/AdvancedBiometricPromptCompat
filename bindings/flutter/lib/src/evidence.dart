part of '../advanced_biometric_prompt.dart';

enum BehaviorVerdict { recognized, insufficientData, rejected }

enum BehaviorRisk { low, uncertain, elevated }

enum FingerSuitability { repeatable, unstable, insufficientData }

/// Supplemental only. Never grants access or extends a session.
final class BehaviorEvidence {
  const BehaviorEvidence._(this.verdict, this.risk, this.imitationRisk,
      this.suitability, this.quality);

  final BehaviorVerdict verdict;
  final BehaviorRisk? risk, imitationRisk;
  final FingerSuitability? suitability;
  final String? quality;
}

extension BehaviorEvidenceApi on Biometrics {
  Future<BehaviorEvidence?> takeChallengeEvidence() => _takeEvidence(false);
  Future<BehaviorEvidence?> takeContinuousEvidence() => _takeEvidence(true);

  Future<BehaviorEvidence?> _takeEvidence(bool continuous) async {
    final raw = await AdvancedBiometricPrompt._call(
        continuous ? 'takeContinuousEvidence' : 'takeChallengeEvidence',
        const BiometricRequest());
    if (const {
      'unavailable',
      'unsupportedHost',
      'hostUnavailable',
      'detached',
      'canceled',
      'busy'
    }.contains(raw['status'])) return null;
    if (raw['status'] != 'evidence' ||
        (continuous
            ? raw['quality'] != null ||
                raw['imitationRisk'] != null ||
                raw['suitability'] != null
            : raw['quality'] != 'NONE')) {
      _invalidResponse();
    }
    BehaviorRisk? risk(Object? value) => switch (value) {
          null => null,
          'LOW' => BehaviorRisk.low,
          'UNCERTAIN' => BehaviorRisk.uncertain,
          'ELEVATED' => BehaviorRisk.elevated,
          _ => _invalidResponse(),
        };
    return BehaviorEvidence._(
        switch (raw['verdict']) {
          'RECOGNIZED' => BehaviorVerdict.recognized,
          'INSUFFICIENT_DATA' => BehaviorVerdict.insufficientData,
          'REJECTED' => BehaviorVerdict.rejected,
          _ => _invalidResponse(),
        },
        risk(raw['risk']),
        risk(raw['imitationRisk']),
        switch (raw['suitability']) {
          null => null,
          'REPEATABLE' => FingerSuitability.repeatable,
          'UNSTABLE' => FingerSuitability.unstable,
          'INSUFFICIENT_DATA' => FingerSuitability.insufficientData,
          _ => _invalidResponse(),
        },
        raw['quality'] as String?);
  }
}
