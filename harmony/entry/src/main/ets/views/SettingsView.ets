import { common, Want } from '@kit.AbilityKit';
import { LengthMetrics, SubHeader } from '@kit.ArkUI';
import {
  HdsNavigation,
  HdsNavigationTitleMode,
  ScrollEffectType,
  hdsMaterial
} from '@kit.UIDesignKit';
import { ApiKeyEntry, ApiKeyStore } from '../data/ApiKeyStore';
import { SupportedLanguages } from '../model/SupportedLanguages';
import { UserSettings, UserSettingsDefaults } from '../model/UserSettings';
import { ApiKeyTester } from '../live/ApiKeyTester';
import { AppStrings } from '../util/AppStrings';

enum RowTestState {
  IDLE = 0,
  TESTING = 1,
  SUCCESS = 2,
  FAILURE = 3
}

class KeyDraftItem {
  readonly id: number;
  name: string;
  value: string;
  status: RowTestState;
  latencyMs: number;
  modelUsed: string;
  errorText: string;

  constructor(
    id: number,
    name: string,
    value: string,
    status: RowTestState = RowTestState.IDLE,
    latencyMs: number = 0,
    modelUsed: string = '',
    errorText: string = ''
  ) {
    this.id = id;
    this.name = name;
    this.value = value;
    this.status = status;
    this.latencyMs = latencyMs;
    this.modelUsed = modelUsed;
    this.errorText = errorText;
  }

  clone(): KeyDraftItem {
    return new KeyDraftItem(
      this.id,
      this.name,
      this.value,
      this.status,
      this.latencyMs,
      this.modelUsed,
      this.errorText
    );
  }
}

@Component
export struct SettingsView {
  @Prop @Watch('onExternalSettingsChanged') settings: UserSettings = new UserSettings();
  @Prop appVersion: string = '0.4.6';
  @Prop widthBreakpoint: WidthBreakpoint = WidthBreakpoint.WIDTH_SM;
  @Prop bottomClearanceVp: number = 108;

  onUpdateSettings: (mutator: (draft: UserSettings) => void) => void = () => {};
  onResetAppearance: () => void = () => {};

  @State private endpointText: string = UserSettingsDefaults.ENDPOINT;
  @State private modelText: string = UserSettingsDefaults.MODEL_ID;
  @State private localFontSizeFp: number = UserSettingsDefaults.FONT_SIZE_FP;
  @State private localBgAlphaPct: number = Math.round(UserSettingsDefaults.BACKGROUND_ALPHA * 100);
  @State private localVoiceVolumePct: number = Math.round(UserSettingsDefaults.TRANSLATED_VOLUME * 100);
  @State private keyItems: Array<KeyDraftItem> = [];
  @State private revealKeys: boolean = false;
  @State private testing: boolean = false;
  @State private testResult: string = '';
  @State private keyRevision: number = 0;

  private readonly scroller: Scroller = new Scroller();
  private readonly apiKeyStore: ApiKeyStore = ApiKeyStore.getInstance();
  private nextKeyId: number = 1;
  private settingsDebounceTimer: number = -1;

  private horizontalMargin(): number {
    if (this.widthBreakpoint >= WidthBreakpoint.WIDTH_LG) {
      return 32;
    }
    if (this.widthBreakpoint === WidthBreakpoint.WIDTH_MD) {
      return 24;
    }
    return 16;
  }

  private contentMaxWidth(): number {
    if (this.widthBreakpoint >= WidthBreakpoint.WIDTH_LG) {
      return 720;
    }
    return 640;
  }

  aboutToAppear(): void {
    this.syncLocalFromSettings();
    this.loadKeyDrafts();
  }

  aboutToDisappear(): void {
    if (this.settingsDebounceTimer !== -1) {
      clearTimeout(this.settingsDebounceTimer);
      this.settingsDebounceTimer = -1;
    }
  }

  private onExternalSettingsChanged(): void {
    if (this.settingsDebounceTimer === -1) {
      this.syncLocalFromSettings();
    }
  }

  private syncLocalFromSettings(): void {
    this.endpointText = this.settings.endpoint;
    this.modelText = this.settings.modelId;
    this.localFontSizeFp = Math.round(this.settings.fontSizeFp);
    this.localBgAlphaPct = Math.round(this.settings.backgroundAlpha * 100);
    this.localVoiceVolumePct = Math.round(this.settings.translatedVolume * 100);
  }

  private scheduleDebouncedSettingsSync(delayMs: number = 100): void {
    if (this.settingsDebounceTimer !== -1) {
      clearTimeout(this.settingsDebounceTimer);
    }
    this.settingsDebounceTimer = setTimeout(() => {
      this.settingsDebounceTimer = -1;
      const endpoint = this.endpointText.trim();
      const model = this.modelText.trim();
      const fontFp = this.localFontSizeFp;
      const bgAlpha = this.localBgAlphaPct / 100;
      const vol = this.localVoiceVolumePct / 100;
      this.onUpdateSettings((draft: UserSettings) => {
        draft.endpoint = endpoint;
        draft.modelId = model;
        draft.fontSizeFp = fontFp;
        draft.backgroundAlpha = bgAlpha;
        draft.translatedVolume = vol;
      });
    }, delayMs);
  }

  private flushDebouncedSettingsSyncNow(): void {
    if (this.settingsDebounceTimer !== -1) {
      clearTimeout(this.settingsDebounceTimer);
      this.settingsDebounceTimer = -1;
      const endpoint = this.endpointText.trim();
      const model = this.modelText.trim();
      const fontFp = this.localFontSizeFp;
      const bgAlpha = this.localBgAlphaPct / 100;
      const vol = this.localVoiceVolumePct / 100;
      this.onUpdateSettings((draft: UserSettings) => {
        draft.endpoint = endpoint;
        draft.modelId = model;
        draft.fontSizeFp = fontFp;
        draft.backgroundAlpha = bgAlpha;
        draft.translatedVolume = vol;
      });
    }
  }

