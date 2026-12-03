import { common } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { asset } from '@kit.AssetStoreKit';
import { util } from '@kit.ArkTS';
import { hilog } from '@kit.PerformanceAnalysisKit';

const DOMAIN: number = 0x0001;
const TAG: string = 'ApiKeyStore';
const PREF_FALLBACK: string = 'live_translate_api_keys_fallback';
const KEY_API_LIST: string = 'api_key_list';
const ASSET_ALIAS: string = 'com.livetranslate.app.gemini_api_keys';

export class ApiKeyEntry {
  readonly name: string;
  readonly key: string;

  constructor(name: string, key: string) {
    this.name = name.trim().substring(0, 40);
    this.key = key.trim();
  }

  displayLabel(indexOneBased: number, defaultPrefix: string = 'Key'): string {
    if (this.name.length > 0) {
      return this.name;
    }
    return `${defaultPrefix} ${indexOneBased}`;
  }
}

interface SerializedApiKeyItem {
  name: string;
  key: string;
}

interface ParsedEntryCandidate {
  name?: string;
  key?: string;
}

export class ApiKeyStore {
  static readonly MAX_KEYS: number = 10;
  private static instance: ApiKeyStore | null = null;

  private fallbackPrefs: preferences.Preferences | null = null;
  private cachedEntries: Array<ApiKeyEntry> = [];
  private activeIndex: number = 0;

  static getInstance(): ApiKeyStore {
    if (ApiKeyStore.instance === null) {
      ApiKeyStore.instance = new ApiKeyStore();
    }
    return ApiKeyStore.instance;
  }

  async init(context: common.Context): Promise<void> {
    if (this.fallbackPrefs === null) {
      try {
        this.fallbackPrefs = await preferences.getPreferences(context, PREF_FALLBACK);
      } catch (err) {
        hilog.error(DOMAIN, TAG, 'init fallback prefs failed: %{public}s', String(err));
      }
    }
    this.cachedEntries = this.loadEntries();
    this.clampActiveIndex();
  }

  getEntries(): Array<ApiKeyEntry> {
    const out: Array<ApiKeyEntry> = [];
    for (let i = 0; i < this.cachedEntries.length; i++) {
      const e = this.cachedEntries[i];
      out.push(new ApiKeyEntry(e.name, e.key));
    }
    return out;
  }

  setEntries(entries: Array<ApiKeyEntry>): void {
    const cleaned: Array<ApiKeyEntry> = [];
    for (let i = 0; i < entries.length && cleaned.length < ApiKeyStore.MAX_KEYS; i++) {
      const trimmedKey = entries[i].key.trim();
      if (trimmedKey.length > 0) {
        cleaned.push(new ApiKeyEntry(entries[i].name, trimmedKey));
      }
    }
    this.cachedEntries = cleaned;
    this.clampActiveIndex();
    this.persistEntries(cleaned);
  }

  getApiKeys(): Array<string> {
    const out: Array<string> = [];
    for (let i = 0; i < this.cachedEntries.length; i++) {
      out.push(this.cachedEntries[i].key);
    }
    return out;
  }

  setApiKeys(keys: Array<string>): void {
    const nameMap: Map<string, string> = new Map<string, string>();
    for (let i = 0; i < this.cachedEntries.length; i++) {
      nameMap.set(this.cachedEntries[i].key, this.cachedEntries[i].name);
    }
    const next: Array<ApiKeyEntry> = [];
    for (let i = 0; i < keys.length && next.length < ApiKeyStore.MAX_KEYS; i++) {
      const k = keys[i].trim();
      if (k.length > 0) {
        const existingName = nameMap.get(k) ?? '';
        next.push(new ApiKeyEntry(existingName, k));
      }
    }
    this.setEntries(next);
  }

  hasApiKey(): boolean {
    return this.cachedEntries.length > 0;
  }

  activeKey(): string {
    if (this.cachedEntries.length === 0) {
      return '';
    }
    this.clampActiveIndex();
    return this.cachedEntries[this.activeIndex].key;
  }

  displayNameForKey(key: string, defaultPrefix: string = 'Key'): string {
    for (let i = 0; i < this.cachedEntries.length; i++) {
      if (this.cachedEntries[i].key === key) {
        return this.cachedEntries[i].displayLabel(i + 1, defaultPrefix);
      }
    }
    return defaultPrefix;
  }

  failoverFrom(failed: string): string | null {
    if (this.cachedEntries.length < 2) {
      return null;
    }
    let failedIdx = -1;
    for (let i = 0; i < this.cachedEntries.length; i++) {
      if (this.cachedEntries[i].key === failed) {
        failedIdx = i;
        break;
      }
    }
    let nextIdx: number;
    if (failedIdx >= 0) {
      nextIdx = (failedIdx + 1) % this.cachedEntries.length;
    } else {
      this.clampActiveIndex();
      nextIdx = this.activeIndex;
    }
    this.activeIndex = nextIdx;
    return this.cachedEntries[nextIdx].key;
  }

  private clampActiveIndex(): void {
    if (this.cachedEntries.length === 0) {
      this.activeIndex = 0;
      return;
    }
    if (this.activeIndex < 0) {
      this.activeIndex = 0;
    } else if (this.activeIndex >= this.cachedEntries.length) {
      this.activeIndex = this.cachedEntries.length - 1;
    }
  }

