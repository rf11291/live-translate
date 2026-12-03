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
  static readonly MAX_KEYS: number = 50;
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
    const cleaned = ApiKeyStore.cleanEntries(entries);
    this.cachedEntries = cleaned;
    this.clampActiveIndex();
    this.persistEntries(cleaned);
  }

  static cleanEntries(entries: Array<ApiKeyEntry>): Array<ApiKeyEntry> {
    const map: Map<string, ApiKeyEntry> = new Map<string, ApiKeyEntry>();
    for (let i = 0; i < entries.length; i++) {
      const k = entries[i].key.trim();
      if (k.length === 0) {
        continue;
      }
      const n = entries[i].name.trim().substring(0, 40);
      const prev = map.get(k);
      if (prev === undefined) {
        if (map.size < ApiKeyStore.MAX_KEYS) {
          map.set(k, new ApiKeyEntry(n, k));
        }
      } else if (prev.name.length === 0 && n.length > 0) {
        map.set(k, new ApiKeyEntry(n, k));
      }
    }
    const out: Array<ApiKeyEntry> = [];
    map.forEach((val: ApiKeyEntry) => {
      out.push(val);
    });
    return out;
  }

  static mergeEntries(
    existing: Array<ApiKeyEntry>,
    incoming: Array<ApiKeyEntry>,
    replaceAll: boolean
  ): Array<ApiKeyEntry> {
    if (replaceAll) {
      return ApiKeyStore.cleanEntries(incoming);
    }
    const merged: Map<string, ApiKeyEntry> = new Map<string, ApiKeyEntry>();
    const cleanOld = ApiKeyStore.cleanEntries(existing);
    for (let i = 0; i < cleanOld.length; i++) {
      merged.set(cleanOld[i].key, cleanOld[i]);
    }
    const cleanNew = ApiKeyStore.cleanEntries(incoming);
    for (let i = 0; i < cleanNew.length; i++) {
      const inc = cleanNew[i];
      const prev = merged.get(inc.key);
      if (prev !== undefined) {
        const nextName = inc.name.length > 0 ? inc.name : prev.name;
        merged.set(inc.key, new ApiKeyEntry(nextName, inc.key));
      } else if (merged.size < ApiKeyStore.MAX_KEYS) {
        merged.set(inc.key, inc);
      }
    }
    const out: Array<ApiKeyEntry> = [];
    merged.forEach((val: ApiKeyEntry) => {
      out.push(val);
    });
    return out;
  }

  static formatBatchLines(entries: Array<ApiKeyEntry>): string {
    const cleaned = ApiKeyStore.cleanEntries(entries);
    const lines: Array<string> = [];
    for (let i = 0; i < cleaned.length; i++) {
      const e = cleaned[i];
      lines.push(e.name.length > 0 ? `${e.name}: ${e.key}` : e.key);
    }
    return lines.join('\n');
  }

  static formatBatchJson(entries: Array<ApiKeyEntry>): string {
    const cleaned = ApiKeyStore.cleanEntries(entries);
    const payload: Array<SerializedApiKeyItem> = [];
    for (let i = 0; i < cleaned.length; i++) {
      const row: SerializedApiKeyItem = {
        name: cleaned[i].name,
        key: cleaned[i].key
      };
      payload.push(row);
    }
    return JSON.stringify(payload);
  }

  static parseBatchInput(raw: string): Array<ApiKeyEntry> {
    const trimmed = raw.trim();
    if (trimmed.length === 0) {
      return [];
    }
    if (trimmed.startsWith('[')) {
      const fromJson = ApiKeyStore.parseEntryJsonStatic(trimmed);
      if (fromJson.length > 0) {
        return ApiKeyStore.cleanEntries(fromJson);
      }
    }
    const lines = trimmed.split(/\r?\n/);
    const out: Array<ApiKeyEntry> = [];
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (line.length === 0 || line.startsWith('#') || line.startsWith('//')) {
        continue;
      }
      const parsed = ApiKeyStore.parseSingleBatchLine(line);
      if (parsed !== null && parsed.key.length > 0) {
        out.push(parsed);
      }
    }
    return ApiKeyStore.cleanEntries(out);
  }

  private static stripOuterQuotes(s: string): string {
    let out = s.trim();
    while (out.startsWith('"') || out.startsWith('\'')) {
      out = out.substring(1);
    }
    while (out.endsWith('"') || out.endsWith('\'')) {
      out = out.substring(0, out.length - 1);
    }
    return out.trim();
  }

  private static parseSingleBatchLine(line: string): ApiKeyEntry | null {
    const hashIdx = line.indexOf(' #');
    if (hashIdx > 0) {
      const left = ApiKeyStore.stripOuterQuotes(line.substring(0, hashIdx));
      const right = ApiKeyStore.stripOuterQuotes(line.substring(hashIdx + 2));
      if (ApiKeyStore.looksLikeApiKey(left)) {
        return new ApiKeyEntry(right, left);
      }
    }
    const delims = [':', '：', '=', ',', '，', '\t', '|'];
    let bestIdx = -1;
    for (let i = 0; i < delims.length; i++) {
      const idx = line.indexOf(delims[i]);
      if (idx >= 0 && (bestIdx < 0 || idx < bestIdx)) {
        bestIdx = idx;
      }
    }
    if (bestIdx < 0) {
      const cleanKey = ApiKeyStore.stripOuterQuotes(line);
      return cleanKey.length > 0 ? new ApiKeyEntry('', cleanKey) : null;
    }
    const left = ApiKeyStore.stripOuterQuotes(line.substring(0, bestIdx));
    const right = ApiKeyStore.stripOuterQuotes(line.substring(bestIdx + 1));
    if (left.length === 0 && right.length === 0) {
      return null;
    }
    if (right.length === 0) {
      return new ApiKeyEntry('', left);
    }
    if (left.length === 0) {
      return new ApiKeyEntry('', right);
    }
    const leftKey = ApiKeyStore.looksLikeApiKey(left);
    const rightKey = ApiKeyStore.looksLikeApiKey(right);
    if (rightKey && !leftKey) {
      return new ApiKeyEntry(left, right);
    }
    if (leftKey && !rightKey) {
      return new ApiKeyEntry(right, left);
    }
    return new ApiKeyEntry(left, right);
  }

  private static looksLikeApiKey(candidate: string): boolean {
    if (candidate.length < 16 || /\s/.test(candidate)) {
      return false;
    }
    if (candidate.startsWith('AIza')) {
      return true;
    }
    return candidate.length >= 24 && /^[A-Za-z0-9\-_.]+$/.test(candidate);
  }

  private static parseEntryJsonStatic(raw: string): Array<ApiKeyEntry> {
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
    return ApiKeyStore.parseEntryJsonStatic(raw);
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
