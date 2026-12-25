import { numberFormatter, dateFormatter } from './intl-formatters';
import { UiDatePipe } from './ui-date.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, inject, OnDestroy, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { Subscription } from 'rxjs';

import {
  MoneyValue,
  WealthProjectionMilestone,
  WealthProjectionRequest,
  WealthProjectionResult,
  WealthProjectionScenario,
  WealthProjectionSettings,
  WealthProjectionPoint,
} from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { WealthProjectionChartComponent } from './wealth-projection-chart.component';

interface ScenarioControl {
  id: 'CONSERVATIVE' | 'BASE' | 'HIGH' | 'HISTORICAL' | 'CUSTOM';
  label: string;
  selected: boolean;
  returnMode: 'MANUAL' | 'HISTORICAL_TTWROR';
  annualReturnPercent: number | null;
}

const defaultSettings: WealthProjectionSettings = {
  monthlyContribution: 2000,
  horizonYears: 20,
  inflationEnabled: true,
  annualInflationPercent: 2,
  primaryScenario: 'BASE',
  realChart: false,
  scenarios: {},
};

const defaultScenarios: ScenarioControl[] = [
  { id: 'CONSERVATIVE', label: 'Conservative', selected: true, returnMode: 'MANUAL', annualReturnPercent: 4 },
  { id: 'BASE', label: 'Base', selected: true, returnMode: 'MANUAL', annualReturnPercent: 7 },
  { id: 'HIGH', label: 'High', selected: true, returnMode: 'MANUAL', annualReturnPercent: 10 },
  { id: 'HISTORICAL', label: 'Historical', selected: true, returnMode: 'HISTORICAL_TTWROR', annualReturnPercent: null },
  { id: 'CUSTOM', label: 'Custom', selected: false, returnMode: 'MANUAL', annualReturnPercent: 6 },
];