  private loadKeyDrafts(): void {
    const saved = this.apiKeyStore.getEntries();
    const list: Array<KeyDraftItem> = [];
    if (saved.length === 0) {
      list.push(new KeyDraftItem(this.nextKeyId++, '', ''));
    } else {
      for (let i = 0; i < saved.length; i++) {
        list.push(new KeyDraftItem(this.nextKeyId++, saved[i].name, saved[i].key));
      }
    }
    this.keyItems = list;
  }

  private addKeyField(): void {
    if (this.keyItems.length >= ApiKeyStore.MAX_KEYS) {
      return;
    }
    const copy: Array<KeyDraftItem> = [];
    for (let i = 0; i < this.keyItems.length; i++) {
      copy.push(this.keyItems[i].clone());
    }
    copy.push(new KeyDraftItem(this.nextKeyId++, '', ''));
    this.keyItems = copy;
  }

  private removeOrClearKeyField(rowId: number): void {
    if (this.keyItems.length <= 1) {
      const first = this.keyItems.length === 1 ? this.keyItems[0].id : this.nextKeyId++;
      this.keyItems = [new KeyDraftItem(first, '', '')];
      this.keyRevision++;
      return;
    }
    const copy: Array<KeyDraftItem> = [];
    for (let i = 0; i < this.keyItems.length; i++) {
      if (this.keyItems[i].id !== rowId) {
        copy.push(this.keyItems[i].clone());
      }
    }
    this.keyItems = copy;
  }

  private updateKeyName(rowId: number, name: string): void {
    for (let i = 0; i < this.keyItems.length; i++) {
      if (this.keyItems[i].id === rowId) {
        this.keyItems[i].name = name;
        break;
      }
    }
  }

  private updateKeyValue(rowId: number, value: string): void {
    for (let i = 0; i < this.keyItems.length; i++) {
      if (this.keyItems[i].id === rowId) {
        this.keyItems[i].value = value;
        if (this.keyItems[i].status !== RowTestState.IDLE) {
          this.setRowState(rowId, RowTestState.IDLE, 0, '', '');
        }
        break;
      }
    }
  }

  private setRowState(
    rowId: number,
    status: RowTestState,
    latencyMs: number,
    modelUsed: string,
    errorText: string
  ): void {
    const copy: Array<KeyDraftItem> = [];
    for (let i = 0; i < this.keyItems.length; i++) {
      const cloned = this.keyItems[i].clone();
      if (cloned.id === rowId) {
        cloned.status = status;
        cloned.latencyMs = latencyMs;
        cloned.modelUsed = modelUsed;
        cloned.errorText = errorText;
      }
      copy.push(cloned);
    }
    this.keyItems = copy;
    this.keyRevision++;
  }

  private collectCleanedEntries(): Array<ApiKeyEntry> {
    const out: Array<ApiKeyEntry> = [];
    for (let i = 0; i < this.keyItems.length && out.length < ApiKeyStore.MAX_KEYS; i++) {
      const k = this.keyItems[i].value.trim();
      if (k.length > 0) {
        out.push(new ApiKeyEntry(this.keyItems[i].name, k));
      }
    }
    return out;
  }

  private filledKeyCount(): number {
    let count = 0;
    for (let i = 0; i < this.keyItems.length; i++) {
      if (this.keyItems[i].value.trim().length > 0) {
        count++;
      }
    }
    return count;
  }

  private saveKeysOnly(): void {
    this.flushDebouncedSettingsSyncNow();
    const cleaned = this.collectCleanedEntries();
    this.apiKeyStore.setEntries(cleaned);
    const rebuilt: Array<KeyDraftItem> = [];
    if (cleaned.length === 0) {
      rebuilt.push(new KeyDraftItem(this.nextKeyId++, '', ''));
    } else {
      for (let i = 0; i < cleaned.length; i++) {
        rebuilt.push(new KeyDraftItem(this.nextKeyId++, cleaned[i].name, cleaned[i].key));
      }
    }
    this.keyItems = rebuilt;
    this.keyRevision++;
    this.setTestResult(`✅ ${AppStrings.get('msg_key_saved')}`);
    this.showToast(AppStrings.get('msg_key_saved'));
  }

  private showToast(message: string): void {
    try {
      this.getUIContext().getPromptAction().openToast({ message: message }).catch(() => {});
    } catch (_err) {
    }
  }

  private setTestResult(msg: string): void {
    this.testResult = msg;
  }

