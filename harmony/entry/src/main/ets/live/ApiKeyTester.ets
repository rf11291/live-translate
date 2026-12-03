import { http } from '@kit.NetworkKit';
import { UserSettingsDefaults } from '../model/UserSettings';
import { AppStrings } from '../util/AppStrings';
import { LiveTranslateClient, SessionConfig } from './LiveTranslateClient';

export class ApiKeyTestOutcome {
  readonly ok: boolean;
  readonly firstTokenLatencyMs: number;
  readonly modelUsed: string;
  readonly errorMessage: string;

  constructor(ok: boolean, firstTokenLatencyMs: number, modelUsed: string, errorMessage: string) {
    this.ok = ok;
    this.firstTokenLatencyMs = firstTokenLatencyMs;
    this.modelUsed = modelUsed;
    this.errorMessage = errorMessage;
  }
}

interface ProbePartPayload {
  text: string;
}

interface ProbeContentPayload {
  parts: Array<ProbePartPayload>;
}

interface ProbeGenConfigPayload {
  maxOutputTokens: number;
}

interface ProbeEnvelopePayload {
  contents: Array<ProbeContentPayload>;
  generationConfig: ProbeGenConfigPayload;
}

interface ApiErrorDetail {
  code?: number | string;
  status?: string;
  message?: string;
}

interface ApiErrorEnvelope {
  error?: ApiErrorDetail;
}

export class ApiKeyTester {
  static readonly DEFAULT_TEST_MODEL: string = UserSettingsDefaults.TEST_MODEL_ID;
  private static readonly FALLBACK_MODELS_WHEN_DEFAULT: Array<string> = [
    'gemini-3.1-flash-lite',
    'gemini-4-hydrogen'
  ];

  private static readonly DEFAULT_REST_ORIGIN: string = 'https://generativelanguage.googleapis.com';

  private static candidateModelsFor(testModelId: string): Array<string> {
    let primary = testModelId.trim();
    if (primary.startsWith('models/')) {
      primary = primary.substring('models/'.length);
    }
    if (primary.length === 0) {
      primary = ApiKeyTester.DEFAULT_TEST_MODEL;
    }
    if (primary === ApiKeyTester.DEFAULT_TEST_MODEL) {
      const list: Array<string> = [primary];
      for (let i = 0; i < ApiKeyTester.FALLBACK_MODELS_WHEN_DEFAULT.length; i++) {
        list.push(ApiKeyTester.FALLBACK_MODELS_WHEN_DEFAULT[i]);
      }
      return list;
    }
    return [primary];
  }

  private static delayMs(ms: number): Promise<void> {
    return new Promise<void>((resolve) => {
      setTimeout(() => {
        resolve();
      }, ms);
    });
  }

