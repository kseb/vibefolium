import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { AutoCompleteModule } from 'primeng/autocomplete';
import { catchError, of, Subject, switchMap, timer } from 'rxjs';

import { BenchmarkAnalysis, BenchmarkSelection, ExternalBenchmarkListing } from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { UiTextPipe } from './ui-text.pipe';

interface BenchmarkOption {
  selection: BenchmarkSelection;
  name: string;
  symbol?: string | null;
  exchange?: string | null;
  currency?: string | null;
  label: string;
}

const SUGGESTIONS = [
  { name: 'iShares Core MSCI World UCITS ETF (Acc)', symbol: 'EUNL.DE', exchange: 'Xetra', currency: 'EUR' },
  { name: 'Vanguard FTSE All-World UCITS ETF (Acc)', symbol: 'VWCE.DE', exchange: 'Xetra', currency: 'EUR' },
  { name: 'iShares Core S&P 500 UCITS ETF (Acc)', symbol: 'SXR8.DE', exchange: 'Xetra', currency: 'EUR' },
].map(externalOption);

function externalOption(listing: ExternalBenchmarkListing): BenchmarkOption {
  return {
    ...listing, selection: { source: 'external', symbol: listing.symbol },
    label: [listing.name, listing.symbol, listing.exchange, listing.currency].filter(Boolean).join(' · '),
  };
}

function selectionKey(selection: BenchmarkSelection): string {
  return selection.source === 'workspace' ? `workspace:${selection.id}` : `external:${selection.symbol}`;
}

@Component({
  selector: 'app-benchmark-picker',
  imports: [FormsModule, AutoCompleteModule, UiTextPipe],
  template: `
    <label for="benchmark-picker">{{ 'Benchmark' | uiText }}</label>
    <p-autocomplete inputId="benchmark-picker" [ngModel]="selected()" [suggestions]="suggestions()"
      optionLabel="label" [dropdown]="true" [completeOnFocus]="true" [minQueryLength]="0" [delay]="0"
      [forceSelection]="true" [showClear]="true" [fluid]="true" [maxlength]="80"
      [placeholder]="'Search by name or ticker' | uiText" [emptyMessage]="emptyMessage() | uiText"
      [ariaLabel]="'Benchmark' | uiText" (completeMethod)="complete($event.query)"
      (onSelect)="choose($event.value)" (onClear)="selectionChange.emit(null)">
      <ng-template #item let-option>
        <div class="option">
          <span>{{ option.name }}</span>
          <small>
            @if (option.selection.source === 'workspace') { {{ 'From workspace' | uiText }} }
            @if (option.symbol) { {{ option.symbol }} }
            @if (option.exchange) { · {{ option.exchange }} }
            @if (option.currency) { · {{ option.currency }} }
          </small>
        </div>
      </ng-template>
    </p-autocomplete>
    @if (workspaceError()) {
      <p role="status">{{ 'Unable to load benchmark securities.' | uiText }}</p>
    }
    @if (searchError() && suggestions().length) {
      <p role="status">{{ 'External benchmark search is temporarily unavailable.' | uiText }}</p>
    }
  `,
  styles: `
    :host { display: grid; gap: .4rem; max-width: 34rem; margin-bottom: 1rem; }
    p, label, small { font-size: .85rem; }
    p { margin: 0; }
    .option { display: grid; gap: .2rem; white-space: normal; }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class BenchmarkPickerComponent implements OnInit {
  readonly workspaceId = input.required<string>();
  readonly selection = input<BenchmarkSelection | null>(null);
  readonly benchmark = input<BenchmarkAnalysis | null>(null);
  readonly selectionChange = output<BenchmarkSelection | null>();

  private readonly api = inject(PortfolioApiService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly query = signal({ term: '' });
  private readonly searches = new Subject<string>();
  private readonly workspaceOptions = signal<BenchmarkOption[]>([]);
  private readonly remote = signal<BenchmarkOption[]>([]);
  private readonly picked = signal<BenchmarkOption | null>(null);
  readonly workspaceError = signal(false);
  readonly searchError = signal(false);
  readonly searching = signal(false);

  readonly suggestions = computed(() => {
    const query = this.query().term.toLocaleLowerCase();
    const local = [...SUGGESTIONS, ...this.workspaceOptions()].filter(option => option.label.toLocaleLowerCase().includes(query));
    const unique = new Map(local.map(option => [selectionKey(option.selection), option]));
    for (const option of this.remote()) {
      const key = selectionKey(option.selection);
      if (!unique.has(key)) unique.set(key, option);
    }
    return [...unique.values()];
  });

  readonly selected = computed<BenchmarkOption | null>(() => {
    const selection = this.selection();
    if (!selection) return null;
    const key = selectionKey(selection);
    const benchmark = this.benchmark();
    const picked = this.picked();
    const known = [...SUGGESTIONS, ...this.workspaceOptions(), ...(picked ? [picked] : [])]
      .find(option => selectionKey(option.selection) === key);
    if (selection.source === 'external') {
      const confirmed = benchmark?.marketData;
      if (confirmed?.symbol === selection.symbol && confirmed.currency) {
        return externalOption({ ...confirmed, name: benchmark?.name ?? selection.symbol });
      }
      return known ?? externalOption({ symbol: selection.symbol, name: selection.symbol, currency: null, exchange: null });
    }
    const name = benchmark?.securityId === selection.id ? benchmark.name : selection.id;
    return known ?? { selection, name, label: name };
  }, { equal: (left, right) => left === right || !!left && !!right
    && left.label === right.label && selectionKey(left.selection) === selectionKey(right.selection) });

  ngOnInit(): void {
    this.api.getAnalysisOptions(this.workspaceId()).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: ({ securities }) => this.workspaceOptions.set(securities.map(security => ({
        selection: { source: 'workspace', id: security.id }, name: security.name, symbol: security.tickerSymbol,
        currency: security.currency, label: [security.name, security.tickerSymbol, security.currency].filter(Boolean).join(' · '),
      }))),
      error: () => this.workspaceError.set(true),
    });
    this.searches.pipe(
      switchMap(query => query.length < 2
        ? of({ listings: [], unavailable: false })
        : timer(250).pipe(
          switchMap(() => this.api.searchBenchmarks(this.workspaceId(), query)),
          catchError(() => of({ listings: [], unavailable: true })),
        )),
      takeUntilDestroyed(this.destroyRef),
    ).subscribe(result => {
      this.remote.set(result.listings.map(externalOption));
      this.searchError.set(result.unavailable);
      this.searching.set(false);
    });
  }

  complete(query: string): void {
    const term = query === this.selected()?.label ? '' : query.trim();
    const changed = this.query().term !== term;
    this.query.set({ term });
    if (changed) {
      this.remote.set([]);
      this.searchError.set(false);
      this.searching.set(term.length >= 2 && term.length <= 80);
      this.searches.next(term.length <= 80 ? term : '');
    }
  }

  choose(option: BenchmarkOption): void {
    this.picked.set(option);
    this.selectionChange.emit(option.selection);
  }

  emptyMessage(): string {
    if (this.searching()) return 'Searching benchmarks…';
    return this.searchError() ? 'External benchmark search is temporarily unavailable.' : 'No benchmarks found.';
  }
}