  private async testSingleKey(rowId: number): Promise<void> {
    if (this.testing) {
      return;
    }
    this.flushDebouncedSettingsSyncNow();
    let index = -1;
    for (let i = 0; i < this.keyItems.length; i++) {
      if (this.keyItems[i].id === rowId) {
        index = i;
        break;
      }
    }
    if (index < 0) {
      return;
    }
    const item = this.keyItems[index];
    const trimmedKey = item.value.trim();
    const label = item.name.trim().length > 0
      ? item.name.trim()
      : AppStrings.format('settings_api_key_n', index + 1);

    if (trimmedKey.length === 0) {
      const emptyMsg = AppStrings.get('settings_test_key_empty_fail');
      this.setRowState(rowId, RowTestState.FAILURE, 0, '', emptyMsg);
      this.setTestResult(`❌ ${emptyMsg}`);
      return;
    }

    const validEntries = this.collectCleanedEntries();
    if (validEntries.length > 0) {
      this.apiKeyStore.setEntries(validEntries);
    }

    if (trimmedKey.length < 16) {
      const shortMsg = AppStrings.format('settings_test_key_too_short', label);
      this.setRowState(rowId, RowTestState.FAILURE, 0, '', shortMsg.replace(/^❌\s*/, ''));
      this.setTestResult(shortMsg);
      return;
    }

    this.testing = true;
    this.setRowState(rowId, RowTestState.TESTING, 0, '', '');
    this.setTestResult(AppStrings.format('settings_test_running_one', label));

    const endpoint = this.endpointText.trim().length > 0
      ? this.endpointText.trim()
      : UserSettingsDefaults.ENDPOINT;
    const modelId = this.modelText.trim().length > 0
      ? this.modelText.trim()
      : UserSettingsDefaults.MODEL_ID;
    const targetLang = SupportedLanguages.canonicalOrDefault(this.settings.targetLanguageCode);

    const outcome = await ApiKeyTester.testApiKey(endpoint, trimmedKey, modelId, targetLang);
    if (outcome.ok) {
      this.setRowState(rowId, RowTestState.SUCCESS, outcome.firstTokenLatencyMs, outcome.modelUsed, '');
      this.setTestResult(
        AppStrings.format('settings_test_key_ok', label, outcome.firstTokenLatencyMs, outcome.modelUsed)
      );
    } else {
      this.setRowState(rowId, RowTestState.FAILURE, 0, outcome.modelUsed, outcome.errorMessage);
      this.setTestResult(AppStrings.format('settings_test_key_fail', label, outcome.errorMessage));
    }
    this.testing = false;
  }

  private async saveAndTestConnection(): Promise<void> {
    if (this.testing) {
      return;
    }
    this.flushDebouncedSettingsSyncNow();
    const entries = this.collectCleanedEntries();
    if (entries.length === 0) {
      this.setTestResult(`❌ ${AppStrings.get('settings_test_key_empty_fail')}`);
      return;
    }

    this.testing = true;
    this.setTestResult(AppStrings.get('settings_test_running'));
    this.apiKeyStore.setEntries(entries);

    const normalized: Array<KeyDraftItem> = [];
    for (let i = 0; i < entries.length; i++) {
      normalized.push(new KeyDraftItem(this.nextKeyId++, entries[i].name, entries[i].key));
    }
    this.keyItems = normalized;
    this.keyRevision++;

    const endpoint = this.endpointText.trim().length > 0
      ? this.endpointText.trim()
      : UserSettingsDefaults.ENDPOINT;
    const modelId = this.modelText.trim().length > 0
      ? this.modelText.trim()
      : UserSettingsDefaults.MODEL_ID;
    const targetLang = SupportedLanguages.canonicalOrDefault(this.settings.targetLanguageCode);

    const lines: Array<string> = [];
    let okCount = 0;
    let totalLatency = 0;

    for (let i = 0; i < normalized.length; i++) {
      const n = i + 1;
      const row = normalized[i];
      const key = row.value.trim();
      const label = row.name.trim().length > 0
        ? row.name.trim()
        : AppStrings.format('settings_api_key_n', n);

      this.setRowState(row.id, RowTestState.TESTING, 0, '', '');
      this.setTestResult(AppStrings.format('settings_test_running_key', label, n, normalized.length));

      if (key.length < 16) {
        const shortMsg = AppStrings.format('settings_test_key_too_short', label);
        this.setRowState(row.id, RowTestState.FAILURE, 0, '', shortMsg.replace(/^❌\s*/, ''));
        lines.push(shortMsg);
        continue;
      }

      const result = await ApiKeyTester.testApiKey(endpoint, key, modelId, targetLang);
      if (result.ok) {
        okCount++;
        totalLatency += result.firstTokenLatencyMs;
        this.setRowState(row.id, RowTestState.SUCCESS, result.firstTokenLatencyMs, result.modelUsed, '');
        lines.push(
          AppStrings.format('settings_test_key_ok', label, result.firstTokenLatencyMs, result.modelUsed)
        );
      } else {
        this.setRowState(row.id, RowTestState.FAILURE, 0, result.modelUsed, result.errorMessage);
        lines.push(AppStrings.format('settings_test_key_fail', label, result.errorMessage));
      }
    }

    const avgLatency = okCount > 0 ? Math.round(totalLatency / okCount) : 0;
    let summary = '';
    if (okCount === normalized.length && normalized.length === 1) {
      summary = AppStrings.format('settings_test_one_ok', avgLatency);
    } else if (okCount === normalized.length) {
      summary = AppStrings.format('settings_test_all_ok', normalized.length, avgLatency);
    } else if (okCount > 0) {
      summary = AppStrings.format('settings_test_some_ok', okCount, normalized.length);
    } else {
      summary = AppStrings.get('settings_test_hint');
    }
    lines.push(summary);
    this.setTestResult(lines.join('\n'));
    this.testing = false;
  }