  static async testApiKey(
    endpoint: string,
    apiKey: string,
    testModelId: string = ApiKeyTester.DEFAULT_TEST_MODEL,
    fallbackLiveModelId: string = UserSettingsDefaults.MODEL_ID,
    targetLanguageCode: string = UserSettingsDefaults.TARGET_LANGUAGE
  ): Promise<ApiKeyTestOutcome> {
    const trimmedKey = apiKey.trim();
    if (trimmedKey.length === 0) {
      return new ApiKeyTestOutcome(false, 0, '', AppStrings.get('client_error_api_key_empty'));
    }

    const origin = ApiKeyTester.resolveRestOrigin(endpoint);
    const payload = ApiKeyTester.buildMinimalProbePayload();
    const candidates = ApiKeyTester.candidateModelsFor(testModelId);

    let lastModelMissingErr = '';
    let allRoutesNotFound = true;

    for (let i = 0; i < candidates.length; i++) {
      const model = candidates[i];
      const url = `${origin}/v1beta/models/${model}:streamGenerateContent?alt=sse&key=${trimmedKey}`;
      let attempt = 0;
      let tryNextModel = false;

      while (attempt < 2) {
        attempt++;
        const client = http.createHttp();
        const startMs = Date.now();
        try {
          const response = await client.request(url, {
            method: http.RequestMethod.POST,
            extraData: payload,
            connectTimeout: 15000,
            readTimeout: 20000,
            expectDataType: http.HttpDataType.STRING,
            header: {
              'Content-Type': 'application/json',
              'Accept': 'text/event-stream'
            }
          });
          const elapsedMs = Math.max(1, Date.now() - startMs);
          const code = response.responseCode;
          const body = typeof response.result === 'string' ? response.result : '';

          if (code >= 200 && code < 300) {
            allRoutesNotFound = false;
            const streamErr = ApiKeyTester.parseErrorFromSseOrJson(body);
            if (streamErr.length > 0) {
              return new ApiKeyTestOutcome(false, 0, model, streamErr);
            }
            return new ApiKeyTestOutcome(true, elapsedMs, model, '');
          }

          const errMsg = ApiKeyTester.extractApiErrorMessage(code, body);
          if (code === 503 && attempt === 1) {
            allRoutesNotFound = false;
            await ApiKeyTester.delayMs(400);
            continue;
          }
          if (ApiKeyTester.isModelOrRouteUnavailable(code, body)) {
            if (!ApiKeyTester.isPureRouteNotFound(code, body)) {
              allRoutesNotFound = false;
            }
            lastModelMissingErr = errMsg;
            tryNextModel = true;
            break;
          }
          allRoutesNotFound = false;
          return new ApiKeyTestOutcome(false, 0, model, errMsg);
        } catch (err) {
          allRoutesNotFound = false;
          const msg = err instanceof Error ? err.message : String(err);
          return new ApiKeyTestOutcome(false, 0, model, msg.length > 0 ? msg : 'Network error');
        } finally {
          client.destroy();
        }
      }

      if (tryNextModel) {
        continue;
      }
    }

    if (allRoutesNotFound) {
      const wsClient = new LiveTranslateClient();
      const effectiveEndpoint = endpoint.trim().length > 0 ? endpoint.trim() : UserSettingsDefaults.ENDPOINT;
      const effectiveModel = fallbackLiveModelId.trim().length > 0
        ? fallbackLiveModelId.trim()
        : UserSettingsDefaults.MODEL_ID;
      const startMs = Date.now();
      const wsRes = await wsClient.testConnection(
        new SessionConfig(effectiveEndpoint, trimmedKey, effectiveModel, targetLanguageCode)
      );
      const elapsedMs = Math.max(1, Date.now() - startMs);
      if (wsRes.ok) {
        return new ApiKeyTestOutcome(true, elapsedMs, effectiveModel, '');
      }
      return new ApiKeyTestOutcome(false, 0, effectiveModel, wsRes.message);
    }

    return new ApiKeyTestOutcome(
      false,
      0,
      '',
      lastModelMissingErr.length > 0 ? lastModelMissingErr : AppStrings.get('settings_test_hint')
    );
  }

  private static buildMinimalProbePayload(): string {
    const envelope: ProbeEnvelopePayload = {
      contents: [
        {
          parts: [{ text: '1' }]
        }
      ],
      generationConfig: {
        maxOutputTokens: 8
      }
    };
    return JSON.stringify(envelope);
  }

