import { common } from '@kit.AbilityKit';
import { display, window } from '@kit.ArkUI';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { UserSettings } from '../model/UserSettings';
import { initOverlaySharedStorage, OverlayStorageKeys } from './OverlaySharedState';

const DOMAIN: number = 0x0001;
const TAG: string = 'FloatingSubtitleCtrl';

const MAIN_OVERLAY_NAME: string = 'live_translate_subtitle_overlay';
const UNLOCK_OVERLAY_NAME: string = 'live_translate_unlock_badge';

export type GeometryChangeCallback = (
  isLandscape: boolean,
  x: number,
  y: number,
  widthVp: number,
  heightVp: number
) => void;

class ScreenMetrics {
  readonly widthPx: number;
  readonly heightPx: number;
  readonly density: number;

  constructor(widthPx: number, heightPx: number, density: number) {
    this.widthPx = widthPx;
    this.heightPx = heightPx;
    this.density = density;
  }
}

class LockAnchorPx {
  readonly centerX: number;
  readonly centerY: number;
  readonly sizePx: number;

  constructor(centerX: number, centerY: number, sizePx: number) {
    this.centerX = centerX;
    this.centerY = centerY;
    this.sizePx = sizePx;
  }
}

/**
 * Manages the global floating subtitle window (WindowType.TYPE_FLOAT) and its
 * companion touchable unlock badge window when click-through lock is active.
 */
export class FloatingSubtitleController {
  private static readonly MIN_WIDTH_VP: number = 200;
  private static readonly MIN_HEIGHT_VP: number = 80;
  private static readonly EDGE_MARGIN_VP: number = 8;
  private static readonly MAX_HEIGHT_RATIO: number = 0.58;
  private static readonly CONTROLS_AUTO_HIDE_MS: number = 3500;
  private static readonly LOCK_IDLE_HIDE_DELAY_MS: number = 3000;
  private static readonly ORIENTATION_SETTLE_MS: number = 120;
  private static readonly LOCK_BTN_SIZE_VP: number = 28;
  private static readonly UNLOCK_TOUCH_SIZE_VP: number = 38;
  private static readonly PAD_H_VP: number = 12;
  private static readonly PAD_V_VP: number = 6;
  private static readonly BORDER_VP: number = 0.5;
  private static readonly CLOSE_BTN_W_VP: number = 28;
  private static readonly BTN_GAP_VP: number = 6;
  private static readonly UNLOCK_BACKDROP_THRESHOLD: number = 0.25;
  private static readonly UNLOCK_BACKDROP_MAX_ALPHA: number = 0.48;
  private static readonly LOCK_BTN_ID: string = 'overlay_lock_btn';

  private static instance: FloatingSubtitleController | null = null;

  private context: common.UIAbilityContext | null = null;
  private subtitleWin: window.Window | null = null;
  private unlockWin: window.Window | null = null;
  private onGeometryChanged: GeometryChangeCallback | null = null;
  private onCloseRequested: (() => void) | null = null;

  private settings: UserSettings = new UserSettings();
  private sameLanguageMode: boolean = false;
  private isLocked: boolean = false;
  private unlockHidden: boolean = false;
  private controlsVisible: boolean = false;
  private backdropVisible: boolean = true;
  private suppressNextTapToggle: boolean = false;

  private winX: number = 0;
  private winY: number = 0;
  private winW: number = 600;
  private winH: number = 240;
  private lastScreenW: number = 0;
  private lastScreenH: number = 0;
  private lastIsLandscape: boolean | null = null;
  private dragStartX: number = 0;
  private dragStartY: number = 0;
  private resizeStartW: number = 0;
  private resizeStartH: number = 0;
  private lockOffsetFromRightCenterPx: number = -1;
  private lockOffsetFromTopCenterPx: number = -1;
  private lockSizePx: number = -1;
  private unlockActualW: number = 0;
  private unlockActualH: number = 0;

  private hideControlsTimer: number = -1;
  private dimUnlockTimer: number = -1;
  private settleDisplayTimer: number = -1;
  private displayListenerRegistered: boolean = false;

  private readonly displayChangeCallback: (displayId: number) => void = (_displayId: number) => {
    this.handleDisplayOrOrientationChange();
    this.clearSettleDisplayTimer();
    this.settleDisplayTimer = setTimeout(() => {
      this.settleDisplayTimer = -1;
      this.handleDisplayOrOrientationChange();
    }, FloatingSubtitleController.ORIENTATION_SETTLE_MS);
  };

  static getInstance(): FloatingSubtitleController {
    if (FloatingSubtitleController.instance === null) {
      FloatingSubtitleController.instance = new FloatingSubtitleController();
    }
    return FloatingSubtitleController.instance;
  }