  private openAppPermissionSettings(): void {
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
      const want: Want = {
        bundleName: 'com.huawei.hmos.settings',
        abilityName: 'com.huawei.hmos.settings.MainAbility',
        uri: 'application_info_entry',
        parameters: {
          pushParams: context.abilityInfo.bundleName
        }
      };
      context.startAbility(want).catch((_err: Error) => {
      });
    } catch (_err) {
    }
  }

  private openGithubRepo(): void {
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext;
      const url = AppStrings.get('github_url');
      context.openLink(url, { appLinkingOnly: false }).catch((_err: Error) => {
      });
    } catch (_err) {
    }
  }

  private testResultColor(): ResourceColor {
    const hasOk = this.testResult.indexOf('✅') >= 0;
    const hasFail = this.testResult.indexOf('❌') >= 0;
    if (hasOk && !hasFail) {
      return $r('sys.color.confirm');
    }
    if (hasFail && !hasOk) {
      return $r('sys.color.warning');
    }
    return $r('sys.color.font_primary');
  }

  private previewBackdropColor(): string {
    const clamped = Math.max(0, Math.min(0.95, this.localBgAlphaPct / 100));
    const effective = this.settings.immersiveOverlay ? clamped * 0.82 : clamped;
    return `rgba(10, 12, 18, ${effective.toFixed(3)})`;
  }

  private normalizedModelId(): string {
    const trimmed = this.modelText.trim();
    return trimmed.startsWith('models/') ? trimmed.substring('models/'.length) : trimmed;
  }

  private selectPresetModel(preset: string): void {
    this.modelText = preset;
    this.onUpdateSettings((draft: UserSettings) => {
      draft.modelId = preset;
    });
  }

  @Builder
  private buildSubHeader(title: ResourceStr) {
    SubHeader({
      secondaryTitle: title,
      contentMargin: {
        start: LengthMetrics.vp(0),
        end: LengthMetrics.vp(0)
      },
      contentPadding: {
        start: LengthMetrics.vp(12),
        end: LengthMetrics.vp(12)
      }
    })
      .width('100%')
  }

  @Builder
  private buildFooterHint(text: ResourceStr) {
    Text(text)
      .width('100%')
      .fontSize($r('sys.float.Body_S'))
      .lineHeight(18)
      .fontColor($r('sys.color.font_tertiary'))
      .padding({ left: 12, right: 12, top: 8 })
  }

  build() {
    HdsNavigation() {
      List({ scroller: this.scroller, space: 8 }) {
        // ---- API Connection Group ----
        ListItemGroup({
          header: this.buildSubHeader($r('app.string.settings_api'))
        }) {
          ListItem() {
            Column({ space: 12 }) {
              Text($r('app.string.settings_api_desc'))
                .width('100%')
                .fontSize($r('sys.float.Body_S'))
                .lineHeight(18)
                .fontColor($r('sys.color.font_secondary'))

              Column({ space: 6 }) {
                Text($r('app.string.settings_endpoint'))
                  .fontSize($r('sys.float.Body_S'))
                  .fontColor($r('sys.color.font_secondary'))
                TextInput({ text: this.endpointText, placeholder: UserSettingsDefaults.ENDPOINT })
                  .width('100%')
                  .height(42)
                  .borderRadius($r('sys.float.corner_radius_level8'))
                  .backgroundColor($r('sys.color.comp_background_tertiary'))
                  .fontSize($r('sys.float.Body_M'))
                  .onChange((val: string) => {
                    this.endpointText = val;
                    this.scheduleDebouncedSettingsSync(200);
                  })
              }
              .width('100%')
              .alignItems(HorizontalAlign.Start)

              Column({ space: 8 }) {
                Text($r('app.string.settings_model_id'))
                  .fontSize($r('sys.float.Body_S'))
                  .fontColor($r('sys.color.font_secondary'))
                TextInput({ text: this.modelText, placeholder: UserSettingsDefaults.MODEL_ID })
                  .width('100%')
                  .height(42)
                  .borderRadius($r('sys.float.corner_radius_level8'))
                  .backgroundColor($r('sys.color.comp_background_tertiary'))
                  .fontSize($r('sys.float.Body_M'))
                  .onChange((val: string) => {
                    this.modelText = val;
                    this.scheduleDebouncedSettingsSync(200);
                  })

                Row({ space: 8 }) {
                  Button({ type: ButtonType.Capsule, stateEffect: true }) {
                    Text($r('app.string.settings_model_gemini4_badge'))
                      .fontSize($r('sys.float.Caption_M'))
                      .fontWeight(
                        this.normalizedModelId() === UserSettingsDefaults.MODEL_ID
                          ? FontWeight.Medium
                          : FontWeight.Regular
                      )
                      .fontColor(
                        this.normalizedModelId() === UserSettingsDefaults.MODEL_ID
                          ? $r('sys.color.font_on_primary')
                          : $r('sys.color.brand')
                      )
                      .maxLines(1)
                  }
                  .layoutWeight(1)
                  .height(32)
                  .buttonStyle(
                    this.normalizedModelId() === UserSettingsDefaults.MODEL_ID
                      ? ButtonStyleMode.EMPHASIZED
                      : ButtonStyleMode.NORMAL
                  )
                  .controlSize(ControlSize.SMALL)
                  .onClick(() => {
                    this.selectPresetModel(UserSettingsDefaults.MODEL_ID);
                  })

                  Button({ type: ButtonType.Capsule, stateEffect: true }) {
                    Text($r('app.string.settings_model_gemini35_badge'))
                      .fontSize($r('sys.float.Caption_M'))
                      .fontWeight(
                        this.normalizedModelId() === UserSettingsDefaults.LEGACY_MODEL_ID
                          ? FontWeight.Medium
                          : FontWeight.Regular
                      )
                      .fontColor(
                        this.normalizedModelId() === UserSettingsDefaults.LEGACY_MODEL_ID
                          ? $r('sys.color.font_on_primary')
                          : $r('sys.color.brand')
                      )
                      .maxLines(1)
                  }
                  .layoutWeight(1)
                  .height(32)
                  .buttonStyle(
                    this.normalizedModelId() === UserSettingsDefaults.LEGACY_MODEL_ID
                      ? ButtonStyleMode.EMPHASIZED
                      : ButtonStyleMode.NORMAL
                  )
                  .controlSize(ControlSize.SMALL)
                  .onClick(() => {
                    this.selectPresetModel(UserSettingsDefaults.LEGACY_MODEL_ID);
                  })
                }
                .width('100%')
              }
              .width('100%')
              .alignItems(HorizontalAlign.Start)

              Row({ space: 8 }) {
                Text(
                  AppStrings.format(
                    'settings_api_keys_section_title',
                    this.keyItems.length,
                    ApiKeyStore.MAX_KEYS
                  )
                )
                  .fontSize($r('sys.float.Body_M'))
                  .fontWeight(FontWeight.Medium)
                  .fontColor($r('sys.color.font_primary'))
                  .layoutWeight(1)

                Button({ type: ButtonType.Capsule, stateEffect: true }) {
                  Row({ space: 4 }) {
                    SymbolGlyph(this.revealKeys ? $r('sys.symbol.eye_slash') : $r('sys.symbol.eye'))
                      .fontSize(14)
                      .fontColor([$r('sys.color.brand')])
                    Text(this.revealKeys ? $r('app.string.settings_hide') : $r('app.string.settings_show'))
                      .fontSize($r('sys.float.Caption_M'))
                      .fontColor($r('sys.color.brand'))
                  }
                }
                .height(28)
                .padding({ left: 10, right: 10 })
                .buttonStyle(ButtonStyleMode.NORMAL)
                .controlSize(ControlSize.SMALL)
                .onClick(() => {
                  this.revealKeys = !this.revealKeys;
                })
              }
              .width('100%')
              .alignItems(VerticalAlign.Center)

              Text($r('app.string.settings_api_keys_hint'))
                .width('100%')
                .fontSize($r('sys.float.Body_S'))
                .lineHeight(17)
                .fontColor($r('sys.color.font_secondary'))

              ForEach(this.keyItems, (item: KeyDraftItem, idx: number) => {
                Column({ space: 8 }) {
                  Row({ space: 8 }) {
                    Text(`#${idx + 1}`)
                      .fontSize($r('sys.float.Caption_M'))
                      .fontWeight(FontWeight.Medium)
                      .fontColor($r('sys.color.brand'))
                      .padding({ left: 8, right: 8, top: 3, bottom: 3 })
                      .borderRadius(6)
                      .backgroundColor($r('sys.color.comp_background_secondary'))

                    Blank().layoutWeight(1)

                    Button({ type: ButtonType.Capsule, stateEffect: true }) {
                      Text(
                        item.status === RowTestState.TESTING
                          ? $r('app.string.settings_testing_single')
                          : $r('app.string.settings_test_single')
                      )
                        .fontSize($r('sys.float.Caption_M'))
                        .fontWeight(FontWeight.Medium)
                        .fontColor($r('sys.color.brand'))
                    }
                    .height(28)
                    .padding({ left: 12, right: 12 })
                    .buttonStyle(ButtonStyleMode.NORMAL)
                    .controlSize(ControlSize.SMALL)
                    .enabled(!this.testing)
                    .onClick(() => {
                      this.testSingleKey(item.id);
                    })

                    Button({ type: ButtonType.Circle, stateEffect: true }) {
                      SymbolGlyph($r('sys.symbol.trash'))
                        .fontSize(16)
                        .fontColor([$r('sys.color.warning')])
                    }
                    .width(28)
                    .height(28)
                    .buttonStyle(ButtonStyleMode.TEXTUAL)
                    .enabled(!this.testing)
                    .onClick(() => {
                      this.removeOrClearKeyField(item.id);
                    })
                  }
                  .width('100%')
                  .alignItems(VerticalAlign.Center)

                  TextInput({
                    text: item.name,
                    placeholder: AppStrings.format('settings_api_key_name_hint', idx + 1)
                  })
                    .width('100%')
                    .height(40)
                    .borderRadius($r('sys.float.corner_radius_level6'))
                    .backgroundColor($r('sys.color.comp_background_list_card'))
                    .fontSize($r('sys.float.Body_M'))
                    .onChange((val: string) => {
                      this.updateKeyName(item.id, val);
                    })

                  TextInput({
                    text: item.value,
                    placeholder: AppStrings.format('settings_api_key_n', idx + 1)
                  })
                    .width('100%')
                    .height(40)
                    .borderRadius($r('sys.float.corner_radius_level6'))
                    .backgroundColor($r('sys.color.comp_background_list_card'))
                    .fontSize($r('sys.float.Body_M'))
                    .type(this.revealKeys ? InputType.Normal : InputType.Password)
                    .showPasswordIcon(false)
                    .onChange((val: string) => {
                      this.updateKeyValue(item.id, val);
                    })

                  if (item.status === RowTestState.TESTING) {
                    Text($r('app.string.settings_test_running'))
                      .width('100%')
                      .fontSize($r('sys.float.Caption_M'))
                      .fontColor($r('sys.color.brand'))
                  } else if (item.status === RowTestState.SUCCESS) {
                    Text(
                      AppStrings.format('settings_test_key_inline_ok', item.latencyMs, item.modelUsed)
                    )
                      .width('100%')
                      .fontSize($r('sys.float.Caption_M'))
                      .fontColor($r('sys.color.confirm'))
                  } else if (item.status === RowTestState.FAILURE) {
                    Text(AppStrings.format('settings_test_key_inline_fail', item.errorText))
                      .width('100%')
                      .fontSize($r('sys.float.Caption_M'))
                      .fontColor($r('sys.color.warning'))
                  }
                }
                .width('100%')
                .padding($r('sys.float.padding_level6'))
                .borderRadius($r('sys.float.corner_radius_level8'))
                .backgroundColor($r('sys.color.comp_background_tertiary'))
              }, (item: KeyDraftItem) => `${item.id}_${item.status}_${this.revealKeys ? '1' : '0'}_${this.keyRevision}`)

              if (this.keyItems.length < ApiKeyStore.MAX_KEYS) {
                Button({ type: ButtonType.Capsule, stateEffect: true }) {
                  Row({ space: 6 }) {
                    SymbolGlyph($r('sys.symbol.plus_circle'))
                      .fontSize(16)
                      .fontColor([$r('sys.color.brand')])
                    Text($r('app.string.settings_add_key'))
                      .fontSize($r('sys.float.Body_M'))
                      .fontWeight(FontWeight.Medium)
                      .fontColor($r('sys.color.brand'))
                  }
                }
                .width('100%')
                .constraintSize({ maxWidth: 448 })
                .height(38)
                .buttonStyle(ButtonStyleMode.NORMAL)
                .controlSize(ControlSize.NORMAL)
                .onClick(() => {
                  this.addKeyField();
                })
              }

              Button({ type: ButtonType.Capsule, stateEffect: true }) {
                Text(
                  this.testing
                    ? $r('app.string.settings_testing')
                    : (this.filledKeyCount() <= 1
                      ? $r('app.string.settings_save_and_test_single')
                      : $r('app.string.settings_save_and_test'))
                )
                  .fontSize($r('sys.float.Body_L'))
                  .fontWeight(FontWeight.Medium)
                  .fontColor($r('sys.color.font_on_primary'))
              }
              .width('100%')
              .constraintSize({ maxWidth: 448 })
              .height(44)
              .buttonStyle(ButtonStyleMode.EMPHASIZED)
              .controlSize(ControlSize.NORMAL)
              .enabled(!this.testing)
              .onClick(() => {
                this.saveAndTestConnection();
              })

              Button({ type: ButtonType.Capsule, stateEffect: true }) {
                Text($r('app.string.settings_save_key_only'))
                  .fontSize($r('sys.float.Body_M'))
                  .fontWeight(FontWeight.Medium)
                  .fontColor($r('sys.color.brand'))
              }
              .width('100%')
              .constraintSize({ maxWidth: 448 })
              .height(40)
              .buttonStyle(ButtonStyleMode.NORMAL)
              .controlSize(ControlSize.NORMAL)
              .onClick(() => {
                this.saveKeysOnly();
              })

              if (this.testResult.length > 0) {
                Text(this.testResult)
                  .width('100%')
                  .fontSize($r('sys.float.Body_S'))
                  .lineHeight(20)
                  .fontColor(this.testResultColor())
                  .padding($r('sys.float.padding_level6'))
                  .borderRadius($r('sys.float.corner_radius_level6'))
                  .backgroundColor($r('sys.color.comp_background_tertiary'))
              }
            }
            .width('100%')
            .padding($r('sys.float.padding_level8'))
            .borderRadius($r('sys.float.corner_radius_level10'))
            .backgroundColor($r('sys.color.comp_background_list_card'))
          }
          .width('100%')
        }
        .width('100%')
        .constraintSize({ maxWidth: this.contentMaxWidth() })

        // ---- Subtitle Appearance Group ----
        ListItemGroup({
          header: this.buildSubHeader($r('app.string.settings_appearance'))
        }) {
          ListItem() {
            Column({ space: 14 }) {
              // Neutral dark backdrop simulating video playback underneath the floating subtitle card
              Stack({ alignContent: Alignment.Center }) {
                Column({ space: 4 }) {
                  if (this.settings.bilingual) {
                    Text('Real-time captions powered by Gemini 4 Live Translate.')
                      .width('100%')
                      .fontSize(Math.max(10, Math.round(this.localFontSizeFp * 0.85)))
                      .fontColor('rgba(255, 255, 255, 0.80)')
                    Divider()
                      .width('100%')
                      .strokeWidth(0.5)
                      .color('rgba(255, 255, 255, 0.25)')
                  }
                  Text('鸿蒙 7 沉浸光感实时悬浮字幕预览')
                    .width('100%')
                    .fontSize(this.localFontSizeFp)
                    .fontWeight(FontWeight.Medium)
                    .fontColor(Color.White)
                }
                .width('100%')
                .padding({ left: 14, right: 14, top: 12, bottom: 12 })
                .borderRadius($r('sys.float.corner_radius_level8'))
                .backgroundColor(this.previewBackdropColor())
                .backdropBlur(this.settings.immersiveOverlay ? 20 : 0)
                .border({
                  width: 0.5,
                  color: this.settings.immersiveOverlay ? 'rgba(255, 255, 255, 0.26)' : 'rgba(255, 255, 255, 0.12)'
                })
              }
              .width('100%')
              .padding($r('sys.float.padding_level6'))
              .borderRadius($r('sys.float.corner_radius_level8'))
              .backgroundColor('#232730')

              Column({ space: 4 }) {
                Text(AppStrings.format('settings_font_size', this.localFontSizeFp))
                  .width('100%')
                  .fontSize($r('sys.float.Body_M'))
                  .fontColor($r('sys.color.font_primary'))
                Slider({
                  value: this.localFontSizeFp,
                  min: 12,
                  max: 32,
                  step: 1,
                  style: SliderStyle.OutSet
                })
                  .width('100%')
                  .selectedColor($r('sys.color.brand'))
                  .onChange((val: number) => {
                    this.localFontSizeFp = Math.round(val);
                    this.scheduleDebouncedSettingsSync(80);
                  })
              }
              .width('100%')

              Column({ space: 4 }) {
                Text(AppStrings.format('settings_bg_alpha', this.localBgAlphaPct))
                  .width('100%')
                  .fontSize($r('sys.float.Body_M'))
                  .fontColor($r('sys.color.font_primary'))
                Slider({
                  value: this.localBgAlphaPct,
                  min: 0,
                  max: 95,
                  step: 1,
                  style: SliderStyle.OutSet
                })
                  .width('100%')
                  .selectedColor($r('sys.color.brand'))
                  .onChange((val: number) => {
                    this.localBgAlphaPct = Math.round(val);
                    this.scheduleDebouncedSettingsSync(80);
                  })
              }
              .width('100%')

              Divider().strokeWidth(0.5).color($r('sys.color.comp_divider'))

              Row({ space: 12 }) {
                Column({ space: 2 }) {
                  Text($r('app.string.settings_immersive_overlay'))
                    .fontSize($r('sys.float.Body_L'))
                    .fontWeight(FontWeight.Medium)
                    .fontColor($r('sys.color.font_primary'))
                  Text($r('app.string.settings_immersive_overlay_desc'))
                    .fontSize($r('sys.float.Body_S'))
                    .fontColor($r('sys.color.font_secondary'))
                }
                .layoutWeight(1)
                .alignItems(HorizontalAlign.Start)

                Toggle({ type: ToggleType.Switch, isOn: this.settings.immersiveOverlay })
                  .selectedColor($r('sys.color.brand'))
                  .onChange((checked: boolean) => {
                    this.onUpdateSettings((draft: UserSettings) => {
                      draft.immersiveOverlay = checked;
                    });
                  })
              }
              .width('100%')
              .constraintSize({ minHeight: 48 })

              Divider().strokeWidth(0.5).color($r('sys.color.comp_divider'))

              Row({ space: 12 }) {
                Column({ space: 2 }) {
                  Text($r('app.string.settings_bilingual'))
                    .fontSize($r('sys.float.Body_L'))
                    .fontWeight(FontWeight.Medium)
                    .fontColor($r('sys.color.font_primary'))
                  Text(this.settings.bilingual ? $r('app.string.settings_bilingual_on') : $r('app.string.settings_bilingual_off'))
                    .fontSize($r('sys.float.Body_S'))
                    .fontColor($r('sys.color.font_secondary'))
                }
                .layoutWeight(1)
                .alignItems(HorizontalAlign.Start)

                Toggle({ type: ToggleType.Switch, isOn: this.settings.bilingual })
                  .selectedColor($r('sys.color.brand'))
                  .onChange((checked: boolean) => {
                    this.onUpdateSettings((draft: UserSettings) => {
                      draft.bilingual = checked;
                    });
                  })
              }
              .width('100%')
              .constraintSize({ minHeight: 48 })

              Button({ type: ButtonType.Capsule, stateEffect: true }) {
                Row({ space: 6 }) {
                  SymbolGlyph($r('sys.symbol.arrow_clockwise'))
                    .fontSize(15)
                    .fontColor([$r('sys.color.brand')])
                  Text($r('app.string.settings_reset_appearance'))
                    .fontSize($r('sys.float.Body_M'))
                    .fontWeight(FontWeight.Medium)
                    .fontColor($r('sys.color.brand'))
                }
              }
              .width('100%')
              .constraintSize({ maxWidth: 448 })
              .height(40)
              .buttonStyle(ButtonStyleMode.NORMAL)
              .controlSize(ControlSize.NORMAL)
              .onClick(() => {
                if (this.settingsDebounceTimer !== -1) {
                  clearTimeout(this.settingsDebounceTimer);
                  this.settingsDebounceTimer = -1;
                }
                this.localFontSizeFp = UserSettingsDefaults.FONT_SIZE_FP;
                this.localBgAlphaPct = Math.round(UserSettingsDefaults.BACKGROUND_ALPHA * 100);
                this.onResetAppearance();
                this.showToast(AppStrings.get('msg_appearance_reset'));
              })
            }
            .width('100%')
            .padding($r('sys.float.padding_level8'))
            .borderRadius($r('sys.float.corner_radius_level10'))
            .backgroundColor($r('sys.color.comp_background_list_card'))
          }
          .width('100%')
        }
        .width('100%')
        .constraintSize({ maxWidth: this.contentMaxWidth() })

        // ---- Translated Voice Group ----
        ListItemGroup({
          header: this.buildSubHeader($r('app.string.settings_voice')),
          footer: this.buildFooterHint($r('app.string.settings_voice_volume_hint'))
        }) {
          ListItem() {
            Column({ space: 12 }) {
              Row({ space: 12 }) {
                Column({ space: 2 }) {
                  Text($r('app.string.settings_play_voice'))
                    .fontSize($r('sys.float.Body_L'))
                    .fontWeight(FontWeight.Medium)
                    .fontColor($r('sys.color.font_primary'))
                  Text($r('app.string.settings_play_voice_summary'))
                    .fontSize($r('sys.float.Body_S'))
                    .fontColor($r('sys.color.font_secondary'))
                }
                .layoutWeight(1)
                .alignItems(HorizontalAlign.Start)

                Toggle({ type: ToggleType.Switch, isOn: this.settings.playTranslatedAudio })
                  .selectedColor($r('sys.color.brand'))
                  .onChange((checked: boolean) => {
                    this.onUpdateSettings((draft: UserSettings) => {
                      draft.playTranslatedAudio = checked;
                    });
                  })
              }
              .width('100%')
              .constraintSize({ minHeight: 48 })

              Divider().strokeWidth(0.5).color($r('sys.color.comp_divider'))

              Column({ space: 4 }) {
                Text(
                  AppStrings.format('settings_voice_volume', this.localVoiceVolumePct) +
                    (this.localVoiceVolumePct > 100 ? AppStrings.get('settings_voice_volume_boost') : '')
                )
                  .width('100%')
                  .fontSize($r('sys.float.Body_M'))
                  .fontColor(
                    this.localVoiceVolumePct > 100 ? $r('app.color.status_warn') : $r('sys.color.font_primary')
                  )

                Slider({
                  value: this.localVoiceVolumePct,
                  min: 0,
                  max: 200,
                  step: 5,
                  style: SliderStyle.OutSet
                })
                  .width('100%')
                  .selectedColor(
                    this.localVoiceVolumePct > 100 ? $r('app.color.status_warn') : $r('sys.color.brand')
                  )
                  .onChange((val: number) => {
                    this.localVoiceVolumePct = Math.round(val);
                    this.scheduleDebouncedSettingsSync(80);
                  })
              }
              .width('100%')
            }
            .width('100%')
            .padding($r('sys.float.padding_level8'))
            .borderRadius($r('sys.float.corner_radius_level10'))
            .backgroundColor($r('sys.color.comp_background_list_card'))
          }
          .width('100%')
        }
        .width('100%')
        .constraintSize({ maxWidth: this.contentMaxWidth() })

        // ---- Permissions Group ----
        ListItemGroup({
          header: this.buildSubHeader($r('app.string.settings_permissions')),
          footer: this.buildFooterHint($r('app.string.settings_permissions_hint'))
        }) {
          ListItem() {
            Column() {
              Button({ type: ButtonType.Capsule, stateEffect: true }) {
                Row({ space: 6 }) {
                  SymbolGlyph($r('sys.symbol.key_shield_fill'))
                    .fontSize(16)
                    .fontColor([$r('sys.color.brand')])
                  Text($r('app.string.settings_open_app_settings'))
                    .fontSize($r('sys.float.Body_M'))
                    .fontWeight(FontWeight.Medium)
                    .fontColor($r('sys.color.brand'))
                }
              }
              .width('100%')
              .constraintSize({ maxWidth: 448 })
              .height(40)
              .buttonStyle(ButtonStyleMode.NORMAL)
              .controlSize(ControlSize.NORMAL)
              .onClick(() => {
                this.openAppPermissionSettings();
              })
            }
            .width('100%')
            .padding($r('sys.float.padding_level8'))
            .borderRadius($r('sys.float.corner_radius_level10'))
            .backgroundColor($r('sys.color.comp_background_list_card'))
          }
          .width('100%')
        }
        .width('100%')
        .constraintSize({ maxWidth: this.contentMaxWidth() })

        // ---- About Group ----
        ListItemGroup({
          header: this.buildSubHeader($r('app.string.settings_about'))
        }) {
          ListItem() {
            Column({ space: 10 }) {
              Row({ space: 8 }) {
                SymbolGlyph($r('sys.symbol.info_circle'))
                  .fontSize(18)
                  .fontColor([$r('sys.color.brand')])
                Text(AppStrings.format('settings_version', this.appVersion))
                  .fontSize($r('sys.float.Body_M'))
                  .fontColor($r('sys.color.font_primary'))
              }
              .width('100%')

              Text($r('app.string.settings_github'))
                .width('100%')
                .fontSize($r('sys.float.Body_M'))
                .fontWeight(FontWeight.Medium)
                .fontColor($r('sys.color.font_primary'))

              Text($r('app.string.github_url'))
                .width('100%')
                .fontSize($r('sys.float.Body_S'))
                .fontColor($r('sys.color.brand'))

              Button({ type: ButtonType.Capsule, stateEffect: true }) {
                Row({ space: 6 }) {
                  SymbolGlyph($r('sys.symbol.arrow_up_right'))
                    .fontSize(15)
                    .fontColor([$r('sys.color.brand')])
                  Text($r('app.string.settings_github_open'))
                    .fontSize($r('sys.float.Body_M'))
                    .fontWeight(FontWeight.Medium)
                    .fontColor($r('sys.color.brand'))
                }
              }
              .width('100%')
              .constraintSize({ maxWidth: 448 })
              .height(40)
              .buttonStyle(ButtonStyleMode.NORMAL)
              .controlSize(ControlSize.NORMAL)
              .onClick(() => {
                this.openGithubRepo();
              })
            }
            .width('100%')
            .padding($r('sys.float.padding_level8'))
            .borderRadius($r('sys.float.corner_radius_level10'))
            .backgroundColor($r('sys.color.comp_background_list_card'))
          }
          .width('100%')
        }
        .width('100%')
        .constraintSize({ maxWidth: this.contentMaxWidth() })
      }
      .width('100%')
      .height('100%')
      .padding({
        left: this.horizontalMargin(),
        right: this.horizontalMargin()
      })
      .contentStartOffset(4)
      .contentEndOffset(this.bottomClearanceVp)
      .alignListItem(ListItemAlign.Center)
      .cachedCount(3, true)
      .clip(false)
      .scrollBar(BarState.Off)
      .edgeEffect(EdgeEffect.Spring)
    }
    .mode(NavigationMode.Stack)
    .titleMode(HdsNavigationTitleMode.MINI)
    .hideBackButton(true)
    .bindToScrollable([this.scroller])
    .titleBar({
      avoidLayoutSafeArea: false,
      enableComponentSafeArea: true,
      content: {
        title: {
          mainTitle: $r('app.string.settings_title')
        }
      },
      style: {
        scrollEffectOpts: {
          enableScrollEffect: true,
          scrollEffectType: ScrollEffectType.GRADIENT_BLUR,
          blurEffectiveStartOffset: LengthMetrics.vp(0),
          blurEffectiveEndOffset: LengthMetrics.vp(16)
        },
        originalStyle: {
          contentStyle: {
            titleStyle: {
              mainTitleColor: $r('sys.color.font_primary')
            }
          }
        },
        scrollEffectStyle: {
          contentStyle: {
            titleStyle: {
              mainTitleColor: $r('sys.color.font_primary')
            }
          }
        },
        systemMaterialEffect: {
          materialType: hdsMaterial.MaterialType.IMMERSIVE,
          materialLevel: hdsMaterial.MaterialLevel.ADAPTIVE
        }
      }
    })
    .width('100%')
    .height('100%')
    .backgroundColor($r('sys.color.background_secondary'))
  }
}