  static resolveRestOrigin(endpoint: string): string {
    let cleaned = endpoint.trim();
    while (cleaned.startsWith('"') || cleaned.startsWith('\'')) {
      cleaned = cleaned.substring(1);
    }
    while (cleaned.endsWith('"') || cleaned.endsWith('\'')) {
      cleaned = cleaned.substring(0, cleaned.length - 1);
    }
    if (cleaned.length === 0) {
      return ApiKeyTester.DEFAULT_REST_ORIGIN;
    }
    const qIdx = cleaned.indexOf('?');
    if (qIdx >= 0) {
      cleaned = cleaned.substring(0, qIdx);
    }
    const lower = cleaned.toLowerCase();
    if (lower.startsWith('wss://')) {
      cleaned = 'https://' + cleaned.substring('wss://'.length);
    } else if (lower.startsWith('ws://')) {
      cleaned = 'http://' + cleaned.substring('ws://'.length);
    } else if (!lower.startsWith('https://') && !lower.startsWith('http://')) {
      cleaned = 'https://' + cleaned;
    }

    const schemeEnd = cleaned.indexOf('://');
    const pathStart = schemeEnd >= 0 ? cleaned.indexOf('/', schemeEnd + 3) : -1;
    if (pathStart < 0) {
      return cleaned.endsWith('/') ? cleaned.substring(0, cleaned.length - 1) : cleaned;
    }
    const authority = cleaned.substring(0, pathStart);
    const path = cleaned.substring(pathStart);
    const pathLower = path.toLowerCase();
    const markers: Array<string> = ['/ws/', '/v1beta/', '/v1alpha/', '/v1/'];
    let earliestCut = -1;
    for (let i = 0; i < markers.length; i++) {
      const idx = pathLower.indexOf(markers[i]);
      if (idx >= 0 && (earliestCut < 0 || idx < earliestCut)) {
        earliestCut = idx;
      }
    }
    let basePath = path;
    if (earliestCut >= 0) {
      basePath = path.substring(0, earliestCut);
    } else if (pathLower.endsWith('/ws')) {
      basePath = path.substring(0, path.length - 3);
    } else if (pathLower.endsWith('/v1beta')) {
      basePath = path.substring(0, path.length - 7);
    }
    while (basePath.endsWith('/')) {
      basePath = basePath.substring(0, basePath.length - 1);
    }
    return basePath.length === 0 ? authority : `${authority}${basePath}`;
  }

  private static parseErrorFromSseOrJson(body: string): string {
    const trimmed = body.trim();
    if (trimmed.length === 0) {
      return '';
    }
    const lines = trimmed.split('\n');
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (line.startsWith('data:')) {
        const jsonPart = line.substring('data:'.length).trim();
        const parsed = ApiKeyTester.tryParseErrorJson(jsonPart);
        if (parsed.length > 0) {
          return parsed;
        }
      }
    }
    return ApiKeyTester.tryParseErrorJson(trimmed);
  }

  private static tryParseErrorJson(raw: string): string {
    if (raw.length === 0 || raw === '[DONE]') {
      return '';
    }
    try {
      if (raw.startsWith('[')) {
        const arr = JSON.parse(raw) as Array<ApiErrorEnvelope>;
        if (Array.isArray(arr) && arr.length > 0 && arr[0].error !== undefined) {
          return ApiKeyTester.formatErrorDetail(arr[0].error);
        }
      } else if (raw.startsWith('{')) {
        const obj = JSON.parse(raw) as ApiErrorEnvelope;
        if (obj.error !== undefined) {
          return ApiKeyTester.formatErrorDetail(obj.error);
        }
      }
    } catch (_err) {
    }
    return '';
  }

  private static extractApiErrorMessage(httpCode: number, rawBody: string): string {
    const parsed = ApiKeyTester.parseErrorFromSseOrJson(rawBody);
    if (parsed.length > 0) {
      return parsed;
    }
    const compact = rawBody.trim().replace(/\s+/g, ' ').substring(0, 140);
    return compact.length > 0 ? `HTTP ${httpCode} · ${compact}` : `HTTP ${httpCode}`;
  }

  private static formatErrorDetail(err: ApiErrorDetail): string {
    let out = '';
    if (err.code !== undefined) {
      out += `[${err.code}] `;
    }
    if (err.status !== undefined && err.status.trim().length > 0) {
      out += `${err.status}: `;
    }
    out += err.message !== undefined && err.message.trim().length > 0 ? err.message : 'API error';
    return out;
  }

  private static isModelOrRouteUnavailable(httpCode: number, body: string): boolean {
    if (httpCode === 404 || httpCode === 405) {
      return true;
    }
    if (httpCode === 400) {
      const lower = body.toLowerCase();
      return lower.indexOf('not found') >= 0 ||
        lower.indexOf('not supported') >= 0 ||
        lower.indexOf('unknown model') >= 0 ||
        lower.indexOf('model is not') >= 0;
    }
    return false;
  }

  private static isPureRouteNotFound(httpCode: number, body: string): boolean {
    if (httpCode !== 404 && httpCode !== 405) {
      return false;
    }
    return body.toLowerCase().indexOf('models/') < 0;
  }
}