  async show(
    context: common.UIAbilityContext,
    initial: UserSettings,
    onGeometryChanged: GeometryChangeCallback,
    onCloseRequested: () => void
  ): Promise<void> {
    initOverlaySharedStorage();
    this.context = context;
    this.onGeometryChanged = onGeometryChanged;
    this.onCloseRequested = onCloseRequested;
    this.settings = initial.clone();

    if (this.subtitleWin !== null) {
      this.syncSettingsToStorage();
      await this.clampAndApply(false);
      await this.subtitleWin.showWindow();
      this.revealControlsTemporarily();
      return;
    }

    const metrics = this.getScreenMetrics();
    const nowLandscape = this.isLandscapeMetrics(metrics);
    this.lastScreenW = metrics.widthPx;
    this.lastScreenH = metrics.heightPx;
    this.lastIsLandscape = nowLandscape;
    this.applyOrientationGeometry(metrics, nowLandscape, 0, 0, 0, 0, 0, 0);

    this.isLocked = false;
    this.unlockHidden = false;
    this.suppressNextTapToggle = false;
    this.sameLanguageMode = false;
    this.backdropVisible = true;
    AppStorage.setOrCreate<string>(OverlayStorageKeys.INPUT_TEXT, '');
    AppStorage.setOrCreate<string>(OverlayStorageKeys.OUTPUT_TEXT, '');
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.LOCKED, false);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.BACKDROP_VISIBLE, true);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.UNLOCK_DIMMED, false);
    this.syncSettingsToStorage();

    await this.destroyStaleWindow(MAIN_OVERLAY_NAME);
    await this.destroyStaleWindow(UNLOCK_OVERLAY_NAME);

    const config: window.Configuration = {
      name: MAIN_OVERLAY_NAME,
      windowType: window.WindowType.TYPE_FLOAT,
      ctx: context
    };

    const win = await window.createWindow(config);
    this.subtitleWin = win;

    await win.resize(this.winW, this.winH);
    await win.moveWindowTo(this.winX, this.winY);
    await win.setUIContent('pages/SubtitleOverlayPage');
    await this.applyFloatWindowChrome(win, 16, this.settings.backgroundAlpha >= 0.05);
    try {
      await win.setWindowFocusable(false);
    } catch (err) {
      hilog.warn(DOMAIN, TAG, 'setWindowFocusable(false) failed: %{public}s', String(err));
    }
    await win.showWindow();
    await this.applyFloatWindowChrome(win, 16, this.settings.backgroundAlpha >= 0.05);

    this.registerDisplayListener();
    this.revealControlsTemporarily();
    hilog.info(DOMAIN, TAG, 'Floating subtitle window shown %{public}dx%{public}d @ %{public}d,%{public}d',
      this.winW, this.winH, this.winX, this.winY);
  }

  private async applyFloatWindowChrome(
    win: window.Window,
    cornerRadiusVp: number,
    enableShadow: boolean
  ): Promise<void> {
    try {
      win.setWindowBackgroundColor('#00000000');
    } catch (err) {
      hilog.warn(DOMAIN, TAG, 'setWindowBackgroundColor failed: %{public}s', String(err));
    }
    try {
      await win.setWindowCornerRadius(cornerRadiusVp);
    } catch (err) {
      hilog.warn(DOMAIN, TAG, 'setWindowCornerRadius failed: %{public}s', String(err));
    }
    try {
      win.setWindowShadowRadius(enableShadow ? 24 : 0);
    } catch (err) {
      hilog.warn(DOMAIN, TAG, 'setWindowShadowRadius failed: %{public}s', String(err));
    }
  }

  updateSettings(next: UserSettings): void {
    const prev = this.settings;
    const metrics = this.getScreenMetrics();
    const nowLandscape = this.isLandscapeMetrics(metrics);
    const geometryReset = nowLandscape
      ? ((next.overlayLandscapeX < 0 && prev.overlayLandscapeX >= 0) ||
        (next.overlayLandscapeY < 0 && prev.overlayLandscapeY >= 0))
      : ((next.overlayX < 0 && prev.overlayX >= 0) ||
        (next.overlayY < 0 && prev.overlayY >= 0));
    const visualChanged =
      geometryReset ||
      prev.backgroundAlpha !== next.backgroundAlpha ||
      prev.fontSizeFp !== next.fontSizeFp ||
      prev.bilingual !== next.bilingual ||
      prev.immersiveOverlay !== next.immersiveOverlay;
    this.settings = next.clone();
    this.syncSettingsToStorage();
    if (this.subtitleWin !== null) {
      if (geometryReset) {
        this.applyOrientationGeometry(metrics, nowLandscape, 0, 0, 0, 0, 0, 0);
      }
      if (visualChanged) {
        if (this.isLocked) {
          this.setBackdropVisible(true);
          this.revealUnlockBadgeTemporarily();
        } else {
          this.revealControlsTemporarily();
        }
      }
      this.applyFloatWindowChrome(
        this.subtitleWin,
        16,
        this.backdropVisible && this.settings.backgroundAlpha >= 0.05
      ).catch(() => {});
      this.clampAndApply(false);
    }
  }

  setSameLanguageMode(enabled: boolean): void {
    if (this.sameLanguageMode === enabled) {
      return;
    }
    this.sameLanguageMode = enabled;
    this.syncSettingsToStorage();
  }

  updateTranscripts(input: string | null, output: string | null): void {
    if (input !== null) {
      AppStorage.setOrCreate<string>(OverlayStorageKeys.INPUT_TEXT, input);
    }
    if (output !== null) {
      AppStorage.setOrCreate<string>(OverlayStorageKeys.OUTPUT_TEXT, output);
    }
  }

  async hide(): Promise<void> {
    this.clearTimers();
    this.unregisterDisplayListener();
    this.controlsVisible = false;
    this.isLocked = false;
    this.unlockHidden = false;
    this.suppressNextTapToggle = false;
    this.sameLanguageMode = false;
    this.lastIsLandscape = null;
    this.lockOffsetFromRightCenterPx = -1;
    this.lockOffsetFromTopCenterPx = -1;
    this.lockSizePx = -1;

    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.LOCKED, false);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.CONTROLS_VISIBLE, false);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.BACKDROP_VISIBLE, true);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.UNLOCK_DIMMED, false);
    AppStorage.setOrCreate<string>(OverlayStorageKeys.INPUT_TEXT, '');
    AppStorage.setOrCreate<string>(OverlayStorageKeys.OUTPUT_TEXT, '');

    await this.removeUnlockWindow();

    const win = this.subtitleWin;
    this.subtitleWin = null;
    if (win !== null) {
      try {
        await win.destroyWindow();
      } catch (err) {
        hilog.warn(DOMAIN, TAG, 'destroyWindow(subtitle) failed: %{public}s', String(err));
      }
    }
  }

  // ---- Interactions triggered from SubtitleOverlayPage & OverlayUnlockPage ----

  onOverlayTouch(type: TouchType): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    if (type === TouchType.Down) {
      if (!this.controlsVisible) {
        this.suppressNextTapToggle = true;
        this.revealControlsTemporarily();
      } else {
        this.suppressNextTapToggle = false;
        this.clearHideControlsTimer();
      }
    } else if (type === TouchType.Up || type === TouchType.Cancel) {
      if (this.controlsVisible) {
        this.scheduleControlsHide();
      }
    }
  }

  onCaptionTapped(): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    if (this.suppressNextTapToggle) {
      this.suppressNextTapToggle = false;
      return;
    }
    if (this.controlsVisible) {
      this.clearHideControlsTimer();
      this.setControlsVisible(false);
      this.setBackdropVisible(false);
    } else {
      this.revealControlsTemporarily();
    }
  }

  beginMoveGesture(): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    this.holdControlsVisible();
    this.dragStartX = this.winX;
    this.dragStartY = this.winY;
  }

  updateMoveGesture(deltaVpX: number, deltaVpY: number): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    const metrics = this.getScreenMetrics();
    const dxPx = Math.round(deltaVpX * metrics.density);
    const dyPx = Math.round(deltaVpY * metrics.density);
    const nextX = this.clampRange(this.dragStartX + dxPx, 0, Math.max(0, metrics.widthPx - this.winW));
    const nextY = this.clampRange(this.dragStartY + dyPx, 0, Math.max(0, metrics.heightPx - this.winH));
    if (nextX === this.winX && nextY === this.winY) {
      return;
    }
    this.winX = nextX;
    this.winY = nextY;
    this.subtitleWin.moveWindowTo(this.winX, this.winY).catch((_err: Error) => {
    });
  }

  endMoveGesture(): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    this.clampAndApply(true);
    this.scheduleControlsHide();
  }

  beginResizeGesture(): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    this.holdControlsVisible();
    this.resizeStartW = this.winW;
    this.resizeStartH = this.winH;
  }

  updateResizeGesture(deltaVpX: number, deltaVpY: number): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    const metrics = this.getScreenMetrics();
    const dwPx = Math.round(deltaVpX * metrics.density);
    const dhPx = Math.round(deltaVpY * metrics.density);
    const minW = Math.round(FloatingSubtitleController.MIN_WIDTH_VP * metrics.density);
    const minH = Math.round(FloatingSubtitleController.MIN_HEIGHT_VP * metrics.density);
    const marginPx = Math.round(FloatingSubtitleController.EDGE_MARGIN_VP * metrics.density);
    const maxW = Math.max(minW, metrics.widthPx - this.winX - marginPx);
    const maxH = Math.max(
      minH,
      Math.min(Math.round(metrics.heightPx * FloatingSubtitleController.MAX_HEIGHT_RATIO), metrics.heightPx - this.winY - marginPx)
    );

    const nextW = this.clampRange(this.resizeStartW + dwPx, minW, maxW);
    const nextH = this.clampRange(this.resizeStartH + dhPx, minH, maxH);
    if (nextW === this.winW && nextH === this.winH) {
      return;
    }
    this.winW = nextW;
    this.winH = nextH;
    this.subtitleWin.resize(this.winW, this.winH).catch((_err: Error) => {
    });
  }

  endResizeGesture(): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    this.clampAndApply(true);
    this.scheduleControlsHide();
  }

  async requestLock(): Promise<void> {
    if (this.isLocked || this.subtitleWin === null || this.context === null) {
      return;
    }
    const createdUnlock = await this.createUnlockWindow();
    if (!createdUnlock) {
      // Never leave main subtitle window stuck untouchable if unlock badge fails.
      return;
    }
    try {
      await this.subtitleWin.setWindowTouchable(false);
    } catch (err) {
      hilog.error(DOMAIN, TAG, 'setWindowTouchable(false) failed: %{public}s', String(err));
      await this.removeUnlockWindow();
      return;
    }
    this.isLocked = true;
    this.unlockHidden = false;
    this.clearHideControlsTimer();
    this.setControlsVisible(false);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.LOCKED, true);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.UNLOCK_DIMMED, false);
    this.scheduleHideUnlock();
  }

  onUnlockBadgeTapped(): void {
    if (!this.isLocked) {
      return;
    }
    if (this.unlockHidden) {
      this.revealUnlockBadgeTemporarily();
    } else {
      this.requestUnlock();
    }
  }

  async requestUnlock(): Promise<void> {
    if (!this.isLocked) {
      return;
    }
    this.isLocked = false;
    this.unlockHidden = false;
    this.clearDimUnlockTimer();
    await this.removeUnlockWindow();
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.LOCKED, false);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.UNLOCK_DIMMED, false);
    if (this.subtitleWin !== null) {
      try {
        await this.subtitleWin.setWindowTouchable(true);
      } catch (err) {
        hilog.error(DOMAIN, TAG, 'setWindowTouchable(true) failed: %{public}s', String(err));
      }
    }
    this.revealControlsTemporarily();
  }

  requestClose(): void {
    if (this.onCloseRequested !== null) {
      this.onCloseRequested();
    }
  }

  // ---- Internal helpers ----

  private revealControlsTemporarily(): void {
    if (this.isLocked || this.subtitleWin === null) {
      return;
    }
    this.setBackdropVisible(true);
    this.setControlsVisible(true);
    this.scheduleControlsHide();
  }

  private holdControlsVisible(): void {
    if (this.isLocked) {
      return;
    }
    this.clearHideControlsTimer();
    this.setBackdropVisible(true);
    this.setControlsVisible(true);
  }

  private scheduleControlsHide(): void {
    this.clearHideControlsTimer();
    this.hideControlsTimer = setTimeout(() => {
      this.hideControlsTimer = -1;
      if (!this.isLocked) {
        this.setControlsVisible(false);
        this.setBackdropVisible(false);
      }
    }, FloatingSubtitleController.CONTROLS_AUTO_HIDE_MS);
  }

  private revealUnlockBadgeTemporarily(): void {
    if (!this.isLocked) {
      return;
    }
    this.unlockHidden = false;
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.UNLOCK_DIMMED, false);
    AppStorage.setOrCreate<number>(
      OverlayStorageKeys.UNLOCK_BACKDROP_ALPHA,
      this.computeUnlockBackdropAlpha(this.backdropVisible ? this.settings.backgroundAlpha : 0)
    );
    this.scheduleHideUnlock();
  }

  private scheduleHideUnlock(): void {
    this.clearDimUnlockTimer();
    this.dimUnlockTimer = setTimeout(() => {
      this.dimUnlockTimer = -1;
      if (this.isLocked) {
        this.unlockHidden = true;
        AppStorage.setOrCreate<boolean>(OverlayStorageKeys.UNLOCK_DIMMED, true);
        this.setBackdropVisible(false);
      }
    }, FloatingSubtitleController.LOCK_IDLE_HIDE_DELAY_MS);
  }

  private setControlsVisible(visible: boolean): void {
    this.controlsVisible = visible;
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.CONTROLS_VISIBLE, visible);
  }

  private setBackdropVisible(visible: boolean): void {
    this.backdropVisible = visible;
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.BACKDROP_VISIBLE, visible);
    const effectiveBg = visible ? this.settings.backgroundAlpha : 0;
    AppStorage.setOrCreate<number>(
      OverlayStorageKeys.UNLOCK_BACKDROP_ALPHA,
      this.computeUnlockBackdropAlpha(effectiveBg)
    );
    const win = this.subtitleWin;
    if (win !== null) {
      try {
        win.setWindowShadowRadius(visible && this.settings.backgroundAlpha >= 0.05 ? 24 : 0);
      } catch (_err) {
      }
    }
  }

  private syncSettingsToStorage(): void {
    const effectiveBilingual = this.settings.bilingual && !this.sameLanguageMode;
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.BILINGUAL, effectiveBilingual);
    AppStorage.setOrCreate<number>(OverlayStorageKeys.FONT_SIZE_FP, this.settings.fontSizeFp);
    AppStorage.setOrCreate<number>(OverlayStorageKeys.BG_ALPHA, this.settings.backgroundAlpha);
    AppStorage.setOrCreate<boolean>(OverlayStorageKeys.IMMERSIVE_GLASS, this.settings.immersiveOverlay);
    AppStorage.setOrCreate<number>(
      OverlayStorageKeys.UNLOCK_BACKDROP_ALPHA,
      this.computeUnlockBackdropAlpha(this.settings.backgroundAlpha)
    );
  }

  private computeUnlockBackdropAlpha(userAlpha: number): number {
    const clamped = Math.max(0, Math.min(1, userAlpha));
    if (clamped >= FloatingSubtitleController.UNLOCK_BACKDROP_THRESHOLD) {
      return 0;
    }
    return ((FloatingSubtitleController.UNLOCK_BACKDROP_THRESHOLD - clamped) /
      FloatingSubtitleController.UNLOCK_BACKDROP_THRESHOLD) * FloatingSubtitleController.UNLOCK_BACKDROP_MAX_ALPHA;
  }

  private async createUnlockWindow(): Promise<boolean> {
    if (this.context === null) {
      return false;
    }
    await this.removeUnlockWindow();
    const metrics = this.getScreenMetrics();
    const anchor = this.resolveLockAnchor(metrics);
    const touchSize = Math.max(
      anchor.sizePx,
      Math.round(FloatingSubtitleController.UNLOCK_TOUCH_SIZE_VP * metrics.density)
    );

    try {
      const cfg: window.Configuration = {
        name: UNLOCK_OVERLAY_NAME,
        windowType: window.WindowType.TYPE_FLOAT,
        ctx: this.context
      };
      const win = await window.createWindow(cfg);
      this.unlockWin = win;
      await win.resize(touchSize, touchSize);
      const actualRect = this.readWindowSize(win, touchSize, touchSize);
      this.unlockActualW = actualRect[0];
      this.unlockActualH = actualRect[1];
      const pos = this.centerUnlockWindow(metrics, anchor.centerX, anchor.centerY, this.unlockActualW, this.unlockActualH);
      await win.moveWindowTo(pos[0], pos[1]);
      await win.setUIContent('pages/OverlayUnlockPage');
      await this.applyFloatWindowChrome(win, 0, false);
      try {
        await win.setWindowFocusable(false);
      } catch (_err) {
      }
      await win.showWindow();
      const postRect = this.readWindowSize(win, this.unlockActualW, this.unlockActualH);
      if (postRect[0] !== this.unlockActualW || postRect[1] !== this.unlockActualH) {
        this.unlockActualW = postRect[0];
        this.unlockActualH = postRect[1];
        const adjusted = this.centerUnlockWindow(metrics, anchor.centerX, anchor.centerY, this.unlockActualW, this.unlockActualH);
        await win.moveWindowTo(adjusted[0], adjusted[1]);
      }
      await this.applyFloatWindowChrome(win, 0, false);
      return true;
    } catch (err) {
      hilog.error(DOMAIN, TAG, 'createUnlockWindow failed: %{public}s', String(err));
      await this.removeUnlockWindow();
      return false;
    }
  }

  private async removeUnlockWindow(): Promise<void> {
    const win = this.unlockWin;
    this.unlockWin = null;
    this.unlockActualW = 0;
    this.unlockActualH = 0;
    if (win !== null) {
      try {
        await win.destroyWindow();
      } catch (_err) {
      }
    }
  }

  private readWindowSize(win: window.Window, fallbackW: number, fallbackH: number): Array<number> {
    try {
      const rect = win.getWindowProperties().windowRect;
      if (rect.width > 0 && rect.height > 0) {
        return [rect.width, rect.height];
      }
    } catch (_err) {
    }
    return [fallbackW, fallbackH];
  }

  private syncSubtitleWinRect(): void {
    const win = this.subtitleWin;
    if (win === null) {
      return;
    }
    try {
      const rect = win.getWindowProperties().windowRect;
      if (rect.width > 0 && rect.height > 0) {
        this.winX = rect.left;
        this.winY = rect.top;
        this.winW = rect.width;
        this.winH = rect.height;
      }
    } catch (_err) {
    }
  }

  private resolveLockAnchor(metrics: ScreenMetrics): LockAnchorPx {
    this.syncSubtitleWinRect();
    const win = this.subtitleWin;
    if (win !== null) {
      try {
        const info = win.getUIContext().getComponentUtils().getRectangleById(FloatingSubtitleController.LOCK_BTN_ID);
        if (info.size.width > 0 && info.size.height > 0) {
          const sizePx = Math.max(1, Math.round(Math.min(info.size.width, info.size.height)));
          const centerLocalX = info.windowOffset.x + info.size.width / 2;
          const centerLocalY = info.windowOffset.y + info.size.height / 2;
          this.lockSizePx = sizePx;
          this.lockOffsetFromRightCenterPx = this.winW - centerLocalX;
          this.lockOffsetFromTopCenterPx = centerLocalY;
          return new LockAnchorPx(
            Math.round(this.winX + centerLocalX),
            Math.round(this.winY + centerLocalY),
            sizePx
          );
        }
      } catch (err) {
        hilog.warn(DOMAIN, TAG, 'getRectangleById(overlay_lock_btn) failed: %{public}s', String(err));
      }
    }
    return this.computeFallbackLockAnchor(metrics);
  }

  private computeFallbackLockAnchor(metrics: ScreenMetrics): LockAnchorPx {
    const sizePx = this.lockSizePx > 0
      ? this.lockSizePx
      : Math.round(FloatingSubtitleController.LOCK_BTN_SIZE_VP * metrics.density);
    if (this.lockOffsetFromRightCenterPx > 0 && this.lockOffsetFromTopCenterPx > 0) {
      return new LockAnchorPx(
        Math.round(this.winX + this.winW - this.lockOffsetFromRightCenterPx),
        Math.round(this.winY + this.lockOffsetFromTopCenterPx),
        sizePx
      );
    }
    const borderPx = (this.settings.backgroundAlpha >= 0.05 || this.settings.immersiveOverlay)
      ? FloatingSubtitleController.BORDER_VP * metrics.density
      : 0;
    const padH = FloatingSubtitleController.PAD_H_VP * metrics.density;
    const padV = FloatingSubtitleController.PAD_V_VP * metrics.density;
    const closeW = FloatingSubtitleController.CLOSE_BTN_W_VP * metrics.density;
    const lockW = FloatingSubtitleController.LOCK_BTN_SIZE_VP * metrics.density;
    const gap = FloatingSubtitleController.BTN_GAP_VP * metrics.density;

    const anchorCenterX = Math.round(this.winX + this.winW - borderPx - padH - closeW - gap - lockW / 2);
    const anchorCenterY = Math.round(this.winY + borderPx + padV + lockW / 2);
    return new LockAnchorPx(anchorCenterX, anchorCenterY, sizePx);
  }

  private centerUnlockWindow(
    metrics: ScreenMetrics,
    centerX: number,
    centerY: number,
    winW: number,
    winH: number
  ): Array<number> {
    const x = this.clampRange(Math.round(centerX - winW / 2), 0, Math.max(0, metrics.widthPx - winW));
    const y = this.clampRange(Math.round(centerY - winH / 2), 0, Math.max(0, metrics.heightPx - winH));
    return [x, y];
  }

  private isLandscapeMetrics(metrics: ScreenMetrics): boolean {
    return metrics.widthPx > metrics.heightPx;
  }

  private applyOrientationGeometry(
    metrics: ScreenMetrics,
    isLandscape: boolean,
    prevScreenW: number,
    prevScreenH: number,
    prevX: number,
    prevY: number,
    prevW: number,
    prevH: number
  ): void {
    const savedX = isLandscape ? this.settings.overlayLandscapeX : this.settings.overlayX;
    const savedY = isLandscape ? this.settings.overlayLandscapeY : this.settings.overlayY;
    const savedWidthVp = isLandscape ? this.settings.overlayLandscapeWidthVp : this.settings.overlayWidthVp;
    const savedHeightVp = isLandscape ? this.settings.overlayLandscapeHeightVp : this.settings.overlayHeightVp;

    const widthPx = this.clampWidthPx(Math.round(savedWidthVp * metrics.density), metrics);
    const heightPx = this.clampHeightPx(Math.round(savedHeightVp * metrics.density), metrics);
    const maxX = Math.max(0, metrics.widthPx - widthPx);
    const maxY = Math.max(0, metrics.heightPx - heightPx);

    this.winW = widthPx;
    this.winH = heightPx;

    if (savedX >= 0 && savedY >= 0) {
      this.winX = this.clampRange(savedX, 0, maxX);
      this.winY = this.clampRange(savedY, 0, maxY);
      return;
    }

    if (prevScreenW > 0 && prevScreenH > 0 && prevW > 0 && prevH > 0) {
      const prevCenterRatioX = (prevX + prevW * 0.5) / prevScreenW;
      const rawX = Math.abs(prevCenterRatioX - 0.5) <= 0.08
        ? Math.round((metrics.widthPx - widthPx) / 2)
        : Math.round(Math.max(0, Math.min(1, prevX / Math.max(1, prevScreenW - prevW))) * maxX);
      const yRatio = Math.max(0, Math.min(1, prevY / Math.max(1, prevScreenH - prevH)));
      this.winX = this.clampRange(rawX, 0, maxX);
      this.winY = this.clampRange(Math.round(yRatio * maxY), 0, maxY);
      return;
    }

    const defaultYRatio = isLandscape ? 0.76 : 0.72;
    this.winX = this.clampRange(Math.round((metrics.widthPx - widthPx) / 2), 0, maxX);
    this.winY = this.clampRange(Math.round(metrics.heightPx * defaultYRatio), 0, maxY);
  }

  private async handleDisplayOrOrientationChange(): Promise<void> {
    const win = this.subtitleWin;
    if (win === null) {
      return;
    }
    const metrics = this.getScreenMetrics();
    if (metrics.widthPx <= 0 || metrics.heightPx <= 0) {
      return;
    }
    const nowLandscape = this.isLandscapeMetrics(metrics);
    const orientationFlipped = this.lastIsLandscape !== null && nowLandscape !== this.lastIsLandscape;
    const screenChanged = metrics.widthPx !== this.lastScreenW || metrics.heightPx !== this.lastScreenH;
    if (!orientationFlipped && !screenChanged) {
      return;
    }

    const prevScreenW = this.lastScreenW;
    const prevScreenH = this.lastScreenH;
    const prevX = this.winX;
    const prevY = this.winY;
    const prevW = this.winW;
    const prevH = this.winH;

    this.lastScreenW = metrics.widthPx;
    this.lastScreenH = metrics.heightPx;
    this.lastIsLandscape = nowLandscape;

    if (orientationFlipped) {
      this.applyOrientationGeometry(metrics, nowLandscape, prevScreenW, prevScreenH, prevX, prevY, prevW, prevH);
    } else {
      this.winW = this.clampWidthPx(this.winW, metrics);
      this.winH = this.clampHeightPx(this.winH, metrics);
      this.winX = this.clampRange(this.winX, 0, Math.max(0, metrics.widthPx - this.winW));
      this.winY = this.clampRange(this.winY, 0, Math.max(0, metrics.heightPx - this.winH));
    }

    try {
      await win.resize(this.winW, this.winH);
      await win.moveWindowTo(this.winX, this.winY);
    } catch (_err) {
    }

    if (this.isLocked && this.unlockWin !== null) {
      const anchor = this.computeFallbackLockAnchor(metrics);
      const unlockW = this.unlockActualW > 0 ? this.unlockActualW : anchor.sizePx;
      const unlockH = this.unlockActualH > 0 ? this.unlockActualH : anchor.sizePx;
      const pos = this.centerUnlockWindow(metrics, anchor.centerX, anchor.centerY, unlockW, unlockH);
      this.unlockWin.moveWindowTo(pos[0], pos[1]).catch((_err: Error) => {
      });
    }
  }

  private async clampAndApply(persist: boolean): Promise<void> {
    const win = this.subtitleWin;
    if (win === null) {
      return;
    }
    const metrics = this.getScreenMetrics();
    const nowLandscape = this.isLandscapeMetrics(metrics);
    if (this.lastIsLandscape !== null && nowLandscape !== this.lastIsLandscape) {
      await this.handleDisplayOrOrientationChange();
      return;
    }
    this.lastScreenW = metrics.widthPx;
    this.lastScreenH = metrics.heightPx;
    this.lastIsLandscape = nowLandscape;

    const nextW = this.clampWidthPx(this.winW, metrics);
    const nextH = this.clampHeightPx(this.winH, metrics);
    const nextX = this.clampRange(this.winX, 0, Math.max(0, metrics.widthPx - nextW));
    const nextY = this.clampRange(this.winY, 0, Math.max(0, metrics.heightPx - nextH));

    this.winW = nextW;
    this.winH = nextH;
    this.winX = nextX;
    this.winY = nextY;

    try {
      await win.resize(this.winW, this.winH);
      await win.moveWindowTo(this.winX, this.winY);
    } catch (_err) {
    }

    if (this.isLocked && this.unlockWin !== null) {
      const anchor = this.computeFallbackLockAnchor(metrics);
      const unlockW = this.unlockActualW > 0 ? this.unlockActualW : anchor.sizePx;
      const unlockH = this.unlockActualH > 0 ? this.unlockActualH : anchor.sizePx;
      const pos = this.centerUnlockWindow(metrics, anchor.centerX, anchor.centerY, unlockW, unlockH);
      this.unlockWin.moveWindowTo(pos[0], pos[1]).catch((_err: Error) => {
      });
    }

    if (persist) {
      this.persistGeometry();
    }
  }

  private persistGeometry(): void {
    const metrics = this.getScreenMetrics();
    const nowLandscape = this.isLandscapeMetrics(metrics);
    const d = Math.max(0.5, metrics.density);
    const widthVp = Math.max(1, Math.round(this.winW / d));
    const heightVp = Math.max(1, Math.round(this.winH / d));
    if (nowLandscape) {
      this.settings.overlayLandscapeX = this.winX;
      this.settings.overlayLandscapeY = this.winY;
      this.settings.overlayLandscapeWidthVp = widthVp;
      this.settings.overlayLandscapeHeightVp = heightVp;
    } else {
      this.settings.overlayX = this.winX;
      this.settings.overlayY = this.winY;
      this.settings.overlayWidthVp = widthVp;
      this.settings.overlayHeightVp = heightVp;
    }
    if (this.onGeometryChanged !== null) {
      this.onGeometryChanged(nowLandscape, this.winX, this.winY, widthVp, heightVp);
    }
  }

  private getScreenMetrics(): ScreenMetrics {
    try {
      const disp = display.getDefaultDisplaySync();
      const density = disp.densityPixels > 0 ? disp.densityPixels : 3;
      return new ScreenMetrics(disp.width, disp.height, density);
    } catch (_err) {
      return new ScreenMetrics(1260, 2720, 3);
    }
  }

  private clampWidthPx(widthPx: number, metrics: ScreenMetrics): number {
    const minW = Math.min(Math.round(FloatingSubtitleController.MIN_WIDTH_VP * metrics.density), metrics.widthPx);
    const margin = Math.round(FloatingSubtitleController.EDGE_MARGIN_VP * metrics.density);
    const maxW = Math.max(minW, metrics.widthPx - margin * 2);
    return this.clampRange(widthPx, minW, maxW);
  }

  private clampHeightPx(heightPx: number, metrics: ScreenMetrics): number {
    const minH = Math.min(Math.round(FloatingSubtitleController.MIN_HEIGHT_VP * metrics.density), metrics.heightPx);
    const margin = Math.round(FloatingSubtitleController.EDGE_MARGIN_VP * metrics.density);
    const maxH = Math.max(
      minH,
      Math.min(Math.round(metrics.heightPx * FloatingSubtitleController.MAX_HEIGHT_RATIO), metrics.heightPx - margin * 2)
    );
    return this.clampRange(heightPx, minH, maxH);
  }

  private clampRange(value: number, low: number, high: number): number {
    if (high < low) {
      return low;
    }
    if (value < low) {
      return low;
    }
    if (value > high) {
      return high;
    }
    return value;
  }

  private async destroyStaleWindow(name: string): Promise<void> {
    try {
      const existing = window.findWindow(name);
      await existing.destroyWindow();
    } catch (_err) {
    }
  }

  private registerDisplayListener(): void {
    if (this.displayListenerRegistered) {
      return;
    }
    try {
      display.on('change', this.displayChangeCallback);
      this.displayListenerRegistered = true;
    } catch (_err) {
    }
  }

  private unregisterDisplayListener(): void {
    if (!this.displayListenerRegistered) {
      return;
    }
    this.displayListenerRegistered = false;
    try {
      display.off('change', this.displayChangeCallback);
    } catch (_err) {
    }
  }

  private clearHideControlsTimer(): void {
    if (this.hideControlsTimer !== -1) {
      clearTimeout(this.hideControlsTimer);
      this.hideControlsTimer = -1;
    }
  }

  private clearDimUnlockTimer(): void {
    if (this.dimUnlockTimer !== -1) {
      clearTimeout(this.dimUnlockTimer);
      this.dimUnlockTimer = -1;
    }
  }

  private clearSettleDisplayTimer(): void {
    if (this.settleDisplayTimer !== -1) {
      clearTimeout(this.settleDisplayTimer);
      this.settleDisplayTimer = -1;
    }
  }

  private clearTimers(): void {
    this.clearHideControlsTimer();
    this.clearDimUnlockTimer();
    this.clearSettleDisplayTimer();
  }
}