  private loadEntries(): Array<ApiKeyEntry> {
    const fromAsset = this.readFromAsset();
    if (fromAsset !== null) {
      return fromAsset;
    }
    return this.readFromFallback();
  }

  private persistEntries(entries: Array<ApiKeyEntry>): void {
    const payload: Array<SerializedApiKeyItem> = [];
    for (let i = 0; i < entries.length; i++) {
      const row: SerializedApiKeyItem = {
        name: entries[i].name,
        key: entries[i].key
      };
      payload.push(row);
    }
    const serialized = JSON.stringify(payload);
    const savedInAsset = this.writeToAsset(serialized);
    if (savedInAsset) {
      this.clearFallback();
    } else {
      this.writeToFallback(serialized);
    }
  }

  private readFromAsset(): Array<ApiKeyEntry> | null {
    try {
      const query: asset.AssetMap = new Map<asset.Tag, asset.Value>();
      query.set(asset.Tag.ALIAS, this.stringToBytes(ASSET_ALIAS));
      query.set(asset.Tag.RETURN_TYPE, asset.ReturnType.ALL);
      const results: Array<asset.AssetMap> = asset.querySync(query);
      if (results.length === 0) {
        return null;
      }
      const secretVal = results[0].get(asset.Tag.SECRET);
      if (secretVal === undefined || !(secretVal instanceof Uint8Array)) {
        return null;
      }
      const raw = this.bytesToString(secretVal);
      return this.parseEntryList(raw);
    } catch (_err) {
      return null;
    }
  }

  private writeToAsset(serialized: string): boolean {
    try {
      const secretBytes = this.stringToBytes(serialized);
      // AssetStoreKit enforces a 1024-byte limit on SECRET.
      if (secretBytes.byteLength === 0 || secretBytes.byteLength > 1000) {
        this.removeFromAsset();
        return false;
      }
      this.removeFromAsset();
      const attrs: asset.AssetMap = new Map<asset.Tag, asset.Value>();
      attrs.set(asset.Tag.ALIAS, this.stringToBytes(ASSET_ALIAS));
      attrs.set(asset.Tag.SECRET, secretBytes);
      attrs.set(asset.Tag.ACCESSIBILITY, asset.Accessibility.DEVICE_FIRST_UNLOCKED);
      asset.addSync(attrs);
      return true;
    } catch (err) {
      hilog.warn(DOMAIN, TAG, 'AssetStore unavailable, using private preferences: %{public}s', String(err));
      return false;
    }
  }

  private removeFromAsset(): void {
    try {
      const query: asset.AssetMap = new Map<asset.Tag, asset.Value>();
      query.set(asset.Tag.ALIAS, this.stringToBytes(ASSET_ALIAS));
      asset.removeSync(query);
    } catch (_err) {
    }
  }

  private readFromFallback(): Array<ApiKeyEntry> {
    const p = this.fallbackPrefs;
    if (p === null) {
      return [];
    }
    try {
      const raw = String(p.getSync(KEY_API_LIST, ''));
      return this.parseEntryList(raw);
    } catch (_err) {
      return [];
    }
  }

  private writeToFallback(serialized: string): void {
    const p = this.fallbackPrefs;
    if (p === null) {
      return;
    }
    try {
      p.putSync(KEY_API_LIST, serialized);
      p.flush();
    } catch (err) {
      hilog.error(DOMAIN, TAG, 'write fallback prefs failed: %{public}s', String(err));
    }
  }

  private clearFallback(): void {
    const p = this.fallbackPrefs;
    if (p === null) {
      return;
    }
    try {
      p.deleteSync(KEY_API_LIST);
      p.flush();
    } catch (_err) {
    }
  }

  private parseEntryList(raw: string): Array<ApiKeyEntry> {
    if (raw.trim().length === 0) {
      return [];
    }
    try {
      const parsed = JSON.parse(raw) as Array<string | ParsedEntryCandidate>;
      if (!Array.isArray(parsed)) {
        return [];
      }
      const cleaned: Array<ApiKeyEntry> = [];
      for (let i = 0; i < parsed.length && cleaned.length < ApiKeyStore.MAX_KEYS; i++) {
        const elem = parsed[i];
        if (typeof elem === 'string') {
          const legacyKey = elem.trim();
          if (legacyKey.length > 0) {
            cleaned.push(new ApiKeyEntry('', legacyKey));
          }
        } else if (elem !== null && typeof elem === 'object') {
          const obj = elem as ParsedEntryCandidate;
          const k = obj.key !== undefined ? String(obj.key).trim() : '';
          const n = obj.name !== undefined ? String(obj.name).trim() : '';
          if (k.length > 0) {
            cleaned.push(new ApiKeyEntry(n, k));
          }
        }
      }
      return cleaned;
    } catch (_err) {
      return [];
    }
  }

  private stringToBytes(value: string): Uint8Array {
    const encoder = util.TextEncoder.create('utf-8');
    return encoder.encodeInto(value);
  }

  private bytesToString(bytes: Uint8Array): string {
    const decoder = util.TextDecoder.create('utf-8');
    return decoder.decodeToString(bytes);
  }
}
