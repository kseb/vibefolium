import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';
import { PortfolioApiService } from './portfolio-api.service';
import { SecurityMergeComponent } from './security-merge.component';
import { SecurityMergePreview, SecurityMergeResult } from './portfolio-api.types';

const oldSecurity = { id: 'old', name: 'Old name', isin: 'OLD', tickerSymbol: 'OLD', currency: 'EUR' };
const newSecurity = { id: 'new', name: 'New name', isin: 'NEW', tickerSymbol: 'NEW', currency: 'EUR' };
const previewFixture = (): SecurityMergePreview => ({
  dataVersion: 7, request: { otherSecurityId: 'new', ratio: 1.5333, pricePreference: 'OTHER', classificationPreference: 'CURRENT' },
  current: oldSecurity, other: newSecurity, movedTransactions: 4, adjustedTransactions: 15,
  currentPrices: 100, otherPrices: 50, overlappingPrices: 3, overlappingTaxonomies: ['Sector'], conflictingProperties: 1,
  currentShares: 4, otherShares: 0, mergedShares: 6.1332,
});

describe('SecurityMergeComponent', () => {
  async function setup() {
    const api = {
      getSecurityMergeOptions: vi.fn(() => of([newSecurity])),
      previewSecurityMerge: vi.fn(() => of(previewFixture())),
      mergeSecurities: vi.fn(() => of<SecurityMergeResult>({ securityId: 'old', dataVersion: 8, auditId: 'backup' })),
    };
    await TestBed.configureTestingModule({ imports: [SecurityMergeComponent], providers: [
      { provide: PortfolioApiService, useValue: api },
    ] }).compileComponents();
    const fixture = TestBed.createComponent(SecurityMergeComponent);
    fixture.componentRef.setInput('workspaceId', 'workspace');
    fixture.componentRef.setInput('securityId', 'old');
    fixture.componentRef.setInput('initialOtherId', 'new');
    fixture.detectChanges();
    await fixture.whenStable();
    return { fixture, api };
  }

  it('lists unheld securities by ISIN and defaults to an unchanged share ratio', async () => {
    const { fixture, api } = await setup();
    expect(api.getSecurityMergeOptions).toHaveBeenCalledWith('workspace', 'old');
    expect(fixture.nativeElement.querySelector('select[name="otherSecurity"]').value).toBe('new');
    expect(fixture.nativeElement.querySelector('input[name="ratio"]').value).toBe('1');
    expect(fixture.nativeElement.textContent).toContain('New name · NEW');
    expect(api.mergeSecurities).not.toHaveBeenCalled();
  });

  it('previews quantities, overlapping data and adjustments before any write', async () => {
    const { fixture, api } = await setup();
    fixture.componentInstance.request.ratio = 1.5333;
    fixture.componentInstance.review();
    fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('6.1332');
    expect(text).toContain('15 existing transaction rows');
    expect(text).toContain('historical prices will be divided');
    expect(text).toContain('Sector');
    expect(text).toContain('second entry is removed');
    expect(api.mergeSecurities).not.toHaveBeenCalled();
    fixture.componentInstance.back();
    fixture.detectChanges();
    expect(fixture.componentInstance.preview()).toBeNull();
  });

  it('confirms only the reviewed values and blocks a second submit while pending', async () => {
    const { fixture, api } = await setup();
    const pending = new Subject<SecurityMergeResult>();
    api.mergeSecurities.mockReturnValue(pending);
    const completed = vi.fn();
    fixture.componentInstance.completed.subscribe(completed);
    fixture.componentInstance.review();
    fixture.componentInstance.request.ratio = 99;
    fixture.componentInstance.confirm();
    fixture.componentInstance.confirm();
    expect(api.mergeSecurities).toHaveBeenCalledExactlyOnceWith('workspace', 'old', 7, previewFixture().request);
    expect(completed).not.toHaveBeenCalled();
    pending.next({ securityId: 'old', dataVersion: 8, auditId: 'backup' });
    expect(completed).toHaveBeenCalledOnce();
  });

  it('cancel leaves the portfolio untouched', async () => {
    const { fixture, api } = await setup();
    const cancelled = vi.fn();
    fixture.componentInstance.cancelled.subscribe(cancelled);
    (fixture.nativeElement.querySelector('.cancel') as HTMLButtonElement).click();
    expect(cancelled).toHaveBeenCalledOnce();
    expect(api.mergeSecurities).not.toHaveBeenCalled();
  });

  it('shows validation failures and requires a fresh preview after a revision conflict', async () => {
    const { fixture, api } = await setup();
    api.previewSecurityMerge.mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 400, error: { message: 'Currencies must match' } })));
    fixture.componentInstance.review();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent).toContain('Currencies must match');
    fixture.componentInstance.review();
    api.mergeSecurities.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 409, error: { code: 'WORKSPACE_REVISION_CONFLICT' } })));
    fixture.componentInstance.confirm();
    fixture.detectChanges();
    expect(fixture.componentInstance.preview()).toBeNull();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent).toContain('Review the merge again');
  });
});
