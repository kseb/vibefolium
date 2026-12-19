import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';
import { PortfolioApiService } from './portfolio-api.service';
import { TransactionSharesCorrectComponent } from './transaction-shares-correct.component';
import { TransactionSharesPreview, TransactionSharesCorrectionResult } from './portfolio-api.types';

const previewFixture = (): TransactionSharesPreview => ({
  dataVersion: 7,
  transactionId: 'sell-1',
  securityName: 'Call 80 $',
  transactionDate: '2026-02-01T12:00:00',
  transactionType: 'SELL',
  currentShares: 0,
  proposedShares: 20,
  portfolio: 'Main',
  account: 'Cash',
  note: null,
  source: null,
  holdingBefore: 20,
  holdingAfter: 0,
  holdingBecomesZero: true,
});

describe('TransactionSharesCorrectComponent', () => {
  async function setup() {
    const api = {
      previewTransactionShares: vi.fn(() => of(previewFixture())),
      correctTransactionShares: vi.fn(() => of<TransactionSharesCorrectionResult>({
        dataVersion: 8, transactionId: 'sell-1', auditId: 'audit-1',
      })),
    };
    await TestBed.configureTestingModule({
      imports: [TransactionSharesCorrectComponent],
      providers: [{ provide: PortfolioApiService, useValue: api }],
    }).compileComponents();
    const fixture = TestBed.createComponent(TransactionSharesCorrectComponent);
    fixture.componentRef.setInput('workspaceId', 'workspace');
    fixture.componentRef.setInput('transactionId', 'sell-1');
    fixture.componentRef.setInput('currentShares', 0);
    fixture.detectChanges();
    return { fixture, api };
  }

  it('shows the current quantity and requests a preview before any write', async () => {
    const { fixture, api } = await setup();
    expect(fixture.nativeElement.textContent).toContain('Current quantity: 0');
    fixture.componentInstance.correctedShares = 20;
    fixture.componentInstance.review();
    fixture.detectChanges();
    expect(api.previewTransactionShares).toHaveBeenCalledWith('workspace', 'sell-1', 20);
    expect(fixture.nativeElement.textContent).toContain('Current calculated holding');
    expect(fixture.nativeElement.textContent).toContain('Projected holding');
    expect(fixture.nativeElement.textContent).toContain('The projected holding becomes zero');
    expect(fixture.nativeElement.textContent).toContain('The transaction identity, date, amount and source remain unchanged');
    expect(api.correctTransactionShares).not.toHaveBeenCalled();
  });

  it('requires explicit confirmation and binds the preview revision', async () => {
    const { fixture, api } = await setup();
    const completed = vi.fn();
    fixture.componentInstance.completed.subscribe(completed);
    fixture.componentInstance.correctedShares = 20;
    fixture.componentInstance.reason = 'source had zero shares';
    fixture.componentInstance.review();
    fixture.componentInstance.confirm();
    expect(api.correctTransactionShares).toHaveBeenCalledWith('workspace', 'sell-1', 7,
      { shares: 20, reason: 'source had zero shares' });
    expect(completed).toHaveBeenCalledOnce();
  });

  it.each([200, 0, 0.12345678])('previews quantity %s entered through the number field', async (quantity) => {
    const { fixture, api } = await setup();
    await fixture.whenStable();
    const input: HTMLInputElement = fixture.nativeElement.querySelector('input[name="shares"]');
    input.value = String(quantity);
    input.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    const submit: HTMLButtonElement = fixture.nativeElement.querySelector('button[type="submit"]');
    submit.click();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(api.previewTransactionShares).toHaveBeenCalledExactlyOnceWith('workspace', 'sell-1', quantity);
    expect(fixture.nativeElement.querySelector('[aria-label="Correction preview"]')).not.toBeNull();
    expect(api.correctTransactionShares).not.toHaveBeenCalled();
  });

  it('blocks a second submit while the write is pending', async () => {
    const { fixture, api } = await setup();
    const pending = new Subject<TransactionSharesCorrectionResult>();
    api.correctTransactionShares.mockReturnValue(pending);
    fixture.componentInstance.correctedShares = 20;
    fixture.componentInstance.review();
    fixture.componentInstance.confirm();
    fixture.componentInstance.confirm();
    expect(api.correctTransactionShares).toHaveBeenCalledExactlyOnceWith('workspace', 'sell-1', 7,
      { shares: 20, reason: null });
  });

  it('rejects negative or non-numeric quantities before calling the API', async () => {
    const { fixture, api } = await setup();
    for (const value of [null, -1, NaN, Infinity]) {
      fixture.componentInstance.correctedShares = value;
      fixture.componentInstance.review();
    }
    fixture.detectChanges();
    expect(api.previewTransactionShares).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent)
      .toContain('non-negative quantity');
  });

  it('shows a validation error when the entered quantity is cleared', async () => {
    const { fixture, api } = await setup();
    await fixture.whenStable();
    const input: HTMLInputElement = fixture.nativeElement.querySelector('input[name="shares"]');
    for (const value of ['200', '']) {
      input.value = value;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
    fixture.nativeElement.querySelector('button[type="submit"]').click();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(api.previewTransactionShares).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent)
      .toContain('non-negative quantity');
  });

  it('clears the preview after a revision conflict and asks for a fresh review', async () => {
    const { fixture, api } = await setup();
    fixture.componentInstance.correctedShares = 20;
    fixture.componentInstance.review();
    api.correctTransactionShares.mockReturnValue(throwError(() =>
      new HttpErrorResponse({ status: 409, error: { code: 'WORKSPACE_REVISION_CONFLICT' } })));
    fixture.componentInstance.confirm();
    fixture.detectChanges();
    expect(fixture.componentInstance.preview()).toBeNull();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent)
      .toContain('Review the correction again');
  });

  it('cancels without writing', async () => {
    const { fixture, api } = await setup();
    const cancelled = vi.fn();
    fixture.componentInstance.cancelled.subscribe(cancelled);
    const cancelButton = (Array.from(fixture.nativeElement.querySelectorAll('button')) as HTMLButtonElement[])
      .find((button) => button.textContent?.trim() === 'Cancel') as HTMLButtonElement;
    cancelButton.click();
    expect(cancelled).toHaveBeenCalledOnce();
    expect(api.correctTransactionShares).not.toHaveBeenCalled();
  });
});
