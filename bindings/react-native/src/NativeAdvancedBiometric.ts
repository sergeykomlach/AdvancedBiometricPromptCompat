import type {TurboModule} from 'react-native';
import {TurboModuleRegistry} from 'react-native';

export type Options = {
  type?: string;
  api?: string;
  provider?: string;
  confirmation?: string;
  title?: string;
  subtitle?: string;
  description?: string;
  strength?: string;
  confirmationRequired?: boolean;
  allowDeviceCredential?: boolean;
  behaviorMode?: string;
  voicePhrase?: string;
  fallbacks?: ReadonlyArray<string>;
};

export type Result = {
  status: string;
  verdict?: string;
  risk?: string;
  imitationRisk?: string;
  suitability?: string;
  quality?: string;
  factors?: ReadonlyArray<{type?: string; reason?: string; source?: string}>;
  index?: number;
  available?: boolean;
  readyForUsage?: boolean;
  readyForEnroll?: boolean;
  routes?: ReadonlyArray<string>;
};

export interface Spec extends TurboModule {
  call(method: string, options: Options): Promise<Result>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('AdvancedBiometric');