@Component({
  selector: 'app-wealth-projection',
  imports: [UiDatePipe, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, FormsModule, WealthProjectionChartComponent],
  templateUrl: './wealth-projection.component.html',
  styleUrl: './wealth-projection.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WealthProjectionComponent implements OnDestroy {
  readonly i18n = inject(I18nService);
  private readonly api = inject(PortfolioApiService);
  private workspaceId = '';
  get locale(): string { return this.i18n.locale(); }
  readonly horizons = [5, 10, 15, 20, 25, 30];

  monthlyContribution = defaultSettings.monthlyContribution;
  horizonYears = defaultSettings.horizonYears;
  targetDate: string | null = null;
  private readonly today = new Date();
  readonly minDate = this.dateLimit(0, 1);
  readonly maxDate = this.dateLimit(100, 0);

  private dateLimit(years: number, days: number): string {
    return new Date(Date.UTC(this.today.getFullYear() + years, this.today.getMonth(), this.today.getDate() + days))
      .toISOString().slice(0, 10);
  }
  inflationEnabled = defaultSettings.inflationEnabled;
  annualInflationPercent = defaultSettings.annualInflationPercent;
  primaryScenario = defaultSettings.primaryScenario;
  realChart = defaultSettings.realChart;
  scenarioControls: ScenarioControl[] = [];

  readonly settingsReady = signal(false);
  readonly settingsLoadFailed = signal(false);
  readonly settingsSaveFailed = signal(false);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly result = signal<WealthProjectionResult | null>(null);
  readonly selectedScenario = computed(() => this.result()?.scenarios.find(s => s.id === this.primaryScenario) ?? null);
  readonly headline = computed(() => this.selectedScenario()?.points.at(-1) ?? null);
  readonly tablePoints = computed(() => this.selectedScenario()?.points.filter(point => point.year == null || (point.year > 0 && point.year % 5 === 0)) ?? []);
  private request?: Subscription;
  private settingsRequest?: Subscription;
  private saveSequence = 0;

  constructor() {
    inject(ActivatedRoute).paramMap.pipe(takeUntilDestroyed()).subscribe(params => {
      const workspaceId = params.get('workspaceId') ?? '';
      if (workspaceId === this.workspaceId) return;
      this.workspaceId = workspaceId;
      this.loadSettings();
    });
  }

  ngOnDestroy(): void {
    this.request?.unsubscribe();
    this.settingsRequest?.unsubscribe();
    this.saveSequence++;
  }

  loadSettings(): void {
    this.request?.unsubscribe();
    this.settingsRequest?.unsubscribe();
    this.saveSequence++;
    this.settingsReady.set(false);
    this.settingsLoadFailed.set(false);
    this.settingsSaveFailed.set(false);
    this.loading.set(false);
    this.result.set(null);
    this.error.set('');
    this.settingsRequest = this.api.getWealthProjectionSettings(this.workspaceId).subscribe({
      next: saved => {
        const settings = saved ?? defaultSettings;
        this.monthlyContribution = settings.monthlyContribution;
        this.horizonYears = settings.horizonYears;
        this.targetDate = settings.targetDate ?? null;
        this.inflationEnabled = settings.inflationEnabled;
        this.annualInflationPercent = settings.annualInflationPercent;
        this.primaryScenario = settings.primaryScenario;
        this.realChart = settings.realChart;
        this.scenarioControls = defaultScenarios.map(control => ({ ...control, ...settings.scenarios?.[control.id] }));
        this.settingsReady.set(true);
        this.refresh();
      },
      error: () => this.settingsLoadFailed.set(true),
    });
  }

  private refresh(save = false): void {
    if (this.targetDate !== null && !this.validDate()) {
      this.request?.unsubscribe();
      this.loading.set(false);
      this.result.set(null);
      this.error.set(this.targetDate ? 'Select a future date within 100 years.' : '');
      return;
    }
    const selected = this.scenarioControls.filter(control => control.selected);
    if (selected.length && !selected.some(control => control.id === this.primaryScenario)) {
      this.primaryScenario = selected[0].id;
    }
    if (save) void this.saveSettings();
    this.request?.unsubscribe();
    if (selected.length === 0) {
      this.loading.set(false);
      this.result.set(null);
      this.error.set('Select at least one scenario.');
      return;
    }

    const request: WealthProjectionRequest = {
      monthlyContribution: this.monthlyContribution,
      horizonYears: this.horizonYears,
      targetDate: this.targetDate,
      annualInflation: this.inflationEnabled ? (this.annualInflationPercent ?? 0) / 100 : null,
      primaryScenario: this.primaryScenario,
      scenarios: selected.map(control => ({
        id: control.id,
        returnMode: control.returnMode,
        annualReturn: control.returnMode === 'MANUAL' ? (control.annualReturnPercent ?? 0) / 100 : null,
      })),
    };
    this.loading.set(true);
    this.error.set('');
    this.request = this.api.getWealthProjection(this.workspaceId, request).subscribe({
      next: result => { this.result.set(result); this.loading.set(false); },
      error: (error: unknown) => {
        const detail = error instanceof HttpErrorResponse && typeof error.error?.message === 'string' ? error.error.message : null;
        this.error.set(detail ?? (error instanceof HttpErrorResponse && error.status === 0
          ? 'The backend could not be reached.' : 'The wealth projection could not be calculated.'));
        this.loading.set(false);
      },
    });
  }

  selectHorizon(value: string): void {
    this.targetDate = value === 'date' ? '' : null;
    if (this.targetDate === null) this.horizonYears = Number(value);
    this.updateAssumptions();
  }

  private validDate(): boolean {
    return this.targetDate !== null && this.targetDate >= this.minDate && this.targetDate <= this.maxDate;
  }

  updateAssumptions(): void { this.refresh(true); }

  selectPrimary(id: string): void {
    this.primaryScenario = id;
    this.updateAssumptions();
  }

  selectChartMode(real: boolean): void {
    this.realChart = real;
    void this.saveSettings();
  }

  async saveSettings(): Promise<void> {
    if (this.targetDate !== null && !this.validDate()) return;
    const sequence = ++this.saveSequence;
    const settings: WealthProjectionSettings = {
      monthlyContribution: this.monthlyContribution,
      horizonYears: this.horizonYears,
      targetDate: this.targetDate,
      inflationEnabled: this.inflationEnabled,
      annualInflationPercent: this.annualInflationPercent,
      primaryScenario: this.primaryScenario,
      realChart: this.realChart,
      scenarios: Object.fromEntries(this.scenarioControls.map(({ id, selected, annualReturnPercent }) =>
        [id, { selected, annualReturnPercent }])),
    };
    this.settingsSaveFailed.set(false);
    try {
      await this.api.saveWealthProjectionSettings(this.workspaceId, settings);
    } catch {
      if (sequence === this.saveSequence) this.settingsSaveFailed.set(true);
    }
  }

  formatMoney(value: MoneyValue | null): string {
    return value === null ? 'Unavailable' : numberFormatter(this.locale,
      { style: 'currency', currency: value.currency, maximumFractionDigits: 0 }).format(value.amount);
  }

  formatPercent(value: number | null): string {
    return value === null ? 'Unavailable' : numberFormatter(this.locale,
      { style: 'percent', minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(value);
  }

  formatDate(value: string | null): string {
    if (value === null) return this.i18n.text('Not reached');
    return dateFormatter(this.locale, { month: 'short', year: 'numeric', timeZone: 'UTC' })
      .format(new Date(`${value}T00:00:00Z`));
  }

  milestoneLabel(milestone: WealthProjectionMilestone): string {
    if (milestone.alreadyReached) return 'Reached';
    return this.formatDate(milestone.crossingDate);
  }

  scenarioResult(id: string): WealthProjectionScenario | undefined {
    return this.result()?.scenarios.find(scenario => scenario.id === id);
  }

  trackPoint(_index: number, point: WealthProjectionPoint): string { return point.date; }
}
